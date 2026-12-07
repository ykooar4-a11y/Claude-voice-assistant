# Claude Voice for Android

"Hey Claude" on your phone: always listening (with a permanent notification),
pauses during calls or whenever another app uses the mic, talks back, and can
play music, open apps, set alarms/timers, search Google and more.

## Build and install (one time, ~20 minutes, mostly waiting)

### Option A: Android Studio (on your PC)
1. Install **Android Studio** from developer.android.com/studio (all defaults).
2. Unzip this folder. In Android Studio: **File → Open** and pick the `claude-voice-android` folder.
   Wait for "Gradle sync" to finish (first time downloads a lot). If it offers to
   upgrade the Android Gradle Plugin, you can say yes.
3. On your phone: **Settings → About phone → tap "Build number" 7 times** (turns on Developer options),
   then **Settings → System → Developer options → USB debugging: on**.
4. Plug the phone into the PC with USB, accept the "Allow USB debugging?" prompt on the phone.
5. In Android Studio, pick your phone in the device dropdown at the top and press the green ▶ **Run** button.

(No cable? **Build → Build App Bundle(s)/APK(s) → Build APK(s)**, then copy
`app/build/outputs/apk/debug/app-debug.apk` to your phone and open it. Allow "install unknown apps" when asked.)

### Option B: GitHub builds it for you (no Android Studio)
Put this folder in a GitHub repository. The included workflow builds the APK automatically:
**Actions → Build APK → latest run → Artifacts → Claude-Voice-apk**. Unzip, copy the APK to the phone, install.

## First launch
1. Paste your Anthropic API key (the same one as your PC works).
2. Allow the microphone and notifications.
3. Tap **Allow opening apps** (lets Claude open Spotify, Clock etc. while you're in other apps)
   and **Allow** for battery (stops Android killing it).
4. The first start downloads a 40 MB offline wake-word model. Then say **"Hey Claude"**.

## Things to try
- "Hey Claude, play Blinding Lights on Spotify" / "pause" / "next song" / "volume to 40 percent"
- "Set a timer for 12 minutes" / "Wake me up at 6:45 on weekdays" / "Show my alarms"
- "Open WhatsApp" / "Open the camera" / "Turn on the flashlight"
- "Google the best empanadas near me" / "Show me Lima on Google Maps"
- "What's the weather tomorrow?"
- Or tap **Talk**. The notification also has Talk / Mute / Quit buttons.
- **Chat**: type in the box for a normal text chat with full written answers (silent unless you switch on
  "Read typed replies aloud"). **＋ New chat** starts fresh.

## Best accuracy
Say **"Hey Claude"**, wait for the beep, then speak: your request then goes through Google's speech
recognition, which is very accurate. Saying it all in one breath also works, but uses the phone's
offline recogniser, which is rougher (Claude is told to work out what you meant if a word comes out wrong).

## Good to know
- **Battery**: always-on listening uses some battery (offline recognition runs on the phone).
  Use **Mute** when you don't need it, or Quit from the notification.
- **After a reboot**, open the app once to start listening again (Android doesn't let
  microphone apps start themselves at boot).
- **Spotify** playback by name uses Android's "play from search", the same thing Google Assistant
  uses, so no Spotify developer setup is needed. On a free account, Spotify may shuffle.
- **Timers and alarms** go into your phone's real Clock app.
- If Claude seems permanently "Paused", some phones keep the mic reserved for their own assistant.
  Turn off "Pause while other apps use the mic" in ⚙ Settings.
- **Voices**: ⚙ → Voice lists every English voice on your phone, with a preview. Install more under
  Android Settings → Text-to-speech → Speech Services by Google → Install voice data.

## Works offline (built-in commands)
These are handled right on the device, so they work **without internet** and **don't use any API credit**
(even when you're online): timers, alarms and reminders, play/pause/skip, volume, opening apps,
Google/YouTube searches, and the time and date, the flashlight, and "play X" in your music app. Everything else goes to Claude when you're online.
With no internet, Claude Voice tells you it's offline and sticks to these.
Turn it off in Settings ("Do simple commands on ...") if you'd rather Claude handled everything.

## Wake word troubleshooting
- Settings → **High-accuracy wake word** (on by default) uses a bigger offline model that copes much better
  with accents and background noise. It's a one-time 130 MB download (use Wi-Fi).
- Settings → **Show what the wake-word listener hears** prints "👂 heard: ..." in the chat, so you can see
  whether it's hearing "hey claude" or something else.
- Settings → **Speech language** must match the language you speak your requests in.

## Music and noise
- When you say "Hey Claude", music pauses while I listen and comes back (lowered) while I answer.
  Settings → "When you say Hey Claude while music is playing" lets you choose pause / turn down / leave it.
- **Noise reduction** (on by default) uses the phone's call-quality echo and noise cancelling so I can hear
  you over music playing from the phone and background noise. If music sounds odd on your phone, turn it off.
