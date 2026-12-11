import './polyfill.js';
import * as sfp from './js/static-filtering-parser.js';
import { CompiledListReader, CompiledListWriter } from './js/static-filtering-io.js';
import { FilteringContext } from './js/filtering-context.js';
import { LineIterator } from './js/text-utils.js';
import publicSuffixList from './lib/publicsuffixlist/publicsuffixlist.js';
import punycode from './lib/punycode.js';
import { StaticNetFilteringEngine, FilterCompiler, MAX_TOKEN_LENGTH } from './js/static-net-filtering.js';
import { ScriptletFilteringEngine } from './js/scriptlet-filtering-core.js';
import cosmeticFilteringEngine from './js/cosmetic-filtering.js';
import * as makeScriptlets from './js/make-scriptlets.js';
import { redirectEngine as reng } from './js/redirect-engine.js';
import { domainFromHostname, entityFromHostname, hostnameFromURI } from './js/uri-utils.js';
import scriptletBeginTemplate from './tpl/scriptlet-begin.template.txt';
import scriptletEndTemplate from './tpl/scriptlet-end.template.txt';
import contentTemplate from './content.template.txt';
import proceduralTasks from './procedural-tasks.txt';

// Synchronous facade over uBO's filtering engines for the Magic Browser (QuickJS):
//  - static network filtering (matched from shouldInterceptRequest)
//  - cosmetic filtering (CSS to hide elements) and scriptlets (+js(...)), delivered to pages by a document-start script
const snfe = new StaticNetFilteringEngine();
const scriptletEngine = new ScriptletFilteringEngine();
const cosmeticEngine = cosmeticFilteringEngine;
const fctx = new FilteringContext();
let pslReady = false;

// What uBO's `!#if` preparser directives are evaluated against: a recent Chromium on a phone.
const ENV = [ 'ublock', 'chromium', 'mobile', 'native_css_has', 'user_stylesheet' ];

function compileList({ name, raw, trusted }) {
    const writer = new CompiledListWriter();
    if ( typeof raw !== 'string' || raw === '' ) { return writer.toString(); }
    if ( name ) { writer.properties.set('name', name); }
    const parser = new sfp.AstFilterParser({
        trustedSource: trusted === true,
        maxTokenLength: MAX_TOKEN_LENGTH,
        nativeCssHas: true,
    });
    const compiler = new FilterCompiler();
    const lineIter = new LineIterator(sfp.utils.preparser.prune(raw, ENV));
    while ( lineIter.eot() === false ) {
        let line = lineIter.next();
        while ( line.endsWith(' \\') ) {
            if ( lineIter.peek(4) !== '    ' ) { break; }
            line = line.slice(0, -2).trim() + lineIter.next().trim();
        }
        parser.parse(line);
        if ( parser.isFilter() === false ) { continue; }
        if ( parser.hasError() ) { continue; }
        if ( parser.isExtendedFilter() ) {
            if ( parser.isScriptletFilter() ) { scriptletEngine.compile(parser, writer); }
            else if ( parser.isCosmeticFilter() ) { cosmeticEngine.compile(parser, writer); }
            continue; // HTML and response header filters need request body/header access: not supported
        }
        if ( parser.isNetworkFilter() === false ) { continue; }
        compiler.compile(parser, writer);
    }
    parser.finish();
    return writer.toString();
}

/******************************************************************************/
// Scriptlets: the page gets one static library (every scriptlet the lists use, with its helpers, as uBO builds it)
// and, per frame, only the list of calls to make: no eval, so page CSP can't get in the way.

let scriptletFnIndex = new Map();   // function name -> index in the library's functionRefs
let scriptletTokens = new Map();    // scriptlet name as written in filters (no .js) -> function name
let libraryCode = '';

function loadResources(entries) {
    const scriptlets = entries.map(e => ({
        name: e.name, aliases: e.aliases, world: e.world, requiresTrust: e.requiresTrust, dependencies: e.dependencies,
        fn: { name: e.fnName, toString: () => e.code },
    }));
    makeScriptlets.resetAll();
    makeScriptlets.init(scriptlets);
    reng.aliases.clear();
    for ( const e of entries ) {
        for ( const alias of e.aliases ) { reng.aliases.set(alias, e.name); }
    }
    return scriptlets.length;
}

function usedScriptletNames(compiledLists) {
    const names = new Set();
    for ( const compiled of compiledLists ) {
        if ( typeof compiled !== 'string' || compiled === '' ) { continue; }
        const reader = new CompiledListReader(compiled);
        reader.select('SCRIPTLET_FILTERS');
        while ( reader.next() ) {
            const args = reader.args();
            try {
                const name = JSON.parse(args[2].slice(1))[0];
                if ( typeof name === 'string' && name !== '' ) { names.add(name); }
            } catch { }
        }
    }
    return names;
}

function buildLibrary(names) {
    scriptletFnIndex = new Map();
    scriptletTokens = new Map();
    libraryCode = '';
    if ( names.size === 0 ) { return; }
    makeScriptlets.resetFramework();
    const resolved = new Map();
    for ( const name of names ) {
        const details = { args: [ name ], trustedSource: true, matches: [ 'invalid' ] };
        makeScriptlets.compile('uBlock', details);
        resolved.set(name, details.args[0]); // compile() resolves aliases in place
    }
    const fnByToken = new Map(entriesByToken);
    for ( const [ name, token ] of resolved ) {
        const fnName = fnByToken.get(token);
        if ( fnName === undefined ) { continue; }
        if ( scriptletFnIndex.has(fnName) === false ) { scriptletFnIndex.set(fnName, scriptletFnIndex.size); }
        scriptletTokens.set(name, fnName);
    }
    const secret = 'u' + Math.random().toString(36).slice(2, 10) + Math.random().toString(36).slice(2, 10);
    const fw = makeScriptlets.commitFramework(scriptletBeginTemplate, scriptletEndTemplate, secret);
    libraryCode = `${fw.MAIN.beginCode}\nconst $scriptletSecret$ = ${JSON.stringify(secret)};`;
}
let entriesByToken = new Map();

/******************************************************************************/

const UBO = {
    /** Parses the public suffix list (needed for $third-party / domain matching). */
    initPSL(raw) {
        publicSuffixList.parse(raw, punycode.toASCII);
        pslReady = true;
        return true;
    },
    /** uBO's builtin scriptlets as data (see ubo/gen-resources.mjs). */
    initResources(json) {
        const entries = JSON.parse(json);
        entriesByToken = new Map(entries.map(e => [ e.name, e.fnName ]));
        return loadResources(entries);
    },
    /** Compiles one raw list; returns its compiled form (cacheable per list). `trusted` allows trusted-* scriptlets. */
    compile(name, raw, trusted) {
        return compileList({ name, raw, trusted });
    },
    /** Replaces all filters with the given compiled lists (array of strings) and commits. */
    useCompiled(compiledLists) {
        snfe.reset();
        cosmeticEngine.reset();
        scriptletEngine.reset();
        for ( const compiled of compiledLists ) {
            if ( typeof compiled !== 'string' || compiled === '' ) { continue; }
            snfe.fromCompiled(new CompiledListReader(compiled));
            cosmeticEngine.fromCompiledContent(new CompiledListReader(compiled), {});
            scriptletEngine.fromCompiledContent(new CompiledListReader(compiled), {});
        }
        snfe.freeze();
        snfe.optimize();
        cosmeticEngine.freeze();
        scriptletEngine.freeze();
        buildLibrary(usedScriptletNames(compiledLists));
        return true;
    },
    /** @returns 0 no match, 1 block, 2 allow (exception filter matched) */
    match(url, originURL, type) {
        return snfe.matchRequest(fctx.fromDetails({ originURL, url, type }));
    },
    /** Whether the last match() was a block with the "important" option. */
    important() { return snfe.isBlockImportant(); },
    filterCount() { return snfe.getFilterCount(); },
    cosmeticCount() { return cosmeticEngine.getFilterCount(); },
    scriptletCount() { return scriptletEngine.getFilterCount(); },

    /**
     * What a page at `url` needs, as JSON: css (declarative cosmetic filters, specific + highly generic),
     * sc (scriptlet calls: [functionIndex, ...args]), ex (exception selectors for the generic survey) and
     * sv (whether the generic survey is worth running).
     */
    page(url, topOrigin) {
        const hostname = hostnameFromURI(url);
        if ( hostname === '' ) { return '{}'; }
        const domain = domainFromHostname(hostname);
        const out = { css: '', sc: [], ex: [], sv: false, pf: [] };
        // $elemhide / $generichide / $specifichide exceptions for this page
        const hide = { specific: true, generic: true };
        for ( const type of [ 'specifichide', 'generichide' ] ) {
            const r = snfe.matchRequest(fctx.fromDetails({ originURL: url, url, type }), 0b11);
            if ( r === 2 ) { hide[type === 'specifichide' ? 'specific' : 'generic'] = false; }
        }
        const r = cosmeticEngine.retrieveSpecificSelectors(
            { hostname, domain, url },
            {
                dontInject: true,
                noSpecificCosmeticFiltering: hide.specific === false,
                noGenericCosmeticFiltering: hide.generic === false,
            }
        );
        out.css = r.injectedCSS || '';
        out.ex = r.exceptionFilters || [];
        out.sv = hide.generic && r.disableSurveyor !== true;
        out.pf = r.proceduralFilters || [];
        if ( scriptletFnIndex.size !== 0 ) {
            const calls = new Map();   // normalized filter (JSON args) -> true
            const db = scriptletEngine.scriptletDB;
            const map = db.retrieveOne(hostname, domain);
            // retrieveOne() also returns ancestor (`hn>>`) and regex/path targets whatever the page is, leaving the
            // matching to uBO's own page-side script: only plain hostnames count here, the others are handled below
            const plain = hn => hn.endsWith('>>') === false && hn.includes('/') === false;
            for ( const [ rawargs, details ] of map ) {
                if ( details.matches?.some(plain) !== true ) { continue; }
                if ( details.excludeMatches?.some(plain) ) { continue; }
                calls.set(rawargs, true);
            }
            // Regex/path-based hostnames and filters bound to the frame's ancestors (`top.com>>##+js(...)`)
            const extra = new Set();
            db.retrieveSpecificsByRegex(extra, hostname, url);
            const topHostname = topOrigin ? hostnameFromURI(topOrigin) : '';
            if ( topHostname !== '' ) {
                const topDomain = domainFromHostname(topHostname);
                db.retrieveSpecifics(extra, `${topHostname}>>`);
                const entity = entityFromHostname(topHostname, topDomain);
                if ( entity !== '' ) { db.retrieveSpecifics(extra, `${entity}>>`); }
            }
            for ( const s of extra ) {
                if ( s.charCodeAt(0) === 0x2D /* - */ ) { continue; }
                const selector = s.slice(1);
                if ( extra.has(`-${selector}`) ) { continue; }
                calls.set(selector, true);
            }
            for ( const rawargs of calls.keys() ) {
                let args;
                try { args = JSON.parse(rawargs); } catch { continue; }
                const fnName = scriptletTokens.get(args[0]);
                const index = fnName === undefined ? undefined : scriptletFnIndex.get(fnName);
                if ( index === undefined ) { continue; }
                out.sc.push([ index, ...args.slice(1) ]);
            }
        }
        return JSON.stringify(out);
    },
    /** Selectors for the classes/ids a page contains (hashes as computed by uBO's content script). */
    generic(hostname, hashesJson, exceptionsJson) {
        const r = cosmeticEngine.retrieveGenericSelectors({
            hostname,
            hashes: JSON.parse(hashesJson),
            exceptions: JSON.parse(exceptionsJson),
        });
        return r?.injectedCSS || '';
    },
    /** The document-start script for WebView pages. `bridge` is the name of the JavascriptInterface object. */
    contentScript(bridge) {
        return contentTemplate
            .replace('/*$LIBRARY$*/', () => libraryCode)
            .replace('/*$PROCEDURAL$*/', () => proceduralTasks)
            .replace('$BRIDGE$', () => JSON.stringify(bridge));
    },
    hasLibrary() { return libraryCode !== ''; },
    ready() { return pslReady; },
};
globalThis.UBO = UBO;
