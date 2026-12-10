<p align="center"><img src="docs/logo.png" width="160" alt="Hey Jude logo"></p>

# Hey Jude

A personal, hands-free voice assistant for Android. Say the wake word (default "Gang", changeable in
Settings — mine is "Hey Jude"), then ask: call or message someone on WhatsApp, play a song on Spotify,
open apps, post an Instagram story, set reminders, toggle Wi-Fi/flashlight, check the weather, or just ask a question.
Replies come in English or Hindi.

## How it works

- **Wake word, on the phone:** the owner teaches their own wake word in Settings (12 takes + some normal
  talk). It is matched live with MFCC features + subsequence DTW (`voice/PersonalWake.kt`), and it keeps
  learning from confirmed real uses. A stock [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) keyword
  spotter is a backup for "Gang". Nothing leaves the phone until the wake word is heard.
- **Voice lock:** a speaker-embedding model checks it's the owner talking.
- **Brain:** Google Gemini (function calling) decides what to do; skills live in `skills/`.
- **Screen control:** an AccessibilityService drives apps (WhatsApp, Spotify, Instagram, quick settings).
- **Memory, reminders, routines:** stored on the phone (`memory/`).

## Build

1. Android Studio (AGP 9.x, JDK from Android Studio's `jbr`), min SDK 26.
2. Get a free Gemini API key from [Google AI Studio](https://aistudio.google.com/apikey). Either put it in
   `local.properties` as `GEMINI_API_KEY=...` or paste it into the app's Settings later.
3. `./gradlew assembleRelease` (or Run from Android Studio) and install on your phone.
4. In the app: grant microphone, contacts, notifications and accessibility, record your voice, and teach your wake word.

## Debugging

The app writes `diag.log` to `/sdcard/Android/data/com.personal.assistant/files/`
(`adb pull` it). `tools/wake_tune.py` mirrors the wake-word matcher in Python for tuning on a PC.
`tools/make_icon.py` draws the logo and app icon (the orb from `ui/Reactor.kt`).

Personal project, not on the Play Store.
