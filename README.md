# Meghana – Complete Android AI Voice Assistant

## Included Features
1. **Wake Word & Silent Auto-Listen (Zero Beep):** Responds to `Meghana`, `Hey Meghana`, and `Ok Meghana` with *"Hmm, vintunna cheppu rama"* and reopens the microphone silently after replies.
2. **Instagram-Style 5-Tab Bar + Raised Center Orb:** `Home`, `Actions`, raised glowing `Voice` orb, `Notes`, and `Guide` (`How to Use Meghana`), plus reliable Back/Home navigation.
3. **Google-Style Floating Pop-Up Dock (`MeghanaOverlayService`):** Floats over any screen with dual fluid wave animation and quick action chips.
4. **Universal App Launcher:** Scans all installed apps dynamically via `PackageManager` (`open <any app name>`).
5. **Media, YouTube & Reels/Shorts Control:** Skips songs/videos via `MediaSessionManager` / `AudioManager` and swipes Reels/Shorts via `AccessibilityService` (`next`, `previous`).
6. **Continuous Voice Typing & Hands-Free Send:** Say `start typing` (or `type <sentence>`), speak naturally, and say `send` or `stop typing`.
7. **Smart Calling, Similar Contact Disambiguation & Incoming Call Announcer:** Reads matching contacts aloud when multiple names match, places direct calls (`ACTION_CALL`), announces incoming callers by name or digits, and handles `answer call` / `reject call`.
8. **Screen Lock & Keystore Vault Passphrase:** Locks screen on `lock` / `lock them` and verifies your encrypted passphrase on `open lock`.
9. **WhatsApp & Safe UPI Payments:** Confirmation-guarded handoff to WhatsApp, PhonePe, Google Pay, Paytm, and BHIM (manual UPI PIN only).
10. **Gemini Cloud / Live Search + Qwen Offline Fallback:** Google Search grounding for current queries and local offline fallback.

## Build & Setup in Android Studio
1. Open this folder in **Android Studio** and let Gradle sync.
2. Note: Add `kapt` or `ksp` for `androidx.room:room-compiler` if regenerating Room stubs, or run on device/emulator.
3. On your Android device, enable:
   - **Microphone, Contacts, Phone, Call Log** runtime permissions
   - **Display over other apps** (for the floating Pop-Up Dock)
   - **Accessibility -> Meghana Reels, Typing & Lock Assistant** (for Reels swipe, continuous typing, Send button click, and screen lock)
   - **Notification Access -> Meghana Media Controller** (for active media session skip/pause)

## v8.11.1 fixes
- Escaped inner quotes in ~27 Kotlin string literals (compile errors).
- Added KSP + room-compiler so Room generates its implementation.
- Added gradle-wrapper.properties (Gradle 8.9). If `gradlew` is missing, run `gradle wrapper` once or let Android Studio sync.
- Voice foreground service now requires RECORD_AUDIO before starting.
- Overlay service no longer declared as a microphone foreground service.
- Incoming-call TTS is shut down after speaking; `open lock` no longer matches words like "open lockscreen".

## v8.11.2 – Voice unlock with phone PIN (experimental)
- Privacy & Security now has a "Phone PIN" field (numeric, Keystore-encrypted).
- "Meghana, open lock <passphrase>" verifies the passphrase, wakes the screen, swipes up and taps the PIN via the Accessibility service.
- An unlock passphrase is now mandatory. Works only on phones that expose the lock screen to accessibility services.

## v8.11.3
- "Meghana, unlock phone" now unlocks directly; no spoken passphrase needed (saved phone PIN is used).

## v8.16.1 crash-hardening review
- Added missing `dp` import in MeghanaParrotFormationSplash (compile error).
- Keystore: encrypt/decrypt never throw; key is recreated if unusable.
- All ViewModel coroutines use a CoroutineExceptionHandler (no crash on background errors).
- Gemini Live: waits for `setupComplete` before streaming mic, handles binary frames, enables transcripts, cancels its scope on release, thread-safe stop.
- Overlay service: guarded startService/startActivity calls.
- Room: fallbackToDestructiveMigration; offline fallback no longer triggers on words containing "hi".

## v8.16.2 - mic only when called by name
- Mic is OFF by default. Turn on "Wake word" in Settings to enable name listening.
- With wake on, a foreground service listens only for "Meghana / Hey Meghana / Ok Meghana" (on-device recognition preferred, nothing recorded or sent). The mic is released the moment the name is heard.
- Hearing the name lights up the Meghana tile (pop-up), the app runs the command, and the tile hides when idle; then the service goes back to waiting for the name.
- "Auto-listen after replies" now defaults to OFF, so the mic closes after each answer.
- Manifest: added RecognitionService/TTS package-visibility queries (needed on Android 11+ for speech to work at all).

## v8.16.3 - continued conversation
- After "Meghana" (or a mic tap) Meghana keeps listening for follow-ups without the name, like Google. It ends after ~4 seconds of silence or when you say "thanks", "bye", "that's all", "no thanks".
- Actions that leave the app (call, open app, navigation) still close the mic.


## v8.39 – Offline wake-word engine replacement
- Replaced the background Android `SpeechRecognizer` wake-word restart loop with Sherpa-ONNX local keyword spotting using `AudioRecord`.
- Wake phrases configured: `Meghana`, `Hey Meghana`, and `Ok Meghana`.
- The first run downloads the English wake-word model once (the archive expands to about 38 MB; only the required model files are kept in app-private storage). Wake-word detection then runs offline.
- The wake-word engine releases the microphone when a phrase is detected or the main assistant takes over. Gemini and the existing command/response pipeline remain in place.
- The model is English wake-phrase focused; it does not change the language or model used for Telugu conversations.
- The first-run model download requires internet. This source patch has not been compiled or device-tested in this environment; build and verify on a real Android phone before replacing the existing installation.

## v11.4 – accessibility crash fix + 3D UI
- Fixed the crash when enabling Accessibility: the manifest declared `Meghna*` service/receiver classes, but the real classes are `Meghana*`, so Android could not instantiate them and the app crash-looped on launch.
- New 3D look: tilt-parallax perspective-floor backdrop, glass-slab cards with thickness/sheen/under-glow, floating 3D dock, hero orb with floor shadow on Home and Voice screens.
- Fuzzy wake name matching (magna / megna / maghna / "meg na" ...) and instant mic open after the wake word.

## v12 - fully offline commands + new UI
- Voice recognition now prefers the on-device recognizer (API 33+) with EXTRA_PREFER_OFFLINE. Download the offline speech pack once: Google app > Settings > Voice > Offline speech recognition.
- New offline commands: flashlight on/off, volume up/down/mute/max/set N, brightness up/down/set N (needs "Modify system settings"), recent apps, notifications, quick settings, power menu, camera, Wi-Fi/Bluetooth/hotspot/airplane panels (Android only allows the user to flip these).
- "play <song>" / "play music" plays songs stored on the phone via MediaStore (allow music access). "play X on <app>" hands off to that app.
- Alarms and timers now go to the system Clock app, so they really ring (before they were only saved in the DB).
- Offline-aware: no cloud call or weather lookup is attempted when there is no connection.
- The wake-word model (Sherpa-ONNX) still downloads once on first run; after that it works offline.
- New home screen: 3D hero orb, 8 offline quick-action tiles, cleaner chat bubbles, pill input; glass cards and floating dock restyled.
- NOT compiled in the authoring environment: build in Android Studio and run CommandParserTest.

## v13
- Assistant name is Meghana everywhere (app label, wake word, prompts, screens). Old "Meghna"/"Nexa" saved settings migrate automatically.
- New command: "Close all apps" / "Close all background apps" / "Clear recent apps" (needs Accessibility; also clears background processes).
- The Commands tab ("What to say") lists every command with 3 tappable phrases.


## v14 - next-level 3D visuals
- New `Scene3D.kt` background: GPU aurora (AGSL shader on Android 13+, soft gradient clouds on older phones or if the shader fails), 3-depth parallax starfield, neon perspective floor with horizon glow and light packets racing toward you, and four floating glass crystals with real 3D rotation, perspective and per-face lighting.
- Orb: rotating particle globe that passes behind AND in front of the orb (state-reactive speed/colour), plus expanding energy ripples (faint when idle, 3 rings while listening/thinking/speaking).
- Glass cards: thicker accent-tinted slab edge, corner light bleed, inner bottom shade.
- Dock: brighter rim light; the selected tab is a lit, bordered glass pill.
- Low-performance mode shows only soft static clouds; Reduced-motion freezes the scene. All layers read animation/tilt only in draw lambdas (no recomposition).
- NOT compiled in the authoring environment: build in Android Studio and check the Home + Voice screens on a real phone.
- Splash: hyperspace star tunnel that streams out of the logo point and calms down as the parrots form, ending with a shockwave ring (`SplashWarpField`).
- Pop-up dock: glass depth on the card (sheen, accent corner light, darker bottom, bright top bevel), a dimmer third wave plus neon glow on the wave ribbon, and a glossy glass-dome highlight on the minimised bubble.

## v8.17 - new look (matches reference designs)
- Home is now a chat screen: "MEGHANA AI" header, "Welcome back, <owner>", glass chat bubbles, and suggestion chips (Torch, Screenshot, Play music, Battery, Lock, Volume, Split screen) that replace the old tile grid.
- Voice stage uses new art (nexa_hero_stage, nexa_wave) with icon-style Live Chat / Mute and a ring-style Stop Mic with roaming parrots.
- Bottom bar has a notch for the raised orb; tabs are Home, Actions, Notes, Guide.
- Splash uses nexa_splash_ring (flying parrot ring).
- Floating dock chips: NEXT, CALL, WHATSAPP, UPI PAY.
- Not compiled in this environment - open in Android Studio, sync Gradle, and fix any import warnings.

## v8.17.1 - roaming parrots
- New NexaRoamingParrots composable: parrots fly in tilted loops around the orb, passing in front and behind with wing flap.
- Used on the Voice stage (around the plasma core) and on the Splash screen.

## v8.17.2
- Parrots also roam behind every screen once the app is open (Home, Actions, Notes, Guide, Settings). Off in Low-performance mode; slowed in Reduced motion.

## v13.1 - voice coding mode
- Greeting is now "Hmm, tell me".
- Say e.g. "Hey Meghana, write a VBA code to find duplicates in column C": the code is generated by Gemini (full length, 4096 tokens), shown in the chat as a code card with Copy / Share buttons, and saved under files/code/. Only "Done. Your code is ready in the app." is spoken.
- Needs internet + Gemini key. NOT compiled here: build in Android Studio.

## v13.2 - instant replies
- "Hmm, tell me" is spoken immediately on the wake word (local TTS, no network), then the mic opens.
- Gemini answers stream (streamGenerateContent): each sentence is spoken as soon as it arrives.
- Weak signal: 2.5 s connect / 6 s first-data timeouts, then the offline path answers instead of hanging.
- Repeated non-time-sensitive questions are answered from an in-memory cache (0 ms, works with no signal).
- NOT compiled here: build in Android Studio.

## v13.3 - continuous conversation
- After the wake word Meghana says "Hmm, tell me" (spoken), then keeps listening: whenever the mic closes only because of silence it re-opens, so you can keep asking without calling her name again.
- Ends only when you say bye / thanks / thank you / that's all / no thanks / nothing else (she replies "Okay, bye." or "You're welcome."). Safety stop after 10 minutes with no speech (change `10 * 60_000L` in RiyaViewModel.kt).
- NOT compiled here: build in Android Studio.

## v13.4 - only my voice (default ON)
- "Only my voice" is ON by default and has a quick switch on the Home screen (also in Settings). Enroll once (3 samples) so Meghana can recognise you; until enrolled she cannot tell voices apart and listens to everyone.
- Wake word: already checked against your voiceprint. Commands: now also checked (the mic audio is captured in parallel and compared with your voiceprint). If the phone does not allow parallel capture, it falls back to the old loudness check.
- Fix: after an app restart the saved voiceprint was compared with a different kind of voiceprint, so the owner could be rejected. The cached speaker model is now reloaded.
- Tune: similarity thresholds 0.86 (wake, RiyaVoiceForegroundService.kt) and 0.75 (commands, CommandVoiceGuard.kt).
- NOT compiled / device-tested here.

## v13.5 - rename the assistant
- Settings > "Assistant name" input. On Save, 10 misspellings/sound-alikes are generated automatically (WakeNameVariants.kt) and shown under the box; all of them (with Hey/Hi/Ok) wake her when the speech recognizer hears them.
- The old Meghana-only spellings and fuzzy rules apply only while the name is still Meghana-like.
- Background (hands-free) wake: the wake service restarts on rename and builds keywords for the new name + its misspellings from a rough letter->phoneme guess (SimpleG2P). Lines the wake model cannot understand are dropped; if none are usable it keeps listening for Meghana. Accuracy for new names needs real-phone testing.
- NOT compiled / device-tested here.

## v15 - Smart pack (12 new offline features + fixes)
New voice features (all offline except weather in the briefing):
- **Smart reminders that really ring.** "Remind me to call Mom at 6 pm", "remind me tomorrow at 7:30 am to walk", "in half an hour", "tonight". Uses AlarmManager: notification + spoken line even when the app is closed; re-scheduled after reboot. (Before, reminders only fired while the app was open.)
- **Read / clear lists:** "Read my shopping list", "What are my reminders", "Clear my shopping list".
- **Morning briefing:** "Start my day" → greeting, time, battery, weather, today's reminders, shopping count. **Night mode:** "Good night" → tomorrow's reminders + Do Not Disturb.
- **Navigation:** "Navigate to Hanamkonda bus stand", "Directions to Charminar by walk", "Take me to Kazipet station on bike" (Google Maps turn-by-turn).
- **SMS:** "Text Ravi saying I'm on my way" → message pre-filled, you tap Send.
- **Read notifications:** "Read my notifications", "Who messaged me" (uses the existing Notification Access).
- **Sound modes:** "Do not disturb on/off", "Silent mode", "Vibrate", "Ring mode".
- **Money maths (Indian format):** "EMI for 5 lakh at 9 percent for 5 years", "18 percent GST on 5000", "20 percent off 1500", "15% of 2400".
- **Countdowns:** "How many days until Christmas", "Days left until 15 August".
- **Voice control:** "Repeat that", "Speak slower", "Talk faster", "Speak normally".
- **Help:** "What can you do".
- All of the above are listed in the Guide tab.

Fixes:
- Commands that still contained the wake name ("Meghana, next track") went to the AI instead of the media parser. Fixed in `parseIntent`.
- "Remind me to pay 500 to Ravi at 5 pm" was parsed as a UPI payment. Now it is a reminder.
- Two stale unit tests (old "Riya" name, old Telugu default) updated.

Tests: new `SmartCommandsTest` (10 groups). All 31 tests (new + existing CommandParserTest + WakeFuzzyTest) pass on Kotlin 2.1. New Android code type-checks against the API 34 SDK. The full app was NOT built here; build in Android Studio.

First-run setup for the new features: allow **Alarms & reminders** (Android 12+, for exact reminder times), **Do Not Disturb access** (asked the first time you say "do not disturb"), and **Notification Access** (already used for media control).

New/changed files: `ai/SmartCommands.kt` (new), `service/ReminderReceiver.kt` (new), `test/.../SmartCommandsTest.kt` (new), `ai/AiEngineRouter.kt`, `ui/viewmodel/RiyaViewModel.kt`, `voice/OfflineDeviceActions.kt`, `service/NexaMediaNotificationListener.kt`, `service/NexaBootReceiver.kt`, `core/storage/RiyaDatabase.kt`, `AndroidManifest.xml`, `app/build.gradle.kts`.

## v15.1.0 - smarter voice agent
- Long-term memory: "remember that my sister is Anu", "what do you remember", "forget Anu", "forget everything". Saved on the phone; added to every Gemini prompt.
- More natural, human conversation style; follow-up awareness; one clarifying question when a request is ambiguous.
- Replies mirror the language you speak (English / Telugu / Hindi); Hindi text is spoken with a Hindi voice.

## v15.2.0 - daily briefing
- Say "good morning", "brief me" or "what's my day": greeting, date and time, weather for your default city, upcoming reminders/timers, and battery level in one spoken summary.
