#!/usr/bin/env bash
# Monta a extensão a partir de src/ no Linux (no Windows: build-extension.ps1):
#   build/chromium  -> Chrome, Chromium, Edge, Brave ("Carregar sem compactação")
#   build/firefox   -> Firefox (about:debugging, escolher manifest.json)
# Os pacotes das lojas (-Store) continuam só no script do Windows.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")"
for target in chromium firefox; do
    rm -rf "build/$target"
    mkdir -p "build/$target"
    cp -r src/. "build/$target/"
    cp "manifest.$target.json" "build/$target/manifest.json"
    echo "ok: $PWD/build/$target"
done
