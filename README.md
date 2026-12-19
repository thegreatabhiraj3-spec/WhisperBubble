# Whisper Bubble

A floating mic bubble for Android that types what you say into any app,
powered by Groq's Whisper Large V3. It's a personal, no-weekly-word-cap
replacement for tools like Wispr Flow.

**How it works:** tap into a text field, tap the bubble, speak, tap the check mark.
The text appears in the field about a second later.

## Features

- **Translucent bubble.** Faint at idle so you can see through it (adjustable, 10 to 100%).
- **Only appears when you're typing.** It fades in when a text field is focused and fades out
  about a second after you leave. Switch to "Always visible" in settings if an app misbehaves.
- **Recording bar.** Tapping the bubble stretches it into a bar with a live waveform:
  **[X] [waveform] [pause] [check]**
  - **X** stops and throws the recording away. Nothing is sent.
  - **Pause** stops recording but keeps what you have. Tap it again to carry on.
  - **Check** finishes the recording and transcribes it.
- **History and word counts.** Words today, last 7 days (rolling), and all time, plus your last
  100 dictations. Tap one to copy it. You can turn saving the text off.
- Models: `whisper-large-v3` (default) or `whisper-large-v3-turbo`; pick a language or auto-detect.
- Drag the bubble anywhere; it snaps to the screen edge.
- If it can't type into a field, it copies the text to your clipboard.

## 1. Get a Groq API key (free)

Create one at <https://console.groq.com/keys>. It starts with `gsk_`.

## 2. Build the APK on GitHub

1. Push this folder to a GitHub repository (`git init`, `git add .`, `git commit`, `git push`).
2. Open the repo's **Actions** tab. **Build APK** runs by itself (about 3 to 5 minutes).
3. When it's green, open the run and download **WhisperBubble-apk** from *Artifacts*.
   Unzip it to get `WhisperBubble.apk`.

**Updating:** replace the files, commit and push again. New builds install over the old app
because every build is signed with the same key (`app/debug.keystore`). **Don't delete or
regenerate that file**, or Android will refuse to install updates over the old app.

**Nicer download link:** tag a release and the APK is attached to it automatically:
```bash
git tag v1.1.0 && git push origin v1.1.0
```

## 3. Install and set up (once)

1. Open the APK on your phone and allow "install unknown apps" when asked.
2. Open **Whisper Bubble**, paste your Groq key, and choose a model.
3. Tap **Allow microphone** and **Allow display over other apps**.
4. Tap **Turn on accessibility service**, find *Whisper Bubble text insertion*, and switch it on.
   This is what types the text and detects when you're in a text field.
   - **Android 13+ (sideloaded apps):** if the switch is greyed out, tap **Open App info**,
     tap the **⋮** menu, choose **Allow restricted settings**, then try again.
5. Tap **Start bubble**.

## Troubleshooting

| Problem | Fix |
|---|---|
| Bubble never appears | Check the accessibility service is on. Or set the bubble to "Always visible". Some apps with custom text fields don't report focus properly. |
| Bubble stays visible with the service off | That's intentional. Without the service it can't tell when you're typing. |
| Text lands in the clipboard, not the field | Turn on the accessibility service. Some apps block programmatic typing; paste manually. |
| "Invalid Groq API key" | Re-paste the key in the app. |
| "No speech detected" | The recording was nearly silent. Speak closer to the mic. |
| "Groq rate limit reached" | You hit Groq's free-tier limit. Wait a moment and try again. |
| Bubble disappears entirely | Some phones kill background apps. Disable battery optimization for Whisper Bubble. |
| Accessibility service turned itself off after an update | Switch it back on in Android's accessibility settings. |

## Privacy

- Your API key is stored only in the app's private storage on your phone.
  It is never in this repo, and Android backup is disabled for the app.
- The audio of each dictation is sent to Groq for transcription, then deleted from your phone.
- Saved dictation text (history) stays on your phone only, and you can turn it off or clear it.
  Word counts are just numbers.
- The accessibility service reads only whether a text field is focused, plus that field's text
  when inserting at the cursor. Nothing is logged or sent anywhere else. There is no analytics.
- `app/debug.keystore` is the standard public Android debug key. It exists only so builds
  stay updatable. It is not a secret.

## Build locally instead

Open the folder in Android Studio and press Run, or with JDK 17 and Gradle 8.9 installed:
```bash
gradle assembleRelease
```
The APK is written to `app/build/outputs/apk/release/`.

## Project layout

```
app/src/main/java/com/whisperbubble/app/
  MainActivity.kt       settings screen, permissions, start/stop
  HistoryActivity.kt    word counts and recent dictations
  BubbleService.kt      floating bubble, recording bar, flow control
  WaveformView.kt       the live waveform bars
  GroqClient.kt         Groq transcription request
  TextInsertService.kt  accessibility service: types text, detects focused fields
  History.kt            word counts and saved dictations
  Prefs.kt              saved settings, model and language lists
.github/workflows/build.yml   builds the APK on every push
```

## Ideas for later

Filler-word cleanup ("um", "uh") with a Groq text model, a custom dictionary
(Whisper accepts a `prompt` hint), and hold-to-talk.
