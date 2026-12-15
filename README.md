# Argus Academy

Argus watches for SMITE 2, controls a dedicated OBS recording setup, and turns completed Conquest videos into a local match library. The timeline supports personal kills, deaths and assists, tower and Phoenix destruction, and Gold Fury, Fire Giant and Pyromancer captures.

## Run from source

Install JDK 25, Clojure CLI 1.12.8.1686, OBS Studio with WebSocket requests including `SetRecordDirectory`, FFmpeg with `libx264`, and Tesseract with English language data. Put `ffmpeg`, `ffprobe`, and `tesseract` on the PATH or set their absolute executable paths in the generated configuration.

```fish
read --silent --global --export --prompt-str 'OpenRouter API key ' OPENROUTER_API_KEY
clojure -M:run
```

The review interface opens at http://127.0.0.1:8765/. On the first run, Argus writes `config.edn` under `%LOCALAPPDATA%\ArgusAcademy` on Windows or `${XDG_DATA_HOME:-~/.local/share}/argus-academy` on Linux. Set `ARGUS_HOME` before launch to change this location. The database, original captures, and playback copies stay on the local machine. The OBS password is stored in this per-user configuration file.

## OBS setup

1. Open SMITE 2 in borderless windowed mode with the English default HUD. Use a 1920×1080 OBS canvas and output with no letterboxing or extra graphical sources.
2. Create an OBS scene called **Argus Academy** and make it the program scene. Name the game window source **SMITE 2 Window** and fit it to the canvas. Use Windows Window Capture, Linux Xcomposite on X11, or Linux PipeWire Window Capture on Wayland. Select the SMITE 2 window in the Wayland portal when prompted. If the portal loses its authorization, reselect the window in OBS.
3. Set the OBS recording format to MKV and disable automatic file splitting and remuxing. Argus uses a dedicated directory for each recording. Configure which audio sources OBS should include.
4. Enable the OBS WebSocket server and password authentication. Copy the password into `:password` in `config.edn` and restart Argus. Update `:port` if OBS uses a port other than 4455. For a nonstandard OBS installation, set `:obs-command` to the executable and arguments. The default Linux command uses the system-installed OBS.
5. Check the capture status in the review UI. Start and Stop can override a missed HUD transition. The Import form accepts an absolute path to a local video without capturing a new match.

The HUD profile in [resources/hud.edn](resources/hud.edn) is a candidate built from configurable cues. Set `:hud-profile` in `config.edn` to an absolute path to use a calibrated copy. Regions are normalized `[x y width height]` coordinates. Each state can combine OCR patterns with cropped templates. A template entry takes `:state` (`:live`, `:end` or `:lobby`), `:image` (path relative to the profile), `:region`, and optional `:tolerance` (average grayscale difference from 0 to 255, default 20). If a state has both templates and patterns, it requires a matching template and all configured patterns. Event rules match individual OCR lines. The confidence field is a heuristic indicator based on repeat confirmation.

## Package and enable capture at sign-in

Run `clojure -T:build package` with JDK 25 on each target OS. Install WiX on Windows for the MSI build and Debian packaging tools on Ubuntu for the DEB build. Artifacts go to `target/installers`. For an unpackaged executable JAR, run `clojure -T:build uber`, then `java -jar target/input/argus-academy.jar`.

After installing, run the setup script for the target platform once as the desktop user. On Windows, pass the installed executable path to `-Launcher` if it differs from the script default.

- Windows [packaging/enable-autostart.ps1](packaging/enable-autostart.ps1) registers an interactive per-user logon task.
- Ubuntu [packaging/enable-autostart.sh](packaging/enable-autostart.sh) installs an XDG desktop autostart entry.

Running the launcher a second time opens the review UI for the existing background instance. To restart after changing the configuration, stop the Argus process or log out and back in.

## Release validation

Exercise two consecutive live matches on Windows 11, Ubuntu Wayland and Ubuntu X11. Confirm OBS stays idle during the queue and draft, begins recording within three seconds of the playable HUD, and stops after the post-match screen. Include game relaunch, fresh graphical sign-in, alt-tab, an unrelated OBS recording, and a game exit during recording.

Calibrate the HUD profile using real footage, then evaluate on a separate set of at least ten matches and thirty examples per event type. Compare against manually labeled video times within two seconds, counting duplicate markers as false positives. The release thresholds are 90% precision and 80% recall per type. Run `ARGUS_TEST_MEDIA=1 clojure -M:test` on Linux to include the synthetic variable-frame-rate conversion and OCR integration test. On both operating systems, check seeks within half a second of each marker and exercise local imports, variable-frame-rate footage, low disk space, and analysis recovery.
