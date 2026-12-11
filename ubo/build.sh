#!/usr/bin/env bash
# Builds app/src/main/assets/ubo/ubo.js: uBlock Origin's static network filtering engine (GPLv3),
# bundled for QuickJS. Needs: git, node (npx), network. Run from the repository root: ubo/build.sh
set -euo pipefail

UBO_COMMIT=d68bab052e417af44d656f99a4aff862efcf91b2   # gorhill/uBlock; bump together with VERSION in AdBlock.kt
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

git init -q "$WORK/ubo-src"
git -C "$WORK/ubo-src" fetch -q --depth 1 https://github.com/gorhill/uBlock.git "$UBO_COMMIT"
git -C "$WORK/ubo-src" checkout -q FETCH_HEAD
SRC="$WORK/ubo-src"

B="$WORK/build"; mkdir -p "$B/js" "$B/lib"
for f in arglist-parser base64-custom biditrie dynamic-net-filtering filtering-context hnswitches hntrie jsonpath \
         redirect-resources regex-analyzer s14e-serializer static-dnr-filtering static-filtering-parser \
         static-net-filtering static-filtering-io tasks text-utils uri-utils url-net-filtering urlskip \
         cosmetic-filtering static-ext-filtering-db mrucache scriptlet-filtering-core redirect-engine \
         make-scriptlets make-utils safe-replace; do
    cp "$SRC/src/js/$f.js" "$B/js/"
done
cp -R "$SRC/src/lib/csstree" "$SRC/src/lib/regexanalyzer" "$SRC/src/lib/publicsuffixlist" "$B/lib/"
cp "$SRC/src/lib/punycode.js" "$B/lib/"
cp "$SRC/LICENSE.txt" "$ROOT/ubo/LICENSE-uBlock-Origin.txt"
# Magic Browser glue: uBO's publicsuffix.js uses top-level await; logger.js and background.js are background-page
# modules that the cosmetic/scriptlet engines import but barely use
cp "$ROOT/ubo/src/publicsuffix.js" "$ROOT/ubo/src/logger.js" "$ROOT/ubo/src/background.js" "$B/js/"
cp "$ROOT/ubo/src/entry.js" "$ROOT/ubo/src/polyfill.js" "$ROOT/ubo/src/content.template.txt" "$B/"
# uBO's scriptlet framework templates (text) and its builtin scriptlets (as data, from the original ES modules)
mkdir -p "$B/tpl"
node "$ROOT/ubo/extract-procedural.mjs" "$SRC/src/js/contentscript-extra.js" "$B/procedural-tasks.txt"
cp "$SRC/src/js/scriptlet-begin.template.js" "$B/tpl/scriptlet-begin.template.txt"
cp "$SRC/src/js/scriptlet-end.template.js" "$B/tpl/scriptlet-end.template.txt"
cp "$ROOT/ubo/gen-resources.mjs" "$SRC/"   # imports are relative to the script, so it runs from inside the checkout
( cd "$SRC" && node gen-resources.mjs "$ROOT/app/src/main/assets/ubo/scriptlets.json" )

mkdir -p "$ROOT/app/src/main/assets/ubo"
( cd "$B" && npx --yes esbuild@0.25 entry.js --bundle --format=iife --target=es2022 --minify --legal-comments=none --loader:.txt=text \
    --outfile="$ROOT/app/src/main/assets/ubo/ubo.js" )
# Public suffix list (Mozilla, via uAssets), used for $third-party matching
curl -fsSL https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/thirdparties/publicsuffix.org/list/effective_tld_names.dat \
    -o "$ROOT/app/src/main/assets/ubo/psl.dat"
echo "Built $(wc -c < "$ROOT/app/src/main/assets/ubo/ubo.js") bytes from uBlock $UBO_COMMIT"
