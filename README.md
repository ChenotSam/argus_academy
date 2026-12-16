# Argus Academy

Argus Academy turns first-person SMITE 2 Conquest recordings into a local match
library with a seekable event timeline. You can import an existing MP4, have
Argus control an OBS recording, or try the standalone GStreamer recorder and
import its output.

| Goal | Where to start |
| --- | --- |
| Analyze an MP4 you already have | [Quick start](#quick-start) |
| Record matches from the Argus interface | [OBS capture](#obs-capture) |
| Test 1080p recording without OBS | [GStreamer recording prototype](#gstreamer-recording-prototype) |
| Build an installer | [Package and enable capture at sign-in](#package-and-enable-capture-at-sign-in) |

## Conquest draft

Open **Draft Simulator** to control both teams locally. Order starts six
alternating bans. Picks follow Order, Chaos, Chaos, Order, Order, Chaos,
then Chaos, Order, Order, Chaos. Click a portrait to lock in the current ban
or pick. For a missing god, type its full name and click its initials.

For a **fearless series**, choose **Add fearless bans** once per previous game.
You can queue several games before selecting gods. Each tenth ban advances
to the next unfinished game. Once all groups are full, the current draft
resumes. Choose **Done editing** to resume early.
Click a filled slot to remove a ban. **Next game** carries forward the six bans
from a completed draft and keeps earlier bans. Picks remain available.
**New draft** restarts only the current game. **New series** or reloading
the page clears all games.

## Match review preview

Choose a match from the library. The **Imported** and **Recorded** filters
let you narrow the list by source.

![Match library showing five sample matches with gameplay thumbnails and durations](docs/images/match-library.png)

Click an event icon to jump to the action. With **Pre-roll** set to 5 seconds,
playback starts five seconds before the event. A number on an icon groups nearby
events of the same type. Click it to choose which one to review.

![Sample match with gameplay above a seven-track timeline showing assists, eliminations, structures, and objectives](docs/images/match-review.png)

## Quick start

### 1. Install the prerequisites

- **Java 21 or newer.** Use a JDK to build the JAR. Use JDK 25 for
  the installer build. Check your version with `java --version`.
- **Clojure CLI** for running from source or building. Check with
  `clojure -Sdescribe`. For direct Windows capture, use native Windows Java and
  Clojure, or the standalone JAR. [Clojure installation guide](https://clojure.org/guides/install_clojure)
- **FFmpeg and FFprobe** on PATH. Use an FFmpeg build with `libx264` if you plan
  to record with OBS, since Argus uses it to prepare browser-compatible playback.
  Check with `ffmpeg -version` and `ffprobe -version`. You can also configure
  [absolute executable paths](#configuration-and-local-data).

OBS is optional for importing MP4s. On NixOS, you can enter a shell with
`nix-shell -p clojure ffmpeg` to make the source-run tools available for the
session.

### 2. Configure OpenRouter

Create an OpenRouter API key with available credits and network access to
`openrouter.ai`. The app reads `OPENROUTER_API_KEY` from its environment. The
browser and saved timelines can open without a key. A new analysis needs it for
uncached predictions. [Create an OpenRouter key](https://openrouter.ai/settings/keys)

Run the commands for your shell from the repository root. The key prompts keep
the secret out of shell command history. Keep the key out of `config.edn` and Git.

**Fish**

```fish
read --silent --global --export --prompt-str 'OpenRouter API key ' OPENROUTER_API_KEY
clojure -M:run
```

**Bash**

```bash
read -rsp 'OpenRouter API key ' OPENROUTER_API_KEY
printf '\n'
export OPENROUTER_API_KEY
clojure -M:run
```

**PowerShell**

```powershell
$key = Read-Host "OpenRouter API key" -AsSecureString
$env:OPENROUTER_API_KEY = [System.Net.NetworkCredential]::new('', $key).Password
Remove-Variable key
clojure -M:run
```

For an existing JAR, use the same key setup and replace `clojure -M:run` with the
[JAR launch command](#package-and-enable-capture-at-sign-in). Stop any running
Argus instance before changing the key, PATH or configuration. Starting a second
instance opens the existing one and leaves its environment in place.

### 3. Import and review a match

1. Open [the local review page](http://127.0.0.1:8765/) if it does not open
   automatically. Leave Argus running. Use `clojure -M:run --background` to
   skip opening the browser.
2. Under **Match library**, click **Import video**, choose an MP4, and click **Import**. Argus stores a
   local copy for playback. To use the original in place, expand **Import by
   path**, enter its absolute path, and keep the file there.
3. Select the match card and watch the timeline populate. Click a marker to seek.

Imports accept MP4 with 8-bit 4:2:0 H.264 video and optional AAC-LC audio.
Argus checks the video with FFprobe before queuing it. `data/` is an optional
working folder for videos and Git ignores its contents. To convert a recording
that does not meet the import requirements, write a compliant MP4.

```sh
ffmpeg -i input.mkv -map 0:v:0 -map "0:a:0?" -c:v libx264 -pix_fmt yuv420p -c:a aac -profile:a aac_low -movflags +faststart match.mp4
```

Imports, retries, and completed OBS recordings send uncached full-frame JPEG
samples to [Liquid d1.2 through OpenRouter](https://openrouter.ai/liquid/d1.2/).
Each uncached sample uses one potentially billable request. At 2 FPS, a
30-minute match uses about 3,600 requests on a first scan. Audio and video files
stay on your machine. Failed scans can incur charges for requests already sent.

## Configuration and local data

Argus creates `config.edn` on first launch. The browser’s **Capture setup** panel
shows its exact path.

| Platform | Default application data directory |
| --- | --- |
| Windows | `%LOCALAPPDATA%\ArgusAcademy` |
| Linux | `$XDG_DATA_HOME/argus-academy` or `~/.local/share/argus-academy` |

Set `ARGUS_HOME` before launching to choose a different directory. It contains
`config.edn`, `matches.sqlite` for match data and cached decisions,
`recordings/` for OBS output by default, and `library/` for imported copies
and prepared playback files.

Edit the keys inside the existing EDN map and restart Argus. For FFmpeg on
Windows, forward slashes work in EDN strings, for example
`:ffmpeg "C:/ffmpeg/bin/ffmpeg.exe"` and `:ffprobe "C:/ffmpeg/bin/ffprobe.exe"`.
On Linux, use the paths printed by `command -v ffmpeg` and `command -v ffprobe`.
If the commands come from a Nix shell, start Argus in that shell.

| Setting | Default | What it controls |
| --- | --- | --- |
| `:review-port` | `8765` | Local browser interface on `127.0.0.1` |
| `:ffmpeg`, `:ffprobe` | `"ffmpeg"`, `"ffprobe"` | Executable names on PATH or absolute paths |
| `:scan-fps` | `2` | Frames sampled per second. Allowed values are 1, 2, and 4 |
| `:decision-concurrency` | `4` | Concurrent requests. Allowed values are 1–16. Lower this after HTTP 429 errors |
| `:decision-max-requests` | `6000` | Limit on new requests per analysis attempt. Lower FPS or raise the limit for longer clips |
| `:decision-threshold` | `0.8` | Minimum score for accepting a model prediction |
| `:tower-threshold` | `0.9` | Additional filter for tower predictions |
| `:recordings` | `recordings/` under the app data directory | Location for new OBS recordings |
| `:minimum-free-bytes` | `2147483648` | Free space required for OBS capture |
| `:live-decisions` | `false` | Automatic OBS match start and stop |
| `:post-match-buffer-seconds` | `25` | Extra recording time after a detected match end |

## Review and reanalysis

Queued matches show their position. While processing, Argus shows the current
stage, elapsed time, estimated remaining time when available, and how many
frames were newly checked or reused from the cache.

### Timestamped match notes

Choose **Player** or **Coach** below the timeline. The timestamp follows playback
while you type. **Save note** records the current position. Pause first to
keep a specific moment. Editing preserves the original time unless you choose
**Follow playback**.

To display game time, pause the VOD, open **Sync game clock**, enter the
scoreboard time (for example, 12:34), and click **Sync**. Argus saves one
offset per match. This changes all note labels, including earlier ones, but
never moves their video positions. If the game clock stops while the recording
continues, one offset cannot match both sides of the pause. Choose **Use video
time** to restore recording timestamps.

Each list is sorted by video time. Click a timestamp to jump directly to that
moment without pre-roll. **Edit** lets you change the text or timestamp.
Both lists are visible to anyone using the local library. Notes survive
reanalysis and are deleted when you remove the match.

### Match timeline

Use **Library** to return to the video grid. Select **Imported** or **Recorded**
to browse by source. Card previews show the first accepted event when available
and use an early frame otherwise. Open a card to review the match. Click a marker on the seven synchronized
tracks to seek five seconds before the event. Adjust **Pre-roll** or turn it off.
Numbered groups open a list of nearby events. The selected event shows its score
below the tracks. Click its timestamp there to jump directly to the evidence.

Click or drag across a track to scrub. Use the mouse wheel or **+** and **−**
to zoom, then scroll horizontally to pan. Click the zoom multiplier to fit the
entire match. Use **Tracks** to hide individual lanes or filter by category.
Previous and next navigate only visible events.

| Shortcut | Action |
| --- | --- |
| Space | Play or pause |
| Left / Right | Seek five seconds |
| Shift + Left / Right | Previous or next visible event |
| + / − | Zoom in or out |
| F | Toggle fullscreen video |

During analysis the timeline updates every 1.5 seconds. Select any event to seek
while processing continues. The live total includes all accepted events, and the
timeline count reflects the selected filter. Scores and classifications may change
as further frames arrive. An interrupted scan retains its partial timeline in
SQLite. During development reanalysis, **Show last completed timeline**
switches back to the previous results. Fully cached scans publish their rebuilt
timeline in one update.

Select a finished or failed match and choose **Remove from library** to remove
its entry and timeline. Original recordings and playback copies stay on disk.
You can import the original again later.

### Reusing decisions

**Run analysis again** is available only in development mode. Stop any running
Argus instance and start it with `clojure -M:run --dev` to enable the button. For
the packaged JAR, add `--dev` after the JAR path. A normal launch disables
manual reanalysis.

The desktop scanner commits each valid provider response to the `frame_decisions`
table in the local `matches.sqlite` database, including negative decisions,
probabilities and any reported usage. It stores neither screenshot files nor API
keys in this cache. Removing a match keeps the cache for future imports.

In development mode, use **Run analysis again** after an interruption. Argus checks the playback file's
SHA-256 hash and reuses answers for matching frame timestamps, model, prompt and
preprocessing version. A partial scan decodes the video again and sends only missing
samples. Requests still in flight at shutdown may need repeating. Changing the
sampling rate reuses shared timestamps. Changing the model, prompt or video content
requires fresh decisions.

A successful scan also saves its timestamp list in `completed_scans`. At the same
sampling rate, Argus can rebuild the timeline after a threshold or grouping change
without decoding frames or contacting OpenRouter. The video must still be available
for fingerprinting. Earlier runs made before caching was introduced have no saved
frame responses.

### Paused matches

Each sampled frame includes a pause question in the same request. A pause score
of 50% or more blocks all event markers immediately.
Two consecutive samples at or below 20% confirm resumed play. Argus then checks
both samples for events, preserving their original seek times. A single
unconfirmed resume sample at the end of the recording is discarded. Frame
requests and caching continue throughout the pause so Argus can detect the resume.

The v3 detector shows **Titan destroyed** in the **Match end** track. Two consecutive
unpaused samples must meet both the event threshold and 90% Titan confidence.
The first sample supplies the seek time. Only one Titan marker is shown per match.
Existing v1 and v2 decisions lack Titan scores. Reanalyzing an older recording
requires a fresh paid scan once, then subsequent runs can reuse the v3 cache.

### Reviewing model scores

Timeline percentages show the score that triggered each prediction. They do not
measure accuracy. **Compare frame scores** shows the independent answers for that
frame and the threshold applied. A later frame can refine an elimination to a
personal kill or death, so the scoring frame may follow the seek timestamp.
Older timelines show their saved scores. In development mode, reanalysis with a
complete cache populates the comparison without new API requests.

The timeline starts a separate respawn timer for each neutral objective. The
working defaults in seconds are `:objective-respawn-seconds {:gold-fury 240
:fire-giant 300 :pyromancer 180}`. Adjust individual values in `config.edn` for
the recording's patch and restart. These are estimates from the pilot footage.
The timers exclude detected pauses. Cuts or speed changes can still affect grouping.
Expand a capture to inspect suppressed predictions. They cannot restart the
timer. Towers, phoenixes, and combat events remain independent. Existing matches
use the new timers without another analysis or API request.

The Conquest review timeline accepts at most 12 tower destructions. It ranks
predictions by score and counts a known team, lane and tier only once. Most
predictions lack those identifiers. The provisional `:tower-threshold` of 0.90
adds a review filter on top of the scan threshold. Expand **Excluded tower
predictions** to inspect lower scores, duplicates and overflow. Phoenixes are
counted separately.

## OBS capture

Argus's **Start recording** and **Stop** controls use a separate OBS Studio
process over localhost. Install OBS Studio with obs-websocket **5.3 or newer**
for the `SetRecordDirectory` request. On Linux, make `obs` available on PATH.
On Windows, Argus looks for OBS under Program Files. For a different install,
set `:obs-command` to a vector with the executable and arguments, such as
`["C:/Apps/obs-studio/bin/64bit/obs64.exe" "--minimize-to-tray"]`.
[OBS WebSocket protocol](https://github.com/obsproject/obs-websocket/blob/master/docs/generated/protocol.md#setrecorddirectory)

1. Open SMITE 2 in borderless windowed mode. In OBS, create a scene named
   **Argus Academy** and make it the active program scene. Add an enabled game
   window source named **SMITE 2 Window** and fit it to the canvas. Argus checks
   both names. Use **Window Capture** on Windows, **Window Capture (Xcomposite)**
   on X11, or **Window Capture (PipeWire)** on Wayland. On Wayland, select the
   game window in the desktop picker when prompted.
2. Set the OBS canvas and output to **1920×1080**. Under recording settings,
   choose **MKV**, disable automatic file splitting and remuxing, and check the
   audio sources you want. Argus expects one MKV in each capture directory.
3. In OBS, open **Tools → WebSocket Server Settings**. Enable the server and
   password authentication. Put the password in `:password` in Argus's
   `config.edn`. If you change the WebSocket port from 4455, update `:port`
   in the same file. `:review-port` controls the browser interface.
4. Restart Argus with the API key set. With the game open and its picture
   visible in OBS, click **Start recording** in Argus, then **Stop** after a
   short test. The finished recording queues for analysis automatically. The
   conversion step prepares a separate playback-compatible MP4.

### Automatic recording

Manual capture is the default. Set `:live-decisions true` and restart Argus for
automatic recording. Launching SMITE 2 lets Argus connect to or launch OBS.
Recording starts after two consecutive playable Conquest HUD detections. Live
detection sends additional billable OBS screenshot requests outside the
post-match request limit.

Argus starts the default 25-second buffer after two high-confidence Titan
detections, or a Titan detection followed by the results screen. Three
consecutive results detections also trigger a buffered stop. Live model
requests pause during the countdown. Manual Stop, game exit, and low disk
space bypass the buffer. Set `:post-match-buffer-seconds` to change the length.

## GStreamer recording prototype

The prototype runs separately from the match library. It uses Java GStreamer
bindings to record a 720p or 1080p, 30 fps H.264 MP4 in the Argus JVM. It stops after the
specified number of seconds (1–300) and saves the MP4 once GStreamer finishes
writing it. Use a new output filename in an existing folder. The prototype runs
without OBS or an OpenRouter key. Importing its output for analysis uses the
normal OpenRouter workflow.

### Windows 11

Build a standalone JAR on the development machine with
`clojure -T:build record-prototype`. Copy `target/argus-gst-prototype.jar` to
the gaming PC. On that PC, install 64-bit Java 21 or newer and the current
[GStreamer MSVC x86-64 runtime](https://gstreamer.freedesktop.org/download/#windows)
with the capture, audio and encoding plugins. Open PowerShell
in the folder containing the JAR. Set the runtime path for the current shell,
using the folder you picked in the installer.

```powershell
$gst = "$env:LOCALAPPDATA\Programs\gstreamer\1.0\msvc_x86_64"
$env:Path = "$gst\bin;$env:Path"
gst-inspect-1.0 d3d11screencapturesrc
gst-inspect-1.0 wasapi2src
java --enable-native-access=ALL-UNNAMED -jar .\argus-gst-prototype.jar test .\gst-test.mp4 5 --resolution 1080p
```

Open SMITE 2 in borderless windowed mode, then record a 20-second sample.

```powershell
java --enable-native-access=ALL-UNNAMED -jar .\argus-gst-prototype.jar windows .\gst-smite.mp4 20
```

Windows mode defaults to 1080p30 and captures audio from the game process and
its children. It uses Media Foundation H.264 when available. Use a fresh output
filename for each run. Add `--software` to force x264, `--resolution 720p` to
lower resolution, or `--no-audio` for a video-only test. Live Windows capture
and game audio still need validation on a gaming PC. For a system-wide
GStreamer installation, set `$gst` to
`"$env:ProgramFiles\gstreamer\1.0\msvc_x86_64"` if you used the default folder.

### NixOS and Wayland

From the repository root, load the native libraries and build the Wayland helper.

```sh
nix-shell scripts/gstreamer/shell.nix
mkdir -p target
cc -shared -fPIC -Wall -Wextra -o target/libargus-gst-portal.so \
  scripts/gstreamer/portal.c $(pkg-config --cflags --libs gio-unix-2.0)
clojure -M:record-prototype test target/gst-test.mp4 5
```

The test records a generated image and tone. To try a real recording, open SMITE 2,
run the Wayland command, and select the game window in the desktop prompt.

```sh
clojure -M:record-prototype wayland target/gst-smite.mp4 20 --resolution 1080p
```

Window capture is silent by default. For audio, run `pactl list short sources`
and pass the desired `.monitor` name after the duration. A monitor captures
all audio routed to that output. Use an output dedicated to the game for
game-only audio.

To test whether the desktop remembers the window across launches, prefix the
Wayland command with `env ARGUS_GST_RESTORE_FILE=target/gst-restore-token`. Use the
same token file and a fresh MP4 name on the second run. The desktop decides
whether to restore the selection or prompt again. You can play the output
directly or import it into Argus.

## Package and enable capture at sign-in

To build an executable JAR, run `clojure -T:build uber` from the repository root.
Then launch it from a shell with the OpenRouter key set.

```sh
java --enable-native-access=ALL-UNNAMED -jar target/input/argus-academy.jar
```

For an installer with a Java runtime, run `clojure -T:build package` with JDK 25
on the target OS. Windows uses WiX and produces an MSI. Debian or Ubuntu uses
Debian packaging tools and produces a DEB. Installers go to `target/installers`.
The build clears `target/`, so keep any recordings and test files you want to
retain elsewhere. The application still needs the media tools and the OBS setup
for live capture. [JDK packaging prerequisites](https://docs.oracle.com/en/java/javase/25/jpackage/packaging-overview.html)

After installing, optionally run the platform's autostart script as the desktop
user. It starts Argus at graphical sign-in.

- **Windows** — Run `powershell -File .\packaging\enable-autostart.ps1` from the
  repository root. Pass `-Launcher "C:\path\to\ArgusAcademy.exe"` if the launcher
  is elsewhere. The default path is `%LOCALAPPDATA%\ArgusAcademy\ArgusAcademy.exe`.
  [Windows autostart script](packaging/enable-autostart.ps1)
- **Debian or Ubuntu** — Run `sh packaging/enable-autostart.sh` after installing
  the DEB. The script expects `/opt/argus-academy/bin/ArgusAcademy`.
  [Linux autostart script](packaging/enable-autostart.sh)

Autostart needs `OPENROUTER_API_KEY` and executable paths in the graphical
session environment. Variables set in one terminal do not carry over to a
scheduled task or desktop launcher. For testing, stop the existing background
instance and launch the app from your configured terminal.

## Troubleshooting

| Symptom | What to check |
| --- | --- |
| Browser fails to open | Open [127.0.0.1:8765](http://127.0.0.1:8765/) directly. If you changed `:review-port`, use that port. |
| Startup reports an address already in use | Stop the process using the port or set a different `:review-port` in `config.edn` and restart. |
| `Cannot run program "ffmpeg"` or the MP4 cannot be inspected | Check both executables from the launch shell or set their absolute paths in `config.edn`. |
| Missing key, HTTP 401, or HTTP 402 | Check the key and available OpenRouter credits, then restart from the shell that exports the key. |
| HTTP 429 or request limit reached | For 429, lower `:decision-concurrency`. For long recordings, lower `:scan-fps` or adjust `:decision-max-requests`. Restart after changing settings. Manual reanalysis is available in development mode. |
| OBS asks for setup or reports a WebSocket error | Check password authentication, `:password`, the WebSocket `:port`, and OBS's installed version. |
| Argus says to open SMITE 2 while the game is already open | Check the game process name. On Linux, launch through Steam. If Task Manager shows `Hemingway-Win64-Shipping.exe` on Windows, set `:game-process-pattern "(?i)hemingway-win64-shipping[.]exe$"` and restart. |
| OBS shows a blank game image | Check the active scene, enabled source, and window selection. Reauthorize the window if the Wayland portal selection expired. |
| GStreamer reports a missing DLL or element on Windows | Make sure Java and the runtime are both 64-bit, the runtime's `bin` directory is on PATH, and `gst-inspect-1.0` finds the elements in the Windows setup section. Try `--software` if hardware encoding fails. |

## Developer checks

Run `./scripts/lint.sh` with clj-kondo installed. This imports dependency
configuration and checks source and test namespaces. Editors using
clojure-lsp can open the repository root directly.

### Clojure MCP

In a trusted Codex project, `.codex/config.toml` launches `clojure -T:mcp`.
The server starts its own nREPL on a random loopback port with the test
directory on the classpath. No separate REPL is required. To start a
standalone editor REPL, run `clojure -M:nrepl`.

Run `codex mcp list` from this directory to check registration. In a new
session, ask Codex to evaluate `(+ 1 2)` with `clojure_eval` to check the
connection.

### Tests

Run `clojure -M:test` from the repository root. The tests use a temporary
localhost server and mocked model replies. On Linux, run
`env ARGUS_TEST_MEDIA=1 clojure -M:test` with FFmpeg and FFprobe on PATH to
include the media integration tests.

### Browser client

Edit the ClojureScript namespaces in `frontend/argus/`. The library and API
calls live in `app.cljs`, playback controls in `timeline.cljs`, the tier editor
in `tiers.cljs`, and timestamped notes in `notes.cljs`. Draft controls live in
`draft.cljs`. Shared DOM and event helpers live in `ui.cljs`.

The JVM and browser both load pure rules from `shared/argus/`. This includes
the roster, draft rules, match states, event labels, timeline calculations,
and game clock conversion. The desktop process controls recording, local
storage, media processing, and model requests.

The first `clojure -M:run` or `clojure -M:test` compiles the client. Subsequent
runs reuse the bundle until the sources or compiler settings change. To update
a running app, run `clojure -M:cljs` and reload the page. The build uses the
JVM ClojureScript compiler and requires no Node installation.

The generated `resources/public/academy.js` is ignored by Git. The JAR build
recompiles it before packaging. Run `clj-kondo --lint frontend shared dev/argus` to
check the browser and build code.

### Release validation

With live decisions enabled, exercise two consecutive live matches on Windows 11, Ubuntu Wayland and Ubuntu X11. Confirm OBS stays idle during the queue and draft, begins recording within three seconds of the playable HUD, and stops after the post-match screen. Include game relaunch, fresh graphical sign-in, alt-tab, an unrelated OBS recording, and a game exit during recording.

Calibrate the decision threshold using real footage, then evaluate on a separate set of at least ten matches and thirty examples per event type. Compare against manually labeled video times within two seconds, counting duplicate markers as false positives. The release thresholds are 90% precision and 80% recall per type. On both operating systems, check seeks within half a second of each marker and exercise local imports, variable-frame-rate footage, low disk space, and analysis recovery.

### SMITE 2 verifier pilot

The developer CLI works separately from desktop imports. It uses the desktop config’s `:ffmpeg` path and falls back to FFmpeg on PATH.
These optional offline examples use manually authored response fixtures and a
local copy of the Guan Yu VOD. The VOD is not included in the repository.

```sh
clojure -M:verify analyze-window data/HE*73mFosXaaEs*.mp4 73mFosXaaEs 161000 5 target/blood test/fixtures/first-blood.json
clojure -M:verify analyze-window data/HE*73mFosXaaEs*.mp4 73mFosXaaEs 119000 5 target/normal test/fixtures/combat.json
clojure -M:verify replay target/blood
```

Pass the video path, recording ID, start offset in milliseconds, frame count
(1 or 3–5), a new output directory and optionally a response JSON file.
**Omitting the response file sends the screenshots to OpenRouter and may incur charges.**
Live runs submit one Liquid d1.2 decision per frame and require `OPENROUTER_API_KEY` in the developer environment.
Keep the key out of desktop builds. The command saves numbered 960-pixel-wide
JPEGs about 500 ms apart, source presentation offsets in `frames.edn`, the raw
`response.json` and validated `result.edn` including usage when provided.
Replay reads the saved manifest and response locally and rewrites the result.
The reviewed positive shows First Blood on frame 03 at 162000 ms. The negative
includes lane combat and a level-up. Neither fixture measures hosted model accuracy.

### Candidate volume experiment

For these 1920×1080 constant 60 fps recordings, use Python 3 and FFmpeg.
Supply a unique cache path per video. Delete the cache before changing preprocessing.

```sh
mkdir -p target/pilot
python3 scripts/replay_baseline.py data/HE*73mFosXaaEs*.mp4 target/pilot/73mFosXaaEs.gray > target/pilot/guan.json
```

One decode samples at 6 fps, resizes full frames to 640 pixels wide and saves
48×12 grayscale signatures of the default announcement area. The script compares
every third or second signature for 2 or 3 fps. It flags mean absolute pixel
changes of at least 60, adds 500 ms on each side and merges overlapping windows.
The JSON includes candidate intervals for review. These experimental offsets
assume constant frame rate. Use the verifier manifest for actual seek times.

| Pilot recording | Duration | 2 fps windows | 3 fps windows |
| --- | ---: | ---: | ---: |
| Guan Yu (73mFosXaaEs) | 44:21 | 142 | 146 |
| Achilles (7EHjlZLXDbo) | 36:25 | 116 | 128 |

At 60, both rates missed the reviewed First Blood and skipped the ordinary
combat window. At 30, both overlapped First Blood but generated 490 and 519
windows respectively on Guan Yu alone. Keep collecting cue labels before
training or choosing a rate. These two recordings and one reviewed positive
are insufficient to estimate recall.
