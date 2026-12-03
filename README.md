# TickWatch

**Make your Wear OS watch tick like a real mechanical watch - with any watch face, including custom ones.**

Samsung's built-in "Ticking sound" setting only works with a few stock watch faces, and modern custom watch faces (Watch Face Format) cannot play sound at all. TickWatch is a small standalone app that adds the ticking itself: real recorded watch movements, played in perfect rhythm whenever the screen is lit - plus a stopwatch and a countdown timer that tick like a real movement.

- **Real watch sounds.** Beats extracted from recordings of real mechanical movements, cleaned of hum and hiss, with several variants per beat so the movement sounds alive rather than looped. Synthesized sounds are included as well.
- **Authentic rhythms.** 1 beat/s like a quartz second hand, or 5, 6 and 8 beats/s like real mechanical calibres (18,000 / 21,600 / 28,800 vph).
- **Sample-accurate timing.** No timers, no "limping" rhythm: beats are written into a continuous audio stream and locked to the system clock.
- **Ticks when you look.** Plays while the screen is lit, including raise-to-wake, and fades in softly. Keeps ticking for 0-60 s after the screen goes off and fades out (or always, if you prefer). Silent in Do Not Disturb, Bedtime, Theater, Mute, and during calls.
- **Ticking stopwatch.** Start it from the tile: it ticks in your rhythm, rings a soft "ding-dong" every 15 seconds and a deeper gong with a short vibration every minute - you can time a round or a plank without looking. Works with the screen off.
- **Countdown timer that speeds up.** Once wound, the watch ticks without a break until zero - starting at 1 beat per second and racing faster and faster towards the end, so you can *hear* how much time is left. At zero a bell rings until you stop it.
- **Battery protection.** Ticking pauses below a charge you choose and in battery saver, and comes back on its own. Costs nothing in standby.
- **Sync with seconds, or free-running.** Beats can land exactly on the second hand step, or run perfectly even on their own.
- **Battery friendly.** By default the audio output is fully released while the screen is off.
- **Two tiles**: ticking on/off with the stopwatch (live time, start/pause, reset), and the timer (live countdown). Plus a settings app.
- **No internet permission**, no data collection, works without a phone.
- Languages: English, Ukrainian, Russian.

Requirements: Wear OS 3 or newer (Android 11+). Developed on a Samsung Galaxy Watch 7; it should work on any Wear OS watch with a speaker.

---

## Install

### 1. Download

Open **[Releases](../../releases)** and download the latest `TickWatch-x.y.z.apk`.

### 2. Enable debugging on the watch

1. **Settings → About watch → Software information** → tap **Software version** 5-7 times until "Developer mode turned on" appears.
2. **Settings → Developer options**:
   - **ADB debugging** → on
   - **Turn off automatic Wi-Fi** → on (otherwise the watch may drop Wi-Fi while connected to the phone over Bluetooth)
   - **Wireless debugging** → on
3. Make sure the watch is connected to the **same Wi-Fi network** as your phone or computer. If the connection fails, temporarily turn off Bluetooth on the watch.

### 3. Install the APK

**From your phone (no computer needed).** Install an APK installer for Wear OS, for example *WearLoad*, *GeminiMan WearOS Manager* or *Wear Installer 2*. Enter the IP address and port shown on the watch under **Wireless debugging** (for the first pairing, use **Pair new device** and its code), pick the `.apk` and install. Confirm "Allow debugging" on the watch.

**From a computer.** Download Google's [SDK Platform-Tools](https://developer.android.com/tools/releases/platform-tools) (it contains `adb`, about 15 MB), then:

```
adb pair <ip>:<pairing-port>        # once, with the code from "Pair new device"
adb connect <ip>:<port>             # port from the main "Wireless debugging" screen
adb install -r TickWatch-x.y.z.apk
```

Turn **Wireless debugging** off afterwards - it drains the battery.

### Updating

Download the new release and install it the same way: it installs over the old version and keeps your settings.

> Early test builds (before 1.1) were signed with a different key. If an update fails with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`, uninstall the old version once: `adb uninstall ua.pavlenko.tickwatch`.

---

## Use

1. Open **TickWatch** on the watch and turn the switch on.
2. Pick a **rhythm** and a **sound**. While ticking is off, every choice plays a short preview; while it is on, changes are heard live.
3. Set the **volume**. The overall loudness is the watch's **Media** volume (Settings → Sounds and vibration → Volume).
4. Add the **tile**: swipe left to your tiles, touch and hold one → scroll to the end → **+** → **TickWatch** (or in the Galaxy Wearable app: **Tiles → Add**). The left button toggles ticking, the right one starts the stopwatch, the chip opens the settings. Add the **TickWatch timer** tile the same way.

### Timer

On the **timer tile**: set the time with **-1 min / +1 min** and press **Start** (tap the time to open the full screen and set any minutes and seconds). Or open **Timer** in the app.

- Once started, it **ticks continuously until zero** - with the screen off and in Do Not Disturb, Bedtime, Theater and Mute too. You wound it on purpose.
- The rhythm **accelerates**: about 1 beat/s at the start, barely faster through the first third, then quicker and quicker up to 8 beats/s at the very end. For 10 minutes: ~1.3 beats/s at 3:20, ~3 at 6:40, ~6 at 9:00. The full screen shows the current rate.
- The last beat falls exactly on zero, and there the **bell rings** ("ding-ding" + vibration every 2 seconds) until you press **Stop** - on the tile, in the app or in the notification. If nobody stops it, it falls silent after 5 minutes.
- **Pause** continues exactly where it stopped. A call pauses the sound only; the time keeps counting.
- The timer takes precedence over the stopwatch: while it runs, the stopwatch keeps counting silently.

### Stopwatch

Start it with the stopwatch button on the tile, or from the app (**Stopwatch** under the main switch).

| Moment | Sound |
|---|---|
| Start | Soft "ding-dong" - the first beat plays at once |
| Every second | Your chosen rhythm and sound, counted from the start (not from the clock) |
| Every 15 s | Soft "ding-dong", like the quarters of a minute repeater |
| Every minute | Deeper gong + short vibration, exactly when the gong is heard |

- While it runs, the tile shows the live time with **Pause** and **Reset**; tap the time to open the full screen (minute ring with the four 15-second marks, tenths of a second).
- You started it on purpose, so it plays with the screen off and in Do Not Disturb, Bedtime, Theater and Mute. A call pauses the sound; the time keeps counting.
- It works even if ticking itself is off. The signals stay audible at volume 0.
- Pause and resume continue exactly where it stopped. The tile shows whole seconds, rounded (it is counted by the tile renderer); the full screen is exact.
- The time survives closing the app. After a watch restart a running stopwatch is reset.

### Options

- **Sync with seconds** (on by default). Every N-th beat is aligned to the start of a system second - the same moment your watch face moves its second hand. This matters most at 1 beat/s. Speakers add a little latency, so fine-tune it with **Offset** (shown only while sync is on): if the sound comes *before* the hand, move it to plus; if *after*, to minus. Turn sync **off** for a free-running movement: beats are exactly 1/N s apart and are never corrected.
- **Screen off: 0-60 s / always** (default: silent). How long normal ticking continues after the screen goes off or into AOD; during the last 1.5 s it fades out. Turning the screen back on brings it up again without a restart. While ticking in the dark the app keeps the CPU awake, so "always" costs noticeably more battery.
- **Battery protection: below 15 %** (default; off / 10 / 15 / 20 / 30 %). Normal ticking pauses below this charge, and also while the system **battery saver** is on (separate switch). It comes back only at +5 % (no flickering at the boundary) or at once on the charger. A running timer or stopwatch is never interrupted. The battery is read only when the screen turns on or while sound plays - the protection itself costs nothing in standby.
- **Fade-in.** Whenever ticking starts (e.g. you raise your wrist), it rises from silence over 0.6 s instead of starting abruptly.

### When it ticks

| Situation | Ticking |
|---|---|
| Screen lit (raise to wake, tap, button) | Ticks |
| Screen off / always-on display (AOD) | Silent, no battery use. Or ticks for the chosen **Screen off** time, then fades out |
| Do Not Disturb, Bedtime | Silent |
| Sound mode **Mute** | Silent |
| Sound mode **Vibrate** | **Ticks** (ticking is not a notification) |
| Battery below the protection threshold, or battery saver | Silent (resumes at +5 % or on the charger) |
| Call or incoming call | Silent (the stopwatch and timer keep counting) |
| Timer or stopwatch running | Ticks and signals regardless of the screen, silent modes and battery protection |
| Bluetooth headphones connected | Ticks from the watch speaker, not in the headphones |
| Music playing | Music is not paused (no audio focus is taken) |
| Watch restarted | Off - turn it on again from the tile (no autostart by design) |

The ongoing "Ticking is on" notification is hidden by default on Wear OS 4+, because the app deliberately does not ask for notification permission. This does not affect how it works.

---

## Troubleshooting

| Problem | What to do |
|---|---|
| No sound | Check the watch **Media** volume and the app's volume slider. The status under the main switch shows why it is paused. |
| Status says "Paused: …" | Turn that mode off. "Vibrate" does not silence ticking, "Mute" does. |
| Doesn't tick on raise-to-wake | Open **Diagnostics → Event log** in the app, raise your wrist and look at what the system reported (`display=`, `interactive=`). Please include this log in a bug report. |
| "Paused: low battery" | Battery protection: charge the watch, or lower / turn off the threshold under **Battery protection** in the app. Ticking also pauses in battery saver unless you turn that switch off. |
| "Audio output error" | Turn the screen off and on - the app retries. If it keeps happening, report it with the event log. |
| "Remove restrictions" does nothing | Many watches (including Galaxy Watch) don't implement this system screen. It is **optional** - ticking runs as a foreground service and works without it. Advanced: `adb shell dumpsys deviceidle whitelist +ua.pavlenko.tickwatch` |
| Tile shows an old state | The system sometimes delays tile updates; the button always works. |
| `adb` can't find the watch | Toggle Wireless debugging off and on, then `adb connect` with the new port. Check that the watch is really on Wi-Fi (not only Bluetooth). |

For developers: Logcat tags `TickEngine`, `TickService`, `SilenceMonitor`.

---

## How it works

```
 Tiles ──► ToggleActivity ─┐
 App (MainActivity,        ├──► TickController ──► TickService (foreground service)
      StopwatchActivity,   │          │             │  ScreenMonitor: display state + screen broadcasts
      TimerActivity) ──────┘   StopwatchStore       │  after-screen-off timer, wake lock, vibration
                               TimerStore           │  SilenceMonitor: DND, Mute, Theater, Bedtime, calls
                                                    │  BatteryMonitor + BatteryGuard: protection
                                                    ▼
                                               TickEngine (audio thread)
                                                    │  BeatScheduler (BeatGrid / TimerGrid) + FrameClock
                                                    ▼
                                              AudioTrack ──► watch speaker
```

**Why typical "ticking apps" stutter, and what this one does instead:**

1. **No timers.** "Play a sound once per second" jitters by 5-30 ms: Android wakes threads imprecisely and starting a sound has variable latency. At 8 beats/s this is clearly audible.
2. **One continuous audio stream.** `TickEngine` feeds `AudioTrack` an uninterrupted 48 kHz PCM stream and writes each beat into it with **sample accuracy** (~0.02 ms). The rhythm is driven by the audio hardware clock, not by the thread scheduler.
3. **Locked to real time, smoothly.** With sync on, `AudioTrack.getTimestamp()` tells when each frame is actually heard and `FrameClock` maps "beat time" to "frame index". Right after start the output latency is still unknown, so the first precise timestamp moves the target grid by tens of ms. `BeatScheduler` never jumps there: each beat may move at most 3 % of an interval relative to the previous one (3.75 ms at 8 beats/s), so corrections glide in over a few beats and two beats can never collide.
4. **Beats on a grid from an origin** (`BeatGrid`). For normal ticking it is an even grid from the Unix epoch, so every N-th beat lands exactly on a second boundary - in step with the second hand, not with the moment you turned the screen on. For the stopwatch it is an even grid from the moment of **Start**: the start beat plays at once (the audio path needs ~0.2 s), the next beats glide onto the grid within seconds, and every 15 s / 60 s signal is then exact to the sample. The timer uses `TimerGrid`: tempo 1 + 7·p³ over the progress p, integrated into beat times and scaled so that the last beat falls exactly on zero. After a pause, beats already heard are never repeated.
5. **Clean starts.** Sound begins immediately on an estimated output latency instead of waiting for the first `AudioTimestamp`; the measurement that follows is glided in. Every start fades in, the end of the after-screen-off time fades out (an envelope applied per beat). The minute vibration is posted for the exact moment the gong leaves the speaker (`AudioTimestamp` and `Handler.postAtTime` share the monotonic clock).
6. **Real screen detection.** A button press makes the watch "interactive" and sends `ACTION_SCREEN_ON`, but raise-to-wake may only light the display. `ScreenMonitor` therefore also follows the physical display state (`STATE_ON` vs. `STATE_DOZE` for AOD).
7. **Battery.** By default audio runs only while the screen is lit; when it turns off, the `AudioTrack` is released (speaker amplifier off) and the service sleeps until the next display change. A partial wake lock is held only while actually making sound in the dark (after-screen-off time, stopwatch, timer). Battery protection reads the level on demand and listens for changes only while the screen is on or sound plays.

| File | Purpose |
|---|---|
| `audio/BeatClock.kt` | Timing math: `BeatClock`, `FrameClock`, `BeatScheduler`, `StopwatchMarks`, `BeatVariation` (unit-tested) |
| `audio/TimerGrid.kt` | Accelerating beat times of the timer (unit-tested) |
| `audio/TickEngine.kt` | Audio thread, beat mixing, fades, stopwatch signals, timer bell |
| `data/Stopwatch.kt`, `data/Timer.kt` | Stopwatch and timer state (unit-tested) and their storage |
| `audio/WavDecoder.kt`, `SoundBank.kt` | Loading WAV beats from `res/raw`, cache |
| `audio/TickPreview.kt` | Preview in the settings |
| `service/TickService.kt` | Foreground service: decides when to play |
| `service/ScreenMonitor.kt` | Is the screen really lit |
| `service/SilenceMonitor.kt` | Silent modes and calls |
| `service/BatteryGuard.kt` | Battery protection decision (unit-tested) and battery reading |
| `service/TickStatus.kt` | Current state + diagnostics event log |
| `tile/TickTileService.kt` | Ticking tile, with the live stopwatch time |
| `tile/TimerTileService.kt` | Timer tile, with the live countdown |
| `ui/MainActivity.kt` | Settings screen (Compose for Wear OS) |
| `ui/StopwatchActivity.kt`, `ui/TimerActivity.kt` | Full-screen stopwatch and timer |
| `tools/extract_ticks.py` | Extracts clean beats from a recording of a real watch |
| `tools/gen_sounds.py` | Synthesizes the "Synth" sounds |
| `tools/gen_marks.js` | Synthesizes the stopwatch signals and the timer bell (struck-gong model) |

Unit tests cover rhythm accuracy, no lost or duplicated beats, smooth start-up corrections, robustness to clock jumps and audio-clock drift, the stopwatch (start beat, exact 15 s / 60 s signals, pause and resume), the timer (accelerating grid, last beat exactly at zero, ringing and auto-stop, pause and resume), battery protection with its margin, and the WAV decoder.

---

## Build from source

**With GitHub Actions (no Android Studio).** Fork the repository, open **Actions** and enable workflows. Every push builds the app, runs the unit tests and (on `main`) publishes a release with the `.apk`. You can also start a build manually: **Actions → Build APK → Run workflow**.

**Locally.** Android Studio (open the project folder), or from the command line with JDK 17 and the Android SDK:

```
./gradlew testReleaseUnitTest assembleRelease
# -> app/build/outputs/apk/release/app-release.apk
```

**Signing.** All builds are signed with `app/tickwatch.keystore`, so updates install over each other. The key is public on purpose (this is a sideloaded hobby app). If you distribute your own builds, replace it with your own keystore in `app/build.gradle.kts`.

---

## Add your own sound

The best source is a recording of a real watch: 20+ seconds, as quiet a background as possible, the watch close to the microphone.

```
pip install numpy scipy            # + ffmpeg for mp3 input
python tools/extract_ticks.py my_watch.mp3 mywatch app/src/main/res/raw --variants 3 --muffled mywatchsoft --preview previews
# noisy recording with 100+ beats? add --average
```

The script detects the rhythm, removes hum, hiss and tonal whine, picks the most typical "tick" and "tock" beats (or, with `--average`, aligns hundreds of beats to a fraction of a sample and averages them, like a timegrapher, which lowers the noise by about √N), trims and level-matches them. Listen to the files in `previews`, then add an entry to `TickSound` in `data/TickSettings.kt` and its name to `res/values*/strings.xml`.

Manual files work too: any WAV (8/16/24/32-bit or float, mono or stereo, any sample rate - the app resamples to 48 kHz), 20-60 ms long, **no silence at the start** (or the beat will be late against the second hand), lowercase file names.

---

## Sound credits

- **Vintage** - derived from "Mechanical clock ticking for one minute" by *spinopel* ([Pixabay](https://pixabay.com/), Pixabay Content License).
- **Automatic**, **Steel** - derived from recordings of real automatic watches supplied to the project. If you are the author of one of these recordings and want it credited differently or removed, please open an issue.
- **Synth** sounds - synthesized by `tools/gen_sounds.py`.
- **Stopwatch signals and timer bell** - synthesized by `tools/gen_marks.js`.

Watch brand names are trademarks of their owners; this project is not affiliated with any watch manufacturer.
