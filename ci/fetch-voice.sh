#!/usr/bin/env bash
# Downloads the offline voice engine (sherpa-onnx) and the Kokoro voice model, checks both against
# fixed hashes, and copies only what Aura needs into the app: the model, the voices, the English
# word list and espeak data (used for words missing from the list).
set -euo pipefail
cd "$(dirname "$0")/.."
AAR_URL=https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.13.8/sherpa-onnx-1.13.8.aar
AAR_SHA=633c24321e06b1fe79feafa03ea16cbc0f8a286641e2da3559bac91bdb13bd96
MODEL_URL=https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-multi-lang-v1_0.tar.bz2
MODEL_SHA=72c347230107ef8a31098ec4d468a605244beef5f1ed00db97efa13518800653
CACHE=${VOICE_CACHE:-$HOME/.cache/aura-voice}
mkdir -p "$CACHE" app/libs

get() {
  local url=$1 sha=$2 out=$3
  if [ ! -f "$out" ] || ! echo "$sha  $out" | sha256sum -c --status; then
    curl -fsSL --retry 3 -o "$out" "$url"
  fi
  echo "$sha  $out" | sha256sum -c
}

get "$AAR_URL" "$AAR_SHA" "$CACHE/sherpa-onnx-1.13.8.aar"
get "$MODEL_URL" "$MODEL_SHA" "$CACHE/kokoro.tar.bz2"
cp "$CACHE/sherpa-onnx-1.13.8.aar" app/libs/

DST=app/src/main/assets/kokoro
rm -rf "$DST"
mkdir -p "$DST"
TMP=$(mktemp -d)
tar -xjf "$CACHE/kokoro.tar.bz2" -C "$TMP"
K="$TMP/kokoro-int8-multi-lang-v1_0"
cp "$K/model.int8.onnx" "$K/voices.bin" "$K/tokens.txt" "$K/lexicon-us-en.txt" "$K/LICENSE" "$DST/"
cp -r "$K/espeak-ng-data" "$DST/"
find "$DST/espeak-ng-data" -maxdepth 1 -name '*_dict' ! -name 'en_dict' -delete
rm -rf "$TMP"
du -sh "$DST" app/libs/*.aar
