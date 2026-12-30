#!/usr/bin/env bash
# Builds js/modem.wasm.js from the SDK's C++ modem. Needs Emscripten (emsdk) on the PATH.
set -euo pipefail
cd "$(dirname "$0")"
emcmake cmake -S . -B build -DCMAKE_BUILD_TYPE=Release > /dev/null
cmake --build build
cp build/modem.js ../js/modem.wasm.js
