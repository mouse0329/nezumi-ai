# Android text-to-speech

Android supports VOICEVOX and Sherpa-ONNX-backed Kokoro, KittenTTS, and Piper models. Speech is generated locally and sent through the existing chat audio playback path. The neural engine is loaded on demand and released after ten minutes without synthesis.

## Model acquisition

The speech tab offers these Hugging Face repositories:

| Engine | Repository |
|---|---|
| Kokoro v1.0 fp32 | `csukuangfj/kokoro-multi-lang-v1_0` |
| Kokoro v1.0 int8 | `csukuangfj/kokoro-int8-multi-lang-v1_0` |
| Kokoro v1.1 fp32 | `csukuangfj/kokoro-multi-lang-v1_1` |
| Kokoro v1.1 int8 | `csukuangfj/kokoro-int8-multi-lang-v1_1` |
| KittenTTS Nano fp16 | `csukuangfj/kitten-nano-en-v0_1-fp16` |
| Piper en-US Lessac medium | `csukuangfj/vits-piper-en_US-lessac-medium` |

The speaches-ai fp16 Kokoro repository is not compatible with Sherpa-ONNX metadata requirements and is rejected. Other repositories can be entered manually, but Hugging Face models are not interchangeable: the selected engine must use a compatible Sherpa-ONNX model layout. The installer checks for required files before marking a model installed.

Downloads preserve repository directory structure, use the saved Hugging Face token when available, and are limited to 1 GiB and 1,500 files per model. The installed models are stored in the app's private files directory.

## Runtime notes

The Sherpa-ONNX Android AAR includes its own ONNX Runtime. The Gradle build renames it and updates the native dependencies so it can coexist with the app's Java ONNX Runtime.

Japanese text for Kokoro is analyzed with OpenJTalk and passed to Sherpa as phonemes. The OpenJTalk dictionary is installed when a VOICEVOX model is downloaded; Japanese synthesis reports an error if it is missing. Kokoro v1.0 includes Japanese voices, whereas v1.1 does not.

The current integration is Android-only. iOS and desktop synthesis are not included in this milestone.
