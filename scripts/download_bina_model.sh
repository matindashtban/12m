#!/usr/bin/env bash
set -euo pipefail

REPO="https://huggingface.co/Reza2kn/Bina-0.4-Microscopy-LiteRT/resolve/main"
DEST="app/src/main/assets/models"
mkdir -p "$DEST"

# Exact files published by the official Bina 0.4 Microscopy LiteRT release.
FILES=(
  reader.tflite
  det_main.tflite
  det_print.tflite
  vocab.json
  microscopy_litert.py
  microscopy.py
  bina_rtl.py
  LICENSE
)

for file in "${FILES[@]}"; do
  echo "Downloading official Bina Microscopy asset: $file"
  curl --fail --location --retry 4 --retry-delay 2 "$REPO/$file" -o "$DEST/$file"
  test -s "$DEST/$file"
done

echo "Official Bina 0.4 Microscopy LiteRT weights, vocabulary, reference pipeline and license are ready."
