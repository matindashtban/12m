#!/usr/bin/env bash
set -euo pipefail

REPO="https://huggingface.co/Reza2kn/Bina-0.4-Microscopy-LiteRT/resolve/main"
DEST="app/src/main/assets/models"
mkdir -p "$DEST"

for file in reader.tflite det_main.tflite det_print.tflite vocab.json; do
  echo "Downloading official Bina Microscopy asset: $file"
  curl --fail --location --retry 4 --retry-delay 2 "$REPO/$file" -o "$DEST/$file"
done

test -s "$DEST/reader.tflite"
test -s "$DEST/det_main.tflite"
test -s "$DEST/det_print.tflite"
test -s "$DEST/vocab.json"
echo "Official Bina 0.4 Microscopy LiteRT assets are ready."
