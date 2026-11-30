Bina OCR Android
================
Persian-first offline OCR Android app based on the official Bina 0.4 Microscopy LiteRT model.

Model files are downloaded from the official Hugging Face repository during GitHub Actions build and bundled in APK assets: reader.tflite, det_main.tflite, det_print.tflite and vocab.json.

Upstream: https://huggingface.co/Reza2kn/Bina-0.4-Microscopy-LiteRT
License: CC BY-NC 4.0 (non-commercial use only).

Build using the Build Bina OCR APK GitHub Actions workflow. The APK is published as the bina-ocr-debug-apk workflow artifact.

Status: Initial Android project and model-packaging pipeline. The Kotlin port of page detection, line cropping, CTC decoding and RTL ordering is still required before OCR inference is functional. The initial UI is a scaffold, not a usable OCR release.
