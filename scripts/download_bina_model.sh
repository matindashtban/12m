#!/usr/bin/env bash
set -euo pipefail

MODEL_REVISION="89989479f5c0652ae40c7472e730711de2d433f0"
REPO="https://huggingface.co/Reza2kn/Bina-0.4-Microscopy-LiteRT/resolve/$MODEL_REVISION"
DEST="app/src/main/assets/models"
mkdir -p "$DEST"

# Required inference assets from the exact official Bina 0.4 Microscopy LiteRT release.
for file in reader.tflite det_main.tflite det_print.tflite vocab.json; do
  echo "Downloading official Bina Microscopy asset: $file"
  curl --fail --location --retry 4 --retry-delay 2 "$REPO/$file" -o "$DEST/$file"
  test -s "$DEST/$file"
done

# Keep the upstream reference implementation alongside the weights for the
# native Kotlin port and future parity checks. Some revisions may omit sidecars.
for file in microscopy_litert.py microscopy.py bina_rtl.py; do
  echo "Fetching upstream reference: $file"
  if ! curl --fail --location --retry 2 "$REPO/$file" -o "$DEST/$file"; then
    rm -f "$DEST/$file"
    echo "Warning: optional reference file $file is not available in this revision."
  fi
done

cat > "$DEST/MODEL_ATTRIBUTION.txt" <<'EOF'
Bina 0.4 Microscopy · LiteRT
Pinned revision: 89989479f5c0652ae40c7472e730711de2d433f0
Upstream: https://huggingface.co/Reza2kn/Bina-0.4-Microscopy-LiteRT
Base model: https://huggingface.co/Reza2kn/Bina-0.4-Microscopy
License: Creative Commons Attribution-NonCommercial 4.0 International (CC BY-NC 4.0).
This app is intended for personal, non-commercial use. Preserve attribution and license notices.
EOF

echo "Official Bina 0.4 Microscopy LiteRT weights and vocabulary are ready."
