Bina OCR Android
================

A Persian-first, fully offline Android OCR app built around the official **Bina 0.4 Microscopy LiteRT** model.

## Model and offline behavior

- Official model repository: https://huggingface.co/Reza2kn/Bina-0.4-Microscopy-LiteRT
- Pinned model revision: 89989479f5c0652ae40c7472e730711de2d433f0
- Required model assets: reader.tflite, det_main.tflite, det_print.tflite and vocab.json.
- The model weights are downloaded during the GitHub Actions build and bundled inside the APK. No model download or network connection is needed after installation.
- Model license: CC BY-NC 4.0. This build is for personal, non-commercial use and retains upstream attribution.

## Current implementation

- Native TensorFlow Lite inference for the two page-line detectors and the five reader width signatures.
- Image input and multipage PDF rendering through Android's document picker and PdfRenderer.
- CTC greedy decoding and Persian right-to-left text reconstruction.
- Column/row ordering and confidence filtering.

The Android port is still undergoing build and device validation. The upstream uses rotated minimum-area rectangles for line geometry; this first Kotlin port currently uses connected-component axis-aligned bounds, so skewed/rotated photos and complex page layouts still need parity improvements. A successful CI build alone is not considered proof of OCR accuracy on a phone.

## Build

Run the **Build Bina OCR APK** workflow in GitHub Actions. The debug APK is uploaded as the `bina-ocr-debug-apk` artifact after a successful build.
