// Run with cwd = a uBlock checkout: node gen-resources.mjs <out.json>
// Exports uBO's builtin scriptlets as plain data (name, aliases, dependencies, function source) so the QuickJS bundle
// doesn't need the original ES modules: their code is injected into pages as text and must keep its original names.
import { builtinScriptlets } from './src/js/resources/scriptlets.js';
import fs from 'node:fs';
const out = builtinScriptlets.map(s => ({
    name: s.name,
    aliases: s.aliases ?? (typeof s.alias === 'string' ? [ s.alias ] : s.alias) ?? [],
    world: 'MAIN',                        // WebView has a single (page) world
    requiresTrust: s.requiresTrust === true,
    dependencies: s.dependencies ?? [],
    fnName: s.fn.name,
    code: s.fn.toString(),
}));
fs.writeFileSync(process.argv[2], JSON.stringify(out));
console.log(out.length, 'scriptlets,', fs.statSync(process.argv[2]).size, 'bytes');
