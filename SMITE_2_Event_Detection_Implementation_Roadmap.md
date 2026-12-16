# SMITE 2 event detection implementation roadmap

**Date** December 14, 2026  
**Status** Proposed implementation plan  
**Scope** CPU-only, post-match detection from first-person Conquest recordings

Build the imported-VOD workflow first. A Clojure client samples a recording with FFmpeg, runs a small local model to find likely event cues, and uploads a bounded set of candidate windows to your API. The API calls a multimodal verifier and returns structured decisions. The client turns those decisions into a seekable timeline using timestamps from the recording.

This roadmap extends the existing SMITE 2 technical design with a concrete detection and deployment path. It assumes no official game API, no CUDA or discrete GPU requirement, no OpenRouter key on players’ computers, and a target of **10,000 analyzed matches per year, averaging 30 minutes, for under $100/year in hosting and model spend**. It interprets five free analyses per day as five distinct matches per signed-in account. Proposed thresholds and throughput targets below need validation.

## Pipeline and first release

```mermaid
flowchart TD
    A["Local VOD"] --> B["FFmpeg samples timestamped frames"]
    B --> C["CPU classifier scores visible event cues"]
    C --> D["Client groups frames into candidate windows"]
    D --> E["Hosted API verifies selected windows"]
    E --> F["Client writes and displays the timeline"]
```

Support local-player death and visible player eliminations first. Add tower destruction, phoenix destruction, and individually named neutral objectives after collecting enough confirmed examples of each. A death and its corresponding kill share one elimination record when the evidence links them. First Blood is a property of that record. Store the securing team, lane, or player names only when visible evidence supports them.

The first release imports existing recordings and seeks to detected events. Defer automatic recording until the analysis works on unseen VODs. Keep manual bookmarks available whenever hosted analysis is unavailable or incomplete.

## Milestones

| Phase | Deliverable | Exit condition |
|---|---|---|
| 0. Observe and label | A small, reviewed VOD corpus with candidate cues and timestamps | Each first-release class has clear positive examples, look-alikes, and measured cue durations |
| 1. Prove verification | Clojure CLI that turns manually selected windows into an event file | A hosted verifier returns valid, useful verdicts on labeled positives and negatives |
| 2. Prove CPU gating | FFmpeg sampler, local baselines, and MobileNetV3-Small exported to ONNX | Measured candidate recall, CPU processing time, and calls per match on unseen VODs |
| 3. Add public API | Authenticated gateway, quota enforcement, and resumable requests | Two clients can analyze independently, duplicate requests do not double-charge quota, and provider spend is capped |
| 4. Ship a closed beta | CPU-only desktop package and local review timeline | Beta users can import, analyze, review, and recover from quota or connectivity failures |
| 5. Expand coverage | More layouts and event classes, then automatic recording | Each expansion passes the same accuracy, performance, and cost checks |

## Phase 0. Build the benchmark before training

1. Start with **10–20 first-person Conquest VODs** as a feasibility sample. Include varied HUD positions and scales, resolutions, compression levels, and several players where possible. Record patch, layout or preset, video resolution, and any visibility gaps. The initial sample will be thin for rare objectives, so collect targeted clips before setting a release target for those classes.
2. For each observed event, record its type, earliest visible evidence, last visible evidence, VOD timestamp or interval, and any clearly supported attributes. Mark ambiguous or occluded intervals separately. Use the First Blood screenshot from our discussion as an initial verifier fixture. A separate normal-combat fixture should yield no event.
3. Split whole matches into training, validation, and test sets before extracting frames. When possible, hold out at least one player or layout in the test set. Tag the split in the manifest and keep near-duplicate frames from the same event together.
4. Plan two kinds of training labels. A frame label answers whether a target cue is **visible**. A timeline annotation says when the **event occurred or first became observable**. A lingering banner can be a positive frame with no new timeline event.
5. Include normal combat, scoreboard and shop overlays, spectator transitions, respawn screens, towers being attacked, and neutral objectives under attack. Include multiple animation phases of genuine cues and cases where two announcements arrive close together.

## Phase 1. Validate the hosted verifier from Clojure

Use **Clojure CLI, http-kit, and data.json**. Keep FFmpeg as a subprocess. Save raw provider responses and decision fixtures locally so verifier parsing and timeline rules can be exercised repeatedly without another model call. Build an `analyze-window` command first, followed by an `analyze-vod` command.

- Start with **GLM 5.3 Flash through OpenRouter** for ordered screenshots or short visual clips. Ask for a JSON Schema with a verdict of `confirmed`, `rejected`, or `uncertain`, an event type when supported, and an evidence frame ID. Allow a list of events when the window shows more than one. Require schema support when routing and validate the returned values in Clojure. Reject unknown frame IDs and preserve missing attributes as unknown. [OpenRouter model page](https://openrouter.ai/z-ai/glm-5.3-flash)
- Test a single frame against three to five timestamped frames on the same labeled windows. Test DeepSeek V4.1 Flash 1214 or Qwen3.7 Flash on the same examples only if the first verifier struggles or the comparison could change the rollout. For objectives and structures that remain ambiguous, test Qwen3.8 Omni Flash or Gemini 3.1 Flash-Lite with short game-audio clips. Use audio only where it improves confirmed results. [OpenRouter model catalog](https://openrouter.ai/models)
- Keep the candidate generator’s confidence outside the verifier prompt. Provide the candidate label only if it helps define what the verifier should check. Keep a small set of counterexamples to test confirmation bias.
- Write a local EDN result first. Include `recording-id`, `event-type`, `video-time-ms`, `evidence-frame-id`, optional attributes, and provenance such as detector version and verifier ID. The source video timestamp controls seeking. Treat visible match-clock time as optional metadata.

**Exit check:** The prototype writes a correct event for the First Blood fixture and rejects ordinary gameplay. It handles an uncertain verdict, a repeated banner, and two distinct eliminations in close succession. Record actual tokens and cost during this phase.

## Phase 2. Build the CPU-only yes/no gate

### Sampling and grouping

- Run the detector after capture. Decode sequentially and sample **2–3 frames per second** initially, then compare the sampling interval with the shortest dependable cues from Phase 0. Preserve source presentation timestamps in the frame manifest. Choose Clojure interop and FFmpeg plumbing that preserves those timestamps on variable-frame-rate VODs. [FFmpeg filter documentation](https://ffmpeg.org/ffmpeg-filters.html)
- Use full-frame inputs to handle custom HUD placement. Compare resize settings with aspect ratio preserved and identical preprocessing in training and inference. Earlier discussion proposed **640 and 960 pixels wide** as full-frame starting trials. Measure ONNX inference at the actual tensor sizes, since extra detail increases CPU cost and is lost if a later preprocessing step downsizes everything again.
- Convert frame scores to windows. Open a window at a threshold crossing, retain a short lead-in and follow-up, and coalesce repeated positives. An obvious cue change can open a new candidate while the score stays high. Avoid a blanket cooldown that would suppress back-to-back kills. Record the number of candidates discarded at each stage.

### Labels and training

1. Build a cheap baseline for comparison, such as frame change in the default announcement area. Keep it as a benchmark when evaluating a model for custom HUD positions.
2. Use an OpenRouter decision model, such as **Liquid d1.2**, as a provisional labeler. Ask whether an elimination, structure destruction, or completed neutral objective cue is visible. Save probabilities, model and prompt version, source frame ID, and review status. Group near-identical frames before paying to label them. [Liquid d1.2 on OpenRouter](https://openrouter.ai/liquid/d1.2)
3. Manually review a few hundred pilot examples, including low-confidence cases and samples of confident positives and negatives. Check labels at the input resolution the student actually sees. Keep uncertain examples out of the initial training loss until reviewed. Hand-label held-out matches independently of the teacher.
4. Fine-tune **MobileNetV3-Small** for `event_cue` / `no_event_cue`. Train offline in Python and export a versioned ONNX artifact with its preprocessing settings. In Clojure, confirm the exported model reproduces representative Python scores, reuse one inference session per analysis worker, and benchmark the CPU execution path on Windows x64 and your Linux development machine. Test INT8 only if the baseline misses the CPU target, then recheck event recall. [TorchVision MobileNetV3](https://pytorch.org/blog/torchvision-mobilenet-v3-implementation/) · [ONNX Runtime Java](https://onnxruntime.ai/docs/get-started/with-java.html)
5. If small or relocated cues account for most remaining misses, compare a higher-resolution classifier pass with a small **object detector** trained on bounding boxes around banners, feed entries, and recap panels. An object detector can also supply the crops for upload. Begin box labeling after confirming that location or size is the failure mode.

### Measure before choosing thresholds

| Metric | Proposed starting criterion |
|---|---|
| Candidate recall | At least 90% of observable, hand-labeled events reach verification on held-out matches. Report per class and layout alongside sample counts. |
| Timeline precision | At least 90% of accepted events match a reference event by class and time. Start with a ±3-second matching tolerance and report timestamp errors separately. |
| Timeline recall | Report separately from candidate recall, including losses from verifier rejection, quota caps, and deduplication. |
| Calls and cost | Record candidate windows, hosted calls, tokens, and spend per match. Start with three hosted verifications per match as a cost scenario and check whether that volume preserves useful recall. |
| CPU performance | Trial target of five minutes or less for a 30-minute VOD on an agreed minimum-spec PC, including decode and inference. At 3 fps, five minutes allows about 56 ms of average total elapsed time per sampled frame. |
| Coverage | Report unobservable events and unsupported layouts separately. Measure short-cue misses and track the results by HUD scale and video quality. |

Use one-to-one matching between predictions and reference events, so duplicate predictions hurt precision. Tune the candidate threshold on the validation set. Compare recall at the same verifier call volume before choosing a model or input resolution. Re-run the held-out test after selecting the configuration.

## Phase 3. Put OpenRouter behind your API

Start with a **Cloudflare Worker and D1** as the proposed low-cost deployment. The Worker handles auth, quotas, small upload requests, and provider calls. FFmpeg, model inference, and full recordings stay on player PCs. If you prefer Clojure on both ends, benchmark an inexpensive JVM deployment against the total annual budget before committing. [Workers limits](https://developers.cloudflare.com/workers/platform/limits/) · [D1 pricing](https://developers.cloudflare.com/d1/platform/pricing/)

| Operation | Responsibility |
|---|---|
| `POST /analyses` | Authenticate the account and atomically reserve one daily slot for a new analysis ID. Accept a client-generated idempotency key so a retry reuses the reservation. |
| `POST /analyses/{id}/candidates` | Check ownership and limits, accept small batches of timestamped images, and verify only the server-approved workload. Deduplicate by candidate ID within the analysis. |
| `GET /analyses/{id}` | Return job status and completed results so the client can resume after interruption. |

- Enforce **five distinct hosted match analyses per account per UTC day** server-side. Treat UTC as a proposed default. Cap request bytes, image count, candidate count, per-match provider calls, and concurrency separately. A client-supplied score is a hint. The server chooses models, prompt versions, and limits.
- Keep the OpenRouter key in server secrets. Apply a dedicated provider credit limit and a global budget in addition to account quotas. Reserve provider work atomically before starting it, persist completed results, and retry only transient failures with bounded backoff. If an upstream result is uncertain after a timeout, avoid blindly starting the same paid call again. Expose quota, budget, and temporary failures distinctly so the client knows whether to retry. [Cloudflare Worker secrets](https://developers.cloudflare.com/workers/configuration/secrets/) · [OpenRouter key limits](https://openrouter.ai/docs/api/api-reference/api-keys/create-keys)
- Upload the smallest evidence that works. Start with stills and return results without storing uploaded image bytes beyond processing. Disclose that hosted verification sends evidence to a provider. Keep audio opt-in and local by default. Store only the job, quota, result and cost metadata the gateway needs.
- Keep the public inference path simple. **The local ONNX model handles the first decision, and the hosted verifier handles selected candidates.** Use hosted Liquid d1.2 for training labels or as a temporary prototype path. Add a hosted intermediate decision only if a measured experiment shows fewer billed verifier calls or better routing.

### Cost model

The budget is **1¢ per match** at 10,000 matches per year. At the GLM 5.3 Flash listing checked for this plan, a call with 2,000 input and 150 billed output tokens costs about **$0.000083**. At three calls per match that is **about $2.50/year in verifier tokens** with a local first pass. At 30 calls per match it is **about $25/year** under those same token assumptions. These examples exclude teacher-labeling runs, other models, retries, hosting, and credit purchase fees. Use measured per-request costs before opening the beta. A five-per-account daily allowance still needs a global limit because it does not cap total adoption. [GLM 5.3 Flash pricing](https://openrouter.ai/z-ai/glm-5.3-flash)

## Phase 4. Ship and operate the beta

- Package the Windows x64 client first as a proposed launch target. Provide FFmpeg and the CPU inference runtime through the installer or document the installation dependency. Confirm operation on a machine without CUDA and keep the Linux CLI usable for development.
- Show analysis progress, the consumed daily allowance, and any partial results. Keep VOD playback and manual bookmarks available when the analyzer is offline, over quota, or unable to verify a candidate.
- Persist per-match progress and results locally. Start with EDN for the CLI and move to SQLite with `next.jdbc` when the review interface needs indexed queries, resumable jobs, or user corrections. Preserve a distinction between original model results and user edits.
- Test network loss after admission, duplicate submissions, quota exhaustion, invalid responses, two events in quick succession, custom HUD layouts, and client restart mid-match analysis. Compare a local VOD’s expected seek position with the delivered timeline.
- Instrument processing time, candidate counts, verification acceptance rate, cost, and failure categories. Use a small opt-in labeled set to monitor recall across game patches. Version the ONNX artifact, prompt, verifier, and schema. Keep the previous working version available for rollback.

## Phase 5. Expand after the beta

Prioritize coverage gaps that beta users encounter most. Reuse the existing event record and proof-of-observability checks for new objectives, match start and end, and optional announcer support. Add opt-in automatic recording via an existing recorder integration after CPU analysis has proven reliable. Schedule processing after play so analysis and recording can be measured separately. Keep future official telemetry, map recaps, and item review behind the same event interface.

## First development increment

1. Pick one VOD with a clear First Blood and one ordinary-combat segment. Extract three to five numbered frames around each moment and keep their exact recording offsets.
2. Implement the `analyze-window` Clojure command and store both responses as fixtures. It should emit one elimination with `first-blood? true` for the positive window and zero events for ordinary combat.
3. Run a small replay benchmark on three VODs. Compare full-frame sampling at 2 and 3 fps, review detection misses, and estimate candidate volume. Use those results to decide when to move from the labeling pilot to MobileNet training.
