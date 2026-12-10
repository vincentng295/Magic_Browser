import './polyfill.js';
import * as sfp from './js/static-filtering-parser.js';
import { CompiledListReader, CompiledListWriter } from './js/static-filtering-io.js';
import { FilteringContext } from './js/filtering-context.js';
import { LineIterator } from './js/text-utils.js';
import publicSuffixList from './lib/publicsuffixlist/publicsuffixlist.js';
import punycode from './lib/punycode.js';
import { StaticNetFilteringEngine, FilterCompiler, MAX_TOKEN_LENGTH } from './js/static-net-filtering.js';

const snfe = new StaticNetFilteringEngine();

// Synchronous facade over uBO's static network filtering engine for the Magic Browser (QuickJS).
const fctx = new FilteringContext();
let pslReady = false;

function compileList({ name, raw }, compiler, writer) {
    if ( typeof raw !== 'string' || raw === '' ) { return ''; }
    const lineIter = new LineIterator(raw);
    if ( name ) { writer.properties.set('name', name); }
    const parser = new sfp.AstFilterParser({ maxTokenLength: MAX_TOKEN_LENGTH });
    while ( lineIter.eot() === false ) {
        let line = lineIter.next();
        while ( line.endsWith(' \\') ) {
            if ( lineIter.peek(4) !== '    ' ) { break; }
            line = line.slice(0, -2).trim() + lineIter.next().trim();
        }
        parser.parse(line);
        if ( parser.isFilter() === false ) { continue; }
        if ( parser.isNetworkFilter() === false ) { continue; }
        compiler.compile(parser, writer);
    }
    return writer.toString();
}

const UBO = {
    /** Parses the public suffix list (needed for $third-party / domain matching). */
    initPSL(raw) {
        publicSuffixList.parse(raw, punycode.toASCII);
        pslReady = true;
        return true;
    },
    /** Compiles one raw list; returns its compiled form (cacheable per list). */
    compile(name, raw) {
        return compileList({ name, raw }, new FilterCompiler(), new CompiledListWriter());
    },
    /** Replaces all filters with the given compiled lists (array of strings) and commits. */
    useCompiled(compiledLists) {
        snfe.reset();
        for ( const compiled of compiledLists ) {
            if ( typeof compiled === 'string' && compiled !== '' ) {
                snfe.fromCompiled(new CompiledListReader(compiled));
            }
        }
        snfe.freeze();
        snfe.optimize();
        return true;
    },
    /** @returns 0 no match, 1 block, 2 allow (exception filter matched) */
    match(url, originURL, type) {
        return snfe.matchRequest(fctx.fromDetails({ originURL, url, type }));
    },
    /** Whether the last match() was a block with the "important" option. */
    important() { return snfe.isBlockImportant(); },
    filterCount() { return snfe.getFilterCount(); },
    ready() { return pslReady; },
};
globalThis.UBO = UBO;
