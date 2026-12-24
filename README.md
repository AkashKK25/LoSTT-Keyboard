# LoSTT Keyboard (Android)

A voice keyboard that runs 100% on your phone, powered by **[Sherpa-ONNX](https://github.com/k2-fsa/sherpa-onnx)** with Parakeet, Moonshine or Whisper models. Audio never leaves the device.

## Features
- Tap-to-toggle or hold-to-talk dictation with a live volume bar.
- Voice page with common punctuation, plus letter (QWERTY), number/symbol and emoji pages, all the same height.
- Setup screen with one-tap model download (resumable) or offline import of a `.tar.bz2` archive.
- Options: number row on the letter keyboard; compact or Android emoji picker.

## Build with GitHub Actions
Push the project to a new GitHub repository. The **Build Android APK** workflow downloads the Sherpa-ONNX AAR, builds a debug APK and uploads it as the `lostt-keyboard-apk` artifact.

To build locally instead, put `sherpa-onnx-2.0.2.aar` in `app/libs/` and run `gradle assembleDebug` (Gradle 8.9, JDK 17).

## Set up on your phone
1. Uninstall any older copy, then install the APK.
2. Open **LoSTT Keyboard**, allow the microphone, turn the keyboard on and choose it.
3. Download a speech model.
