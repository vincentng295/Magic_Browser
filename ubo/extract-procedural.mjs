// node extract-procedural.mjs <uBO contentscript-extra.js> <out.txt>
// Takes the DOM side of uBO's procedural cosmetic filters (the PSelector* classes: :has-text(), :upward(), :xpath()...)
// verbatim, leaving out its vAPI-bound ProceduralFilterer, which content.template.txt replaces.
import fs from 'node:fs';
const s = fs.readFileSync(process.argv[2], 'utf8');
const idx = t => { const i = s.indexOf(t); if (i === -1) { throw new Error(`marker not found: ${t}`); } return i; };
const out = s.slice(idx('const nonVisualElements'), idx('const triggerDOMChange')) +
            s.slice(idx("// 'P' stands for 'Procedural'"), idx('class ProceduralFilterer'));
fs.writeFileSync(process.argv[3], out);
console.log('procedural tasks:', out.length, 'bytes');
