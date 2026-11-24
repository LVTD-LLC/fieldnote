#!/usr/bin/env bash
set -euo pipefail
mkdir -p "$(dirname "$0")/../apps/android/app/src/main/assets/models"
cd "$(dirname "$0")/../apps/android/app/src/main/assets/models"
fetch() {
  local name="$1" url="$2" digest="$3"
  if echo "$digest  $name" | sha256sum --check --status 2>/dev/null; then return; fi
  curl --fail --location --retry 3 -o "$name.part" "$url"
  echo "$digest  $name.part" | sha256sum --check
  mv "$name.part" "$name"
}
whisper=https://huggingface.co/ggerganov/whisper.cpp/resolve/5359861c739e955e79d9a303bcbc70fb988958b1
minilm=https://huggingface.co/Xenova/all-MiniLM-L6-v2/resolve/751bff37182d3f1213fa05d7196b954e230abad9
fetch speech.bin "$whisper/ggml-base.en-q5_1.bin" 4baf70dd0d7c4247ba2b81fafd9c01005ac77c2f9ef064e00dcf195d0e2fdd2f
fetch encoder.onnx "$minilm/onnx/model_quantized.onnx" afdb6f1a0e45b715d0bb9b11772f032c399babd23bfc31fed1c170afc848bdb1
fetch vocab.txt "$minilm/vocab.txt" 07eced375cec144d27c900241f3e339478dec958f92fddbc551f295c992038a3
reader=https://huggingface.co/onnx-community/mobilebert-uncased-squad-v2-ONNX/resolve/a8d7291835b8b6481505577f2aa98db0d3a4f601
fetch reader.onnx "$reader/onnx/model_quantized.onnx" a59cc2b740b9ad10299e3280bc9e7ef325a3fa98b9e39f1d9a8ebfb9d2384083
