# FamilyTube execution plan

Status: S0/S1 scaffolded; S2 playback checked on phone and Google TV emulators; S3, S4 and S5 implemented and verified for the current emulator scope. Next-video controls and five-second automatic advance are implemented and emulator-verified. Physical-device/media checks are deferred at the user's request.

This plan implements [the architecture](ARCHITECTURE.md). Repository-wide [agent instructions](../AGENTS.md) define how to execute and report the work.

## Scope and execution order

First release: native Kotlin phone and TV apps, home-server streaming, familiar YouTube-style browsing/player controls, cached catalog, resume, recommendations, five-second automatic next-video playback, and parent settings. There is no in-app mini-player. Leaving watch saves progress and stops playback.

The 2026-10-02 Next-video request brings the shared advance policy and phone/TV controls forward as a bounded increment after S4/S5. It does not depend on S6 caching. Autoplay is enabled by this request; its future PIN-gated preference remains S7 work.

Phone Shorts was brought forward at the owner's request (2026-11-29); TV Shorts remains later. Offline downloads, shared profiles, PiP, and other optional features remain separate follow-up work.

Stages are delivery checkpoints, not automatic requests for approval. When implementation is authorized, continue through the requested scope and maintain this tracker. The estimates should be set after the toolchain and actual test devices are known; stage completion is based on evidence, not elapsed time.

```mermaid
flowchart LR
    S0[0: Readiness] --> S1[1: Kotlin foundation]
    S1 --> S2[2: Playback proof]
    S2 --> S3[3: Catalog and progress]
    S3 --> S4[4: Phone experience]
    S3 --> S5[5: TV experience]
    S4 --> S6[6: Playback performance]
    S5 --> S6
    S6 --> S7[7: Family controls and recovery]
    S7 --> S8[8: Release validation]
    S8 --> S9[9: Shorts]
```

Phone and TV UI stages can be developed independently after shared contracts stabilize. This dependency diagram does not require multiple agents. Family-control and recovery work may start earlier where it does not depend on unfinished playback changes.

## Stage tracker

MeTube and Samba increment (2026-10-03): **Complete** for local implementation and verification. Shared configurable media storage defaults to `backend/media`; actual MeTube downloading, automatic catalog/thumbnails, authenticated read-only SMB access and restart persistence passed using isolated fixtures. Saved scan settings and existing data are preserved. Home-server deployment and actual NAS/LAN access remain pending; Android stages are unchanged.

Compose and production-build documentation increment (2026-10-03): **Complete** for the requested configuration and instructions. Local Compose startup/restart and release build/lint/alignment checks passed. Production signing, device release acceptance and home-server deployment remain pending operator actions; S6-S8 implementation is unchanged.

Backend thumbnail increment (2026-10-02): **Complete** for the authorized local implementation and verification scope. Automatic background generation fills missing artwork, preserving supplied sidecars and the read-only media mount. Windows and Linux/Docker checks passed with isolated fixtures; home-server deployment and NAS contention/full-library checks remain pending. This independent backend scope does not start S6 or change Android behavior.

Use `Not started`, `In progress`, `Verification pending`, `Blocked`, `Complete`, or `Deferred`. Record the exact missing prerequisite for a blocked stage. Do not mark a stage complete when its hardware checks remain pending.

| Stage | Deliverable | Dependencies | Status |
| --- | --- | --- | --- |
| S0 | Environment, device matrix, API/media audit | None | Verification pending |
| S1 | Buildable phone and TV Kotlin shells | S0 toolchain decisions | Verification pending |
| S2 | Working playback on both devices | S1 | Verification pending |
| S3 | Cached catalog and durable progress | S2 shared playback contract | Complete |
| S4 | Complete phone viewing experience | S3 | Complete |
| S5 | Complete TV viewing experience | S3 | Verification pending |
| S6 | Version-safe caching, preloading, performance | S4, S5 | In progress: Shorts in-memory preloading only |
| S7 | Parent settings and failure recovery | S6 integration | Not started |
| S8 | Verified phone/TV release artifacts | S0-S7 exit criteria | Not started |
| S9 | Shorts experience | S8 and later-phase scope; phone part brought forward by request | In progress: phone implemented, TV not started |

## S0 - Establish readiness

**Work**

- Inspect current source, repository instructions, and existing backend tests. Preserve unrelated changes.
- Check Java, Android SDK, build tooling, ADB, Python, and available media inspection tools. Record versions and missing setup; do not assume the SDK is installed.
- Record the real phone and TV model, Android version, memory/storage constraints, and installation/ADB access when available. Keep unknown values explicit.
- Confirm proposed minSdk 26 against the devices and select compatible stable Kotlin, AGP, Gradle, Compose, and Media3 versions using official documentation.
- Inspect representative MP4 and WebM codec/size/duration data. Decide which files need compatible playback copies; preserve originals.
- Inspect API responses and run existing backend tests. Use a temporary local server for integration fixtures; treat the deployment address as a hint until verified.

**Deliverables:** `docs/IMPLEMENTATION_NOTES.md` containing the toolchain, device matrix, API observations, media compatibility findings, and remaining prerequisites.

**Exit checks:** a reproducible build setup is identified; API expectations are recorded; media preparation requirements are known. Missing device access remains visible and does not prevent independent scaffolding work.

## S1 - Scaffold the Kotlin project

**Work**

- Create `app-mobile`, `app-tv`, `core:model`, `core:data`, `core:playback`, and `core:designsystem` under `client/`.
- Add the Gradle wrapper, Kotlin build scripts, version catalog, dependency injection, and package/application IDs.
- Add separate launchers, a TV banner, TV touchscreen declarations, and dark FamilyTube themes. Keep mobile and TV Material themes separate.
- Add a minimal server-address setup screen with persisted preferences and connectivity feedback. Configure LAN HTTP access and relevant target-SDK permissions deliberately.
- Add build-output/SDK/signing exclusions and document real build commands in `README.md`.

**Deliverables:** buildable phone and TV debug APKs with an initial screen and editable server configuration.

**Exit checks:** both apps assemble and lint; each launches on an available compatible target. Document device verification still pending separately from compilation success.

## S2 - Prove playback end to end

**Work**

- Load the existing video catalog through typed DTOs and show a minimal selectable list in both apps.
- Implement one playback coordinator per app session, MediaSession, video surface, play/pause, seek, duration, and first-frame observation.
- Prove lifecycle behavior: rotation/fullscreen keeps playback; leaving watch stops it; backgrounding pauses it; process recreation waits for explicit play.
- Guard rapid selection changes so stale work cannot take over the player.
- Generate compatible playback copies where required using a documented preparation command/tool, publishing only completed output and preserving originals.
- Start collecting selection-to-first-frame measurements before adding preloading.

**Deliverables:** browse -> play -> seek -> stop on phone and TV, plus media preparation instructions.

**Exit checks:** representative videos play and seek on physical phone and TV; range requests work; repeated switching does not produce overlapping audio or leaked players. If hardware is unavailable, mark device verification pending and keep the limitation in subsequent stage reports.

## S3 - Build shared catalog and progress storage

**Work**

- Add Room catalog, progress, and watch-event outbox tables; keep preferences in DataStore.
- Render local catalog state immediately and refresh it in the background. Implement local title search and category filtering.
- Generate the installation ID and integrate history/recommendations with `X-Device-ID`.
- Save progress every five seconds and on playback transitions; convert API seconds/client milliseconds explicitly.
- Persist session IDs and monotonically increasing sequences. Coalesce unsent snapshots and sync using foreground work plus WorkManager retry.
- Define server/library identity behavior and isolate data when changing libraries. Keep recommendations usable through a cached local fallback.

**Deliverables:** shared repositories/ViewModels and resumable playback without a network-dependent watch path.

**Exit checks:** cached home renders with the server offline; progress survives process death within the documented five-second window; retries do not double-count viewing; title/category search works locally; changing libraries does not mix progress. Add focused tests for conversions, sequencing, and reconciliation.

## S4 - Complete the phone experience

**Work**

- Build the app bar, category chips, thumbnail cards, Home/Library navigation, search, and continue-watching rows.
- Build watch with inline video, title, related videos, landscape fullscreen, and custom controls.
- Add double-tap seek, scrub-and-release, controls timeout, accessible labels, and correctly sized touch targets.
- Keep player/surface ownership stable through rotation and fullscreen changes.
- Returning to browsing restores scroll and saves/stops playback. Do not add a mini-player or Shorts tab.

**Deliverables:** complete phone viewing flow with screenshots or recordings from available targets.

**Exit checks:** browse -> play -> seek -> fullscreen -> inline -> Back -> resume works; fullscreen does not restart video; Back to browsing leaves no playing audio; loading/error/empty states have stable layouts. Record visual review evidence and any remaining physical-device checks.

## S5 - Complete the TV experience

**Work**

- Build left navigation, category rows, focus states, local search, and continue watching with TV Material components.
- Build fullscreen playback overlays, focusable controls, timeline seek preview/confirmation, related videos, and media-key support.
- Define deterministic D-pad movement and Back behavior. Restore the selected card and row scroll after playback.
- Keep text readable at viewing distance and reserve layout space for focused-card scaling.

**Deliverables:** complete TV flow operable entirely with a remote.

**Exit checks:** every visible action is reachable without touch; focus never becomes trapped or invisible; Back hides overlays before leaving watch; return restores focus; dedicated media keys work; related rows do not steal focus. Verify on a real TV/TV device.

## S6 - Add caching and tune performance

**Work**

- Add an additive backend content-version contract before persistent media reuse. Prefer a stable server identity; document fallback compatibility for older servers.
- Verify that changed media bytes change the version and old cached data cannot be used for new content.
- Add the shared media cache and configurable disk quota; keep initialization off the UI thread and tolerate cache failures.
- Add one bounded preload candidate, settled-focus/scroll debounce, shared player/preloader configuration, and playback-first resource priority.
- Optimize image sizing, stable list keys, and progress recomposition using measured bottlenecks.
- Add `benchmark/`, release-like measurement builds, first-frame metrics, and Baseline Profiles for both apps. Document actual commands and targets.

**Deliverables:** reproducible performance report in `docs/PERFORMANCE.md`, benchmark artifacts, and cache/preload behavior tests.

**Exit checks:** validate the architecture's targets on both reference devices: p95 feedback <=100 ms; warm preloaded first frame <=300 ms; cold uncached first frame <=1 second; cached-home cold launch <=1.5 seconds; under 1% janky frames on defined browsing journeys; no rebuffering in a stable-network 20-minute run. Use at least 30 repetitions for startup scenarios and separate cache conditions. Document failures and tune before claiming completion; any revised target must have an explicit rationale in the architecture and report.

## S7 - Finish parent controls and recovery

**Work**

- Complete PIN-gated settings for server address, autoplay (enabled by the 2026-10-02 request), cache quota, and existing scan controls. Retain the implemented five-second countdown and cancellation policy.
- Define local PIN setup, retry throttling, and parent recovery without claiming server-side authentication.
- Handle permission denial, Wi-Fi without internet, server downtime, removed/replaced media, unsupported codecs, missing artwork, and disk pressure.
- Use capped retries; preserve progress and present actionable retry/settings states.
- Confirm initial-release boundaries: no mini-player, downloads, shared profiles, or PiP. Phone Shorts is in scope by the owner's 2026-11-29 request; TV Shorts is not.

**Deliverables:** finished family settings and a failure/recovery checklist with results.

**Exit checks:** child-facing settings cannot accidentally change parent options; disabling autoplay prevents automatic advance and enabling it preserves the five-second countdown; recovery scenarios preserve progress; unavailable media does not cause infinite retries; phone and TV continue to browse their cached library without internet.

## S8 - Validate and package the first release

**Work**

- Run relevant unit, lint, backend integration, and UI/device suites; document actual commands and results.
- Complete the physical phone/TV acceptance matrix, including simultaneous streaming, app upgrades, database migration where applicable, lifecycle changes, and repeated navigation.
- Re-run affected performance journeys after the final functional changes; do not assume earlier numbers still apply.
- Produce phone and TV release artifacts. Use configured signing material if available; otherwise report signing as pending and identify debug artifacts accurately.
- Document installation, server setup, troubleshooting, upgrade/rollback behavior, APK locations, version identifiers, and checksums. Keep secrets out of tracked files.
- Update README and this tracker to describe implemented behavior, not planned features.

**Deliverables:** verified phone/TV release APKs and `docs/RELEASE_CHECKLIST.md` with evidence and installation notes.

**Exit checks:** all first-release exit criteria pass, artifacts are identifiable and installable, and the family can connect to the server and complete the main viewing journey on both devices. Pending hardware checks or signing are reported as incomplete work. Publishing or changing the live server is a separate action unless already authorized.

## S9 - Add Shorts in a later phase

**Phone decisions (2026-11-29, owner request):** Shorts holds library videos under five minutes, by catalog duration, falling back to a saved duration when the catalog has none. It is a Shorts tab between Home and Library. Vertical swipes change the video; tap pauses or resumes; each short starts at 0:10 and loops from there; Back or another tab saves and stops; video is drawn at 120% zoom. Behavior details: [architecture](ARCHITECTURE.md), item 5 of the delivery sequence. In-memory preloading of neighbouring shorts was added on 2026-11-29. Still open: TV interaction, disk caching (S6), parent controls or restrictions, and Shorts performance evidence on the family phone.

**Work, when this phase is requested**

- Define what small videos means for this library: duration, aspect ratio, and/or file size. Set limits from the actual content and devices rather than guessing now.
- Add an explicit catalog marker or classification rule and a dedicated Shorts entry point. Preserve ordinary-video browsing.
- Design vertical swipe navigation for phone and an explicit D-pad/OK/Back interaction for TV, with one active video at a time.
- Reuse the coordinator, cache, history, and bounded preloading; cancel preparation promptly when selection changes.
- Specify replay, autoplay/advance, progress, and parent-control behavior before implementation.

**Deliverables:** Shorts catalog integration and phone/TV viewing experiences.

**Exit checks:** quick navigation has no overlapping audio, unbounded preload growth, or stale selection takeover; only parent-supplied library content appears; Back saves/stops as specified; first-release regular-video journeys still pass. Add Shorts-specific device performance evidence.

## Progress record

### 2026-11-29 - Shorts-only videos start at 0:00; TV keyboard fix

- **Shorts start:** `shortsStartAt(video)` in `core:data` returns 0 for Shorts-only folder videos and keeps the 0:10 rule for other library shorts. The player and the preloader both use it, so preloaded sources still match. Unit test added; `:core:data:testDebugUnitTest` 13 passed.
- **TV bug (to-do item):** On the server and search screens, the text fields used `onPreInterceptKeyBeforeSoftKeyboard`, which runs before the on-screen keyboard. D-pad Down meant for the keyboard therefore hid it and moved focus out of the field. Reproduced on `FamilyTube_TV_API36` with Gboard and real D-pad events: keyboard shown, one Down, keyboard hidden and focus on "Save and connect". Fix: the handlers now use only `onPreviewKeyEvent`, which runs after the keyboard, so the remote leaves the field only for keys the keyboard does not use. The server field's keyboard done action moves to "Save and connect", and search's Search action moves to the results; the server field also carries a `KeyboardType.Uri` hint, which Gboard on TV ignores. After the fix, two Downs moved the keyboard selection from `q` to Shift with the keyboard still open; Back closed it; Down then focused "Save and connect". Search kept its keyboard through Down and Up.
- **Checks/results:** Phone and TV lint have no errors. TV emulator 8/8, including the new `serverAddressLeavesForSaveByKeyboardDoneOrRemoteDownButNotBeforeTheKeyboard`; phone emulator 12/12; fixture on port 8766. Emulator evidence only, not checked on a physical TV.

### 2026-11-29 - Shorts-only folders

- **Changed (owner request):** Backend `list_videos` adds `shortsOnly` when any folder in the path is `shorts` or starts with `shorts-`, `shorts_` or `shorts ` (case-insensitive). The API change is additive. Client: `Video`/`VideoDto`/`VideoEntity.shortsOnly`; Room version 2 with `MIGRATION_1_2` (`ALTER TABLE videos ADD COLUMN shortsOnly INTEGER NOT NULL DEFAULT 0`) and exported `2.json`, added as androidTest assets. `browsable()` removes Shorts-only videos from Library, Home, search, categories and Continue watching. `CatalogState.rankedVideos` keeps them for Shorts, where `shortsFeed` includes them at any length. `CatalogRepository.related` excludes them from related lists and autoplay. `shortsZoom` is 1.0 for them. The Shorts device test now waits for the ranking and uses `rankedVideos`, the app's own feed source.
- **Checks/results:** Backend 58 tests OK (2 real-ffmpeg tests skipped on Windows), including the folder rule at any depth with `Shortstop` excluded. `:core:data:testDebugUnitTest` 12 passed: the feed includes Shorts-only videos at any length, browsing excludes them, and older JSON defaults to false. Phone and TV lint have no errors. Phone emulator: `:core:data:connectedDebugAndroidTest` 6/6, including migrating a real v1 file built from `1.json` and related lists excluding Shorts-only videos; phone suite 12/12. TV emulator 7/7 after an in-place upgrade. In-place upgrade of the phone emulator's real v1 database (home-server library): user_version 1 → 2, 983 videos and 33 progress rows kept, no crash, ranking refreshed. Manual fixture on port 8767 with `shorts-demo/Disney Vertical Short.mp4` (720×1280): Home and Library showed 8 of 9 videos, chips were only All/Songs/Stories, and searching "Disney" gave "No matching videos". Shorts showed the clip at 1080×1920 on a 1080 px-wide page, unzoomed. The emulator's server address was restored to the home server.
- **Notes/next:** Shorts-only videos with a known duration over 20 s still start at 0:10 like other Shorts. The home server needs the backend redeployed to send the flag.

### 2026-11-29 - Converter always on, with a rescanning queue

- **Changed (owner request):** The `converter` service no longer needs a Compose profile; it starts with `docker compose up -d`. `run_pass` rescans the library before each file, picks the shortest waiting video, and records failures so it moves on. Files deferred for lack of disk space are retried on the next check rather than looped on. The idle check interval is 5 min, down from 30; files still settle for 10 min.
- **Checks/results:** Backend suite in the built image with real ffmpeg: 57 tests, OK, none skipped (new queue test: a download arriving mid-backlog is converted next by duration, and a deferred file is not looped on). Host: 57 OK (2 real-ffmpeg tests skipped). Compose services without a profile: backend, converter, metube. A continuously running converter container on a temporary folder, idle, picked up an AV1 1080p file renamed in from `.metube-tmp` as MeTube does, converted it to H.264 1280×720, logged the empty queue and kept waiting; `docker stop` exited with code 0. The temporary folder and test image were removed.
- **Not done:** Not deployed. The next `docker compose up -d --build` on the home server starts converting immediately; run the dry run or a backup first if wanted.

### 2026-11-29 - H.264 downloads and in-place AV1 conversion (backend media preparation)

- **Decisions (owner):** H.264 with shorter side ≤ 720 for converted files and new downloads; replace originals in place. This deviates from "preserve originals" and is recorded in `AGENTS.md`. Server CPU: Ryzen 5 3400G (4C/8T).
- **Library facts (read-only):** 957 videos, 67.8 GB, 102 h, median 1.24 Mbps; Shorts-length 629 files, 20.1 GB. A random sample of 40: 27 AV1 and 13 H.264; 21 at 1080p, 6 at 720p, 9 at 360p and 4 at 2160p; audio 31 Opus and 9 AAC. Encode trial on 60 s samples (this PC): H.264 720p CRF 23 = 1.26–1.54× the AV1 size (0.31× from 4K); H.264 1080p 2.2–2.7×; HEVC 1080p CRF 26 1.14–1.39× at about 3× slower encoding.
- **Changed areas:** `docker-compose.yml` MeTube `format_sort` `res:720, vcodec:h264, acodec:aac`. yt-dlp 2026.11.23 dry run on a public test video: MeTube's default selector picked AV1 2160p before and H.264 with AAC after. New `backend/media_converter.py` and opt-in `converter` service (profile `convert`, media UID/GID, read-write media, `cpus` 4). Scanner ignores `.familytube-convert`; Dockerfile copies the module; `.env.example` documents the limits.
- **Checks/results:** Backend suite in the built image (Debian ffmpeg 5.1.9 with libdav1d, libaom, x264 and libopus) with `FAMILYTUBE_TEST_FFMPEG=ffmpeg`: 56 tests, OK, none skipped. 9 converter tests: decisions; verification; command; settled, shortest-first candidates with remembered results; changed-original guard; read-only dry run; and an end-to-end conversion of generated AV1 files (1080p → 1280×720, portrait without audio, H.264 kept byte-identical, corrupt file untouched, second pass converts 0). Host suite 56 OK (2 real-ffmpeg tests skipped). Compose config validates with and without the profile. Real sample (one 144 s AV1 1080p library video copied to a temporary folder): dry run listed it; conversion with 4 CPUs produced H.264 1280×720 `yuv420p` with Opus copied and duration 144.14 s, 32.8 → 48.7 MB in 43 s (3.3× realtime), with a keyframe at exactly 10.000 s; a second pass converted 0. Keyframes every 2 s were tried and rejected: 53.1 MB, +9%. Temporary copies were deleted.
- **Not done:** Nothing was deployed or converted on the home server. Next for the owner: rebuild/redeploy, run the dry run, back up if wanted, then start the converter. Actual 3400G speed and the total converted size will be visible in the converter log.

### 2026-11-29 - Shorts preloading (S6 started, Shorts only)

- **Changed areas:** `PlaybackCoordinator` builds `DefaultPreloadManager` and ExoPlayer from one `DefaultPreloadManager.Builder`; media IDs are stable (`libraryId/videoId`) with the clip start in the item. `FeedPreloadPolicy` registers indices −1..+3 around the current short: +1, +2 and −1 load 3 s from the clip start, +3 is prepared only. Applied once the current selection is playing. The source in use is never removed. Preloads are released before the player on background or release, and cleared when Shorts closes. `PlaybackState.preloaded` and `preloadedMediaIds` expose what happened; `first_frame_ms` logs include `preloaded=`. `PhoneShorts` sends the feed after each settled page. No disk cache, so no stale-content risk; the content-version contract is still required for one.
- **Checks/results:** `:core:playback:testDebugUnitTest` 7 passed (new `FeedPreloadPolicyTest`); `:core:data:testDebugUnitTest` 10 passed; phone and TV lint have no errors. Phone emulator: 12/12 phone instrumentation. The Shorts journey now waits for the next short's preload, asserts the swipe used it in both directions, and checks loop and Back as before. `:core:playback:connectedDebugAndroidTest` 1/1 (media-ID assertion updated). TV emulator 7/7. Fixture on port 8766.
- **Measurements (emulator, `first_frame_ms`):** fixture clip (H.264 320×180, local server): not preloaded 1,014 ms; preloaded swipe 219 ms and swipe back 198 ms. Home-server Shorts (real library): first short 2,377 ms not preloaded; preloaded swipes 604, 415, 3,075, 1,587, 1,144 and 1,600 ms. Those videos are AV1 1920×1080 decoded in software (`c2.android.av1`). Starting at 0:10 also needs decoding from the preceding keyframe.
- **Device finding:** The family phone (Redmi 15, SoC `SM6225`) lists hardware decoders for H.264 and HEVC only (`c2.qti.avc/hevc`); AV1 is software-only there too. MeTube's `YTDL_OPTIONS` sets no codec preference, so yt-dlp picks AV1 when YouTube offers it.
- **Limits/next:** Phone first-frame times not measured (the phone still has the earlier debug build, which needs a one-time uninstall). For instant Shorts and normal playback on the family phone, prefer H.264 downloads (for example a yt-dlp `format_sort` such as `["res:1080", "vcodec:h264"]` in MeTube) and re-download or transcode existing AV1 files. This is a media-preparation change on the home server, not made here. Remaining S6 work: disk cache with content versions, watch/TV preloading, and benchmarks.

### 2026-11-29 - Fresh emulator install on the redeployed backend; new uploads no longer always lead

- **Install:** The owner asked for a fresh install, so `org.familytube.mobile` was uninstalled from `FamilyTube_Phone_API37` and the current debug build (documented debug key) installed and connected to the home server. The emulator had been up 4 h 24 min and showed a repeated "Process system isn't responding" dialog with black screenshots; it was rebooted, and the install was kept.
- **Redeployed backend (compact ranking):** Three Home refreshes each stored a new 957-video ranking 1.4–1.6 s after the tap, down from 12.1 s with 50-item pages. Consecutive rankings had different top videos. The top 20 spanned 12 folders, at most 2 each.
- **Found:** On a device without history, the two newest folders still took #1 and #2 in 200 of 200 simulated rankings of the real catalog, even with the boost at 3. Every large folder has a video near the 25-point random maximum, so any steady bonus decides the first picks.
- **Changed:** Backend score adds `folderRandom` (25, one draw per folder per snapshot); `recentlyAdded` 8 → 5. On the real catalog (fresh device, 200 rankings) the 9-day-old folders now lead 30% of the time and hold both top spots 8%; 11 of 12 folders led at least once. A new backend test (six equal folders, one new) gives the new folder 17 of 60 leads and fails under the previous scoring (60 of 60). Backend suite 47 tests OK (1 skipped).
- **Next:** Redeploy the backend again for this scoring change. No client change was needed.

### 2026-11-29 - Refresh reshuffles quickly; related videos per video

- **Problems (owner report):** "More from your library" showed the same few videos for every video. Related was the global top 5, and autoplay took its first item, so it could bounce between two videos. Refresh did re-rank, but it took 12.1 s on the home server (20 full 50-item pages, about 0.6 s each; the catalog itself 0.08 s). Home was anchored to the item on screen, so the new order was easy to miss.
- **Changed areas:** Backend: `GET /api/recommendations?ids=1` returns IDs and scores only, `limit` up to 5000. Existing parameters, limits and responses are unchanged. Client: compact ranking request with a fallback to 50-item pages on HTTP 400; ranking refresh logged (`FamilyTubeCatalog`); `CatalogState.rankingVersion`, with phone Home scrolling to the top once per new ranking (not on rotation); `relatedVideos` (folder playlist order alternating with the Home feed after the current position, recently watched last, 10 items), used by phone and TV through `CatalogRepository.related`.
- **Checks/results:** Backend suite 47 tests OK (1 skipped), with compact-mode and limit cases added. `:core:data:testDebugUnitTest` 10 passed (new related case). Phone and TV lint have no errors. Phone emulator: 12/12 phone instrumentation and `:core:data:connectedDebugAndroidTest` 4/4, including the offline related test. TV emulator: 7/7. Fixture on port 8766 with the updated backend; compact response verified (26 items, `id`/`recommendationScore` only).
- **Device evidence (phone emulator on the home server, old backend):** Refresh replaced the stored top 6 completely; new ranking stored 12.1 s after the tap through the fallback path. Two different videos showed different related lists, each led by the next video of its own folder.
- **Limits/next:** The one-request refresh and the +8 recency weight need the backend redeployed on the home server (not done here); refresh time after that is not yet measured. The phone's debug install still needs the one-time reinstall.

### 2026-11-29 - Home follows recommendations; new uploads are a small boost

- **Problem (owner report):** Phone Home showed only one folder. The client listed Home newest first (`addedAtEpochMs DESC`) and used the server ranking only for related/next videos, fetching only its first 20 items. On the owner's library, all of the top 20 newest came from ChuChuTV Bangla Rhymes, added about 9 days earlier. The backend's own ranking for a new device already spread its top 20 across many folders.
- **Changed areas:** Backend `recentlyAdded` weight 20 → 8, with the same 14-day decay; API unchanged. In a simulation on the owner's catalog with two folders (26% of videos) uploaded today, their top-20 share went from 6/20 to 4/20 (the share with no recency signal); top-50 is 11.9/50 vs 9.9/50 with none. Client: `collectRanking` pages the whole snapshot (one session, bounded); `refreshRecommendations` replaces ranks in one transaction; catalog refresh keeps ranks; `homeOrder` (rank, then folder-alternating unranked); `CatalogState.homeVideos`/`rankedVideos`; phone Home, TV Home rows and Shorts use them; Library unchanged; re-ranking throttled to start, manual refresh, or 30 minutes.
- **Checks/results:** Backend `python -m unittest discover -s backend -p "test_*.py"`: 47 tests, OK (1 skipped). The new recency test fails at the old weight (boost 19.7; 4 new videos in a top 10) and passes at 8. `:core:data:testDebugUnitTest` 9 passed (Home order, paging/session/bound). Phone and TV lint have no errors. Phone emulator (API 37): 12/12 phone instrumentation, `:core:data:connectedDebugAndroidTest` 4/4. TV emulator (`FamilyTube_TV_API36`): 7/7 TV instrumentation. Fixture on port 8766 with the updated backend.
- **Device evidence:** The owner had pointed the phone emulator at the home server. After install, the app's database held ranks for all 957 videos (the full paged snapshot). Home's top 20 spanned 12 folders, at most 2 each, where newest first gave 20 from one folder. The screenshot shows ChuChuTV, Bengali Kids Cartoon, then another folder at the top.
- **Limits/next:** The home server still runs the old backend scoring (weight 20) until the owner redeploys it (`docker compose build --pull`, `docker compose up -d`, per `backend/DEPLOYMENT.md`); not deployed here. Related and next videos still use the global ranking, not one specific to the current video. The phone's debug install still needs the one-time reinstall noted below.

### 2026-11-29 - Shorts start at 0:10; emulator verification

- **Changed areas:** `SHORTS_START_MS`/`shortsStartMs` in `core:model` (10 s, or 0 when the duration is unknown or 20 s or less). `PlaybackCoordinator.play(video, loop, startAtMs)` sets a per-selection `ClippingConfiguration` start, so the loop restarts at 0:10. Position, duration, seek and persisted progress add the clip start back, keeping whole-file time. Shorts uses it; ordinary watch passes 0 and is unchanged.
- **Checks/results:** `:core:data:testDebugUnitTest` 7 passed. On `FamilyTube_Phone_API37` (API 37), with the fixture on port 8766 (`--short-sample`, 26 items), the phone instrumentation passed 12 of 12, including the Shorts journey (starts at 10–14 s, swipe up and down on one player, tap pause/resume, loop wraps back to 10–14 s, Back stops) and the tab-order/Back test. The fixture recorded both clips at about 10 s of 150.016 s. `:core:playback:connectedDebugAndroidTest` passed. A manual screenshot shows the 16:9 clip at 1080×729 px on a 1080 px-wide screen (120% of fit) and the progress bar starting near 0:10. Back left the media session at `NONE`. The emulator's server address was restored to `http://10.0.2.2:8765`. Logs: `build/emu-shorts.log`, `build/emu-phone-shorts-suite.log`.
- **Signing note:** Earlier builds this session ran without `ANDROID_USER_HOME`, so Gradle created and used `C:\Users\Munna-Saudico\.android\debug.keystore`. The phone's current debug install (13:54) carries that key. Rebuilt with `ANDROID_USER_HOME=E:\android-user`, the documented debug key, which the emulator install uses. Updating the phone from the normal setup therefore needs a one-time uninstall of the debug app.
- **Limits/next:** Emulator evidence only for this increment; the owner's manual phone check is pending. No Shorts preloading, TV Shorts or performance evidence.

### 2026-11-29 - Phone Shorts (S9 phone part, by owner request)

- **Changed areas:** `core:model` `isShortVideo`/`SHORT_VIDEO_LIMIT_MS` shared by the restart rule and the feed; `core:data` `shortsFeed`; `PlaybackCoordinator.play(video, loop)` sets per-selection `REPEAT_MODE_ONE`, kept across background release and resume. Phone: `PhoneShorts.kt` (vertical pager, settled page plays, posters on adjacent pages, tap pause/resume, 120% zoom on a TextureView frame, feed anchored by video ID); Shorts tab between Home and Library; Back or another tab saves and stops; the screen stays awake while a short plays. The fixture's `--short-sample` adds two short clips with their MP4-header duration. No backend or API change; TV is unchanged.
- **Checks/results:** `:core:data:testDebugUnitTest` 6 passed (new feed case: catalog duration first, saved-duration fallback, 5:00 excluded, NaN excluded); `:core:playback:testDebugUnitTest` passed; phone/TV debug and phone test APKs assembled; `:app-mobile:lintDebug` 0 errors. The real catalog on the owner's server had durations for 953 of 957 videos, 629 under five minutes (read-only `GET /api/videos`).
- **Device:** Debug build installed in place on the Redmi 15 (13:54) for the owner's manual check against the home server. The new instrumentation (`PhoneExperienceTest#shortsTabSitsBetweenHomeAndLibraryAndBackReturnsHome`, `PhonePlaybackTest#shortsSwipeChangesVideoWithOnePlayerLoopsAndLeavingStops`) compiles but has not run on any device.
- **Limits/next:** Owner's manual result pending. Run the phone suite with the screen kept unlocked, preferably on an emulator too. No Shorts preloading (each swipe prepares on settle, S6), no TV Shorts, no Shorts parent controls, no performance evidence.

### 2026-11-29 - Short videos always start from the beginning

- **Changed areas:** Shared `resumePositionMs` in `core:model` returns 0 when the known saved duration is under five minutes (`SHORT_VIDEO_RESTART_MS`, since renamed `SHORT_VIDEO_LIMIT_MS` with `isShortVideo`); the existing final-10-seconds/95% rule still applies to longer videos, and an unknown duration keeps the saved position. Playback start, phone/TV resume labels and Continue watching all use this one rule, so short videos no longer show "Resume" or appear in Continue watching. Progress is still saved and synced. No backend or API change. Unit and instrumentation fixtures that used 100-second durations to represent resumable videos now use 10 minutes.
- **Checks/results:** With JBR 25 and `ANDROID_HOME=E:\androidSDK`: `:core:data:testDebugUnitTest` passed (5 tests, including a new short-video case at 100 s, 299.999 s and exactly 300 s); phone/TV debug APKs and instrumentation-test APKs assembled.
- **Device evidence (Redmi 15, HyperOS 2 / Android 15, wireless adb):** The production-signed app was uninstalled with the owner's approval, and the debug app/test APKs were installed (HyperOS requires an on-screen confirmation for each). Fixture: `tools/emulator_fixture.py --items 24 --posters --short-sample` with a 2:30 stream-copied cut of the faststart sample, output `build/device-fixture`, port 8766 through `adb reverse`. The new `PhonePlaybackTest#shortVideoStartsFromBeginningDespiteSavedProgress` passed: 0:42 was stored locally, the card showed no resume label, and reselecting started below 10 s. The fixture recorded duration 150.016 s and a final position of 0.014 s for `short`. Log: `build/device-phone-short.log`.
- **Limits/next:** Full phone suite runs on this phone did not complete. The first focused UI test waited with the launcher in front, and a later `PhonePlaybackTest` class run stalled when the phone locked (60 s screen timeout; HyperOS blocks adb input injection, so the screen cannot be woken remotely). These were stopped; no failure was observed. The other phone tests, the TV suites and the near-threshold long-video resume check on device remain to be re-run with the screen kept unlocked. The emulator fixture sample (about 9:56) remains above the threshold, so the existing long-video resume journeys are unaffected by design.

### 2026-11-26 - E-drive toolchain and emulator re-verification

- **Changed areas:** New machine toolchain on `E:` (Android Studio `E:\Android`, SDK `E:\androidSDK` with cmdline-tools, AVDs `E:\avd`, Android user home `E:\android-user`, Gradle home `E:\gradle-home`). Created `FamilyTube_Phone_API37` (`android-37.0;google_apis;x86_64`, medium_phone, 4 GiB, host GPU) and `FamilyTube_TV_API36` (`android-36;google-tv;x86_64`, tv_1080p, 4 GiB, host GPU). Fixed `PhonePlaybackTest` cleanup to skip restoring a blank prior server origin, matching `TvPlaybackTest`; on a fresh install the unconditional restore threw from `finally` and masked the test result. No app code changed.
- **Checks/results:** With JBR 25.0.4: both debug APKs and test APKs assembled; 12 shared JVM unit tests passed; `:app-mobile:lintDebug` and `:app-tv:lintDebug` passed (warnings only: target API 36, cleartext LAN config, dependency-version notices, one ModifierParameter on TV). Shared-module instrumentation passed on both emulators (`core:data` 4, `core:playback` 1 each). Phone instrumentation: first run 8/9 (the cleanup failure above); after the fix and `pm clear`, 9/9 passed. TV instrumentation: 7/7 passed with the real-player journey.
- **Fixture:** `tools/emulator_fixture.py` at port 8765, 24 items with posters, output under ignored `build/emu-fixture/`. Sample: Blender `BigBuckBunny_320x180.mp4` (now distributed as `.mp4.zip`, 64,657,027 bytes), made faststart offline by moving `moov` ahead of `mdat` and shifting 42,264 `stco` offsets; `mdat` bytes verified identical. Logs: `build/emu-phone-tests.log`, `build/emu-phone-tests-rerun.log`, `build/emu-tv-tests.log`, `build/emu-core-lint.log`.
- **Limits/next:** Emulator evidence only (TV now API 36 rather than the earlier API 34 image); no physical-device or performance claim. S6 remains the next unstarted Android stage; requested recommendation updates are next.

### 2026-10-03 - MeTube and Samba completed

- **Changed areas:** Compose MeTube/Samba services with one shared media bind, non-root downloader identity and preserved directory ownership, metadata/artwork sidecars, collision-reducing filenames, required private SMB password, read-only share and hidden downloader internals. Backend folder watcher polls every five seconds, waits for two matching observations and queues follow-up scans during ongoing work. Saved scan settings, endpoints, device IDs and watch database schema are unchanged. README, architecture, environment example and deployment instructions describe setup and compatibility.
- **Checks/results:** Windows `python -m unittest discover -s backend -p "test_*.py"`: 46 tests ran, 45 passed and the optional real-FFmpeg test skipped. All 46 passed with FFmpeg in the production Linux image as UID 10001. `docker compose config --quiet`, default shared-path assertion, required-password rejection, image build, CLI help and `git diff --check` passed. Regression coverage includes settling, folder recovery, callback retry, scan overlap, private/partial-file exclusion, metadata updates and automatic add/remove with periodic scanning off.
- **Integration evidence:** Isolated project `familytube-metube-samba-fixture`, fixture-only media/database, localhost ports 18080/18081/14445 and a private synthetic-video source. Actual MeTube download succeeded and appeared in `/api/videos` in 5.9 seconds with periodic scanning disabled. Original bytes, `.info.json`, generated/served JPEG, HTTP 206, persisted watch progress, scan-off setting and MeTube completion state passed. Backend/MeTube/Samba reached healthy status and retained state across restart. SMB authenticated listing/read matched the original bytes; private folders were hidden and writes, guest share access and wrong passwords were denied. Read-only backend/Samba mounts and writable non-root MeTube mount were inspected. Fixture containers/network/database volume were removed; local scripts/overrides/synthetic media stay under ignored `client/build/metube-samba-check/`.
- **Observed fix:** MeTube's root entrypoint created unwritable state directories when ownership changes were disabled. Compose now starts directly as the configured UID/GID, including directory creation, without changing existing library ownership.
- **Limits/next:** No home-server update, public-site download acceptance or actual-PC/NAS LAN verification is claimed. Deploy with a private Samba password and a writer identity matching the existing media folder, then check physical LAN access and refresh clients. MeTube downloads require internet; existing-library viewing does not. NAS polling/resource cost and broader codec acceptance remain pending. S6 is still the next unstarted Android stage.

### 2026-10-03 - MeTube and Samba started

- **Scope:** Compose services sharing `backend/media` by default (or the existing configured library), separate temporary download paths excluded from discovery, and a background folder watcher independent of the saved periodic scan schedule.
- **Initial evidence:** Working tree was clean; Python and Docker are available. Existing catalog scanning is scheduled every 15 minutes and already triggers missing-thumbnail generation.
- **Next action:** Implement and check automatic discovery, metadata handling, read-only authenticated SMB access, shared-path permissions and restart behavior using isolated fixtures.

### 2026-10-03 - Backend Compose and production APK guide completed

- **Documentation clarification:** Expanded the private-key step with its purpose, numbered Windows instructions, explicit PKCS12 format/certificate name, a guard for an existing keystore, hidden-password prompts, key inspection and the exact path/alias used for signing. All six PowerShell examples parse and `git diff --check` passed. This was documentation-only; no key was generated. Production signing remains the next operator action.
- **Changed areas:** Root Compose service, `.env.example`, Docker build-context allowlist and setup README; backend configuration/update/backup guidance; client production-build guide covering the Java 25 daemon, SDK, unsigned phone/TV release variants, external signing keys, signing/alignment/verification, versioning and debug-to-release installation behavior. Existing Docker data volume name is preserved. No Android or backend runtime source changed in this increment.
- **Checks/results:** `docker compose config --quiet` and `docker compose build backend` passed. An isolated Compose project on localhost port 18080 with a new fixture-only volume reached healthy state. It served two fixture videos and generated JPEGs, recorded a watch event, and preserved that history and generated artwork across restart; cache reuse generated no duplicate images. Container UID 10001 and SQLite/artwork paths were verified. Stop via SIGINT exited with code 0; the fixture-only containers/network/volume were removed. The actual home server and existing data volumes were not updated.
- **Client evidence:** Checked-in wrapper `:app-mobile:assembleRelease :app-tv:assembleRelease :app-mobile:lintRelease :app-tv:lintRelease` passed using JBR 25 and SDK 37/build tools 36. Both documented unsigned APKs exist. Lint: zero errors, 14 phone and three TV warnings. Manifest inspection confirmed package/version/SDK values and non-debuggable release output. `zipalign -P 16` and verification passed for both. An initial sandboxed Gradle invocation could not write the app directory; the approved local toolchain invocation passed. No signing secrets were requested or created.
- **Limits/next:** Operator signs with the existing/private production key, verifies/installs on the actual phone and TV, and deploys Compose when requested. Debug and production keys require an explicit installation transition with local-data consequences; the guide documents it. These packaging checks do not satisfy the pending hardware/media/performance acceptance or complete S8. S6 remains the next unstarted implementation stage. Existing unrelated source/database work was preserved.

### 2026-10-02 - Backend missing-thumbnail worker completed

- **Changed areas:** Single coalescing FFmpeg worker triggered by successful startup/manual/scheduled scans; supplied-poster preference; stat-versioned 640x360 JPEG output under the database's writable `thumbnails/` directory; atomic publication and immediate persistent catalog updates; status/manual retry API; configurable executable/output path and disable flag. Docker installs FFmpeg and includes the new module. No database-schema migration or Android code change. Worker and deployment documentation: [backend README](../backend/README.md).
- **Checks/results:** Python 3.13.15 on Windows: `python -m unittest discover -s backend -p "test_*.py"` with `FAMILYTUBE_TEST_FFMPEG` passed all **38** tests. The real test used locally staged FFmpeg 7.1 and synthetic MP4/MOV/VP9 WebM, including a 0.2-second clip. Python compilation, `python backend/server.py --help`, and `git diff --check` passed. A local Docker image built from the production Dockerfile; the same **38** tests passed as UID 10001 with Debian FFmpeg 5.1.9 and no container network. Commands are recorded in the backend README.
- **Integration evidence:** Local production-image startup with scan interval zero, two preserved H.264 fixture videos mounted read-only, writable container `/data`, and UID 10001 generated two 640x360 images. Catalog URLs, JPEG GET/HEAD, byte-range playback (206/64 bytes), manual retry/cache reuse and graceful shutdown passed; original video SHA-256 values were unchanged. Fixtures/tool downloads/test image were local only; no live server or database was changed.
- **Observed fixes:** Real decoding exposed an MJPEG color-range issue; explicitly selecting `yuvj420p` resolved it. Tests also covered source replacement mid-extraction, missing executables, invalid/partial output, timeout/shutdown process cleanup, per-video failure recovery, restart reuse and overlapping worker/scan requests.
- **Limits/next:** Deployment is pending as a separate action. Measure NAS CPU/disk contention and check the full family library after deployment; no physical-device/performance claim is made. Stat-based source identity is documented, and old generated versions are retained without automatic garbage collection. The existing unrelated backend database/client changes were preserved. S6 remains the next unstarted Android stage; S7 PIN-gated settings remain unstarted.

### 2026-10-02 - Next-video implementation and emulator checks finished

- **Changed areas:** Shared retained countdown with same-library candidate/selection guards; phone Next/countdown/Cancel; TV Next, Back cancellation and Media Next; automatic watch-route updates. Catalog refresh retains the phone's existing related candidates while loading. No backend change. README, architecture and agent requirements reflect the user's new autoplay policy.
- **Checks/results:** Both app and instrumentation APKs assembled; both lint tasks passed with zero errors (14 phone and 3 TV warnings); 12 shared JVM tests passed. Phone instrumentation passed all 9 tests, including fullscreen/countdown, cancellation, immediate/automatic advance, selection and background. TV passed all 7 tests using a prepared faststart fixture, including remote Next/Back/Media Next and real automatic advance. Commands and evidence: [Next-video verification](docs/NEXT_VIDEO_VERIFICATION.md).
- **Evidence/issues:** Existing A36 API 37 and Google TV API 34 emulators; isolated H.264/AAC fixtures only. Original EOF-index MP4 produced repeatable intermittent TV HTTP 416/source errors at initial selection/resume/advance; a logged seek exceeded file bounds. Moving the index ahead of media in a preserved-copy fixture allowed the full TV journey to pass. The exact extractor cause and full-family-media compatibility remain unresolved; do not equate prepared-fixture acceptance with universal codec/container support.
- **Status:** Requested code and emulator checks are finished. Physical-device, accessibility and broad media validation remain pending. Installations/data were retained; phone and TV fixture journeys restore prior server settings. The unrelated backend database change was preserved; fixtures were stopped.
- **Next action:** S6 version-safe caching/preloading/performance when authorized; carry the TV range/media issue into compatibility/recovery checks. Persistent PIN-gated autoplay settings remain S7 work.

### 2026-10-02 - Next button and five-second automatic advance started

- **Scope/status:** In progress. User requested Next plus automatic next-video playback five seconds after completion unless another item is selected. This overrides the earlier autoplay-off default for this increment; the future PIN-gated preference remains S7 work.
- **Changed areas planned:** Shared countdown/cancellation ownership, phone/TV Next and countdown controls, selection/lifecycle guards, and focused emulator verification. Use the first cached related item from the same family library; no backend changes.
- **Initial evidence:** Phone emulator `emulator-5554` is available. Existing backend watch database changes are unrelated and preserved. Physical-device checks remain deferred.
- **Next action:** Build both apps and verify immediate Next, end countdown, manual selection, cancellation, fullscreen retention and background/leave behavior.

### 2026-10-02 - S5 emulator acceptance finished; physical TV verification pending

- **Changed areas:** TV Material rail and category/poster rows, continue watching, local search/Clear, remote field/keyboard exits, saveable row/card focus and scroll state, fullscreen timeout/reveal controls, bounded seek preview/OK/Back, related videos, dedicated media keys and screen-awake behavior. TV uses one Coil loader with the shared HTTP client; shared playback/backend contracts were unchanged.
- **Checks:** TV app/test APKs assembled; TV lint passed with 0 errors and 3 warnings; phone APK regression build passed. All 6 TV instrumentation tests passed, including real-player seek, media keys, stop/resume, related selection and exact-card restoration. Direct ADB installation/instrumentation preserved app data. Details and actual commands: [S5 verification](docs/S5_VERIFICATION.md).
- **Emulator evidence:** Existing Google TV API 34 AVD, observed 1920x1080 output; isolated 24-item H.264/AAC fixture with synthetic posters. Native D-pad/OK/Back checks cover setup, fullscreen preview/cancel/commit, related overlay, return focus, search/no match/Clear/results, and cached browsing during HTTP 503. Media play/pause and stop work; explicit Retry recovered one observed fixture EOF/source error and native fast-forward/rewind moved 1 -> 11 -> 1 seconds.
- **Fixes:** Rounded poster shapes prevent default circular clipping; focus border/timeline styling are readable in screenshots. Sequential library/focus initialization avoids clearing attached scroll states. Explicit keyboard hiding makes field exits work with the TV IME. Tests wait for watch route registration before Back.
- **Limits:** Physical TV/OEM remote and keyboard, accessibility, full family media and release-performance checks remain deferred. One transient fixture EOF after outage was recoverable with Retry; its exact cause is not established and diagnostics are retained. Existing backend database change was preserved; emulator installation identity and original server address were retained/restored. Fixture output/APKs/screenshots remain ignored build artifacts.
- **Status/next:** S5 implementation and requested emulator scope are finished. Tracker remains Verification pending for the real-TV exit check. Next implementation stage is S6: additive content-version contract, then cache/preload/performance work when authorized.


### 2026-10-02 - S5 started

- **Scope:** TV Material browsing, remote-only navigation, fullscreen controls, seek preview/confirmation, related videos, and focus/scroll restoration. Testing remains emulator-only as requested.
- **Initial state:** Existing Google TV API 34 AVD was stopped; starting it for verification. The unrelated backend watch database change is preserved.
- **Next action:** Build the TV increment and exercise D-pad/OK/Back/media keys against an isolated fixture.


### 2026-10-02 - S4 completed for the authorized emulator scope

- **Changed areas:** Phone Home/Library, category chips/search, constrained poster loading, continue watching, inline watch/related items, landscape fullscreen, double-tap seek, release-only scrubber, three-second controls timeout, accessibility labels and touch targets, retained browsing scroll, and screen-awake behavior. Shared coordinator now prepares on Retry and seeks to the beginning on Replay. No backend API change was needed.
- **Build/check evidence:** Both debug APKs assembled and both lint tasks passed with warnings. Shared JVM suites passed 8 tests; shared playback selection/background instrumentation passed 1 test on the phone. Six phone UI tests plus the real-player Activity journey passed together as 7 tests. The journey's additional Replay assertion passed in a separate focused run. Commands, logs and details are in [S4 verification](docs/S4_VERIFICATION.md).
- **Device evidence:** A36 Android 17/API 37.2 emulator: browse -> play -> seek -> playing fullscreen -> inline -> Back -> resume passed. Direct assertions retain the same player/media ID across rotation, clear the media item on Back, and restore saved progress. ADB screenshots cover Home, inline/fullscreen, continue watching, search/no-match, cached offline catalog, failed stream and successful Retry. Back-to-browse MediaSession reports NONE with an empty queue.
- **Observed issues/resolution:** Visual review fixed watch-text contrast, timeline appearance and populated-search editing. Espresso 3.7.0 resolves test initialization on API 37. One manual input-focus ANR affected app/system UI after reinstall; emulator reboot cleared it and subsequent flows/tests passed. Its unknown root cause and diagnostic captures remain documented, not dismissed as physical-device evidence.
- **Preserved scope/limitations:** User's backend data and generated Gradle daemon file were not edited as part of S4. Fixtures and artifacts stay under ignored build output; the current phone APK is installed and the original server origin restored. No physical-device, complete family-codec, TalkBack or release-performance acceptance is claimed. Existing S0/S1/S2 hardware/media gaps remain visible. Parent PIN/autoplay settings and versioned media cache/preloading belong to later stages.
- **Next concrete action:** S5 Android TV browsing, D-pad navigation, overlay controls and focus/scroll restoration. S4 is complete for the requested emulator scope; physical phone verification remains deferred.

### 2026-10-02 - S4 started

- **Authorized scope:** Complete the phone browsing/watch experience and verify on the existing emulator. Physical hardware remains deferred.
- **Changed areas planned:** Phone Home/Library, artwork and continue watching, related videos, fullscreen gestures/controls, scroll restoration, and focused UI/lifecycle checks.
- **Initial evidence:** `emulator-5554` is available; S3 sample media is present. Existing backend watch database and generated Gradle daemon configuration changes are unrelated and will be preserved.
- **Next action:** Implement the phone UI using the retained shared coordinator, then exercise the full acceptance flow against an isolated backend fixture.

### 2026-10-01 / S1-S2 emulator checks and S3 completion

- **Status:** S3 complete for the authorized emulator scope. S0/S1/S2 retain physical/media verification gaps; physical hardware is deferred, not passed. S4/S5 remain unstarted.
- **Completed work:** Room schema v1 and library/catalog/progress/outbox entities; persisted installation IDs; typed history/watch/recommendation API; cached catalog observation, local title/category filtering, and resume labels in both apps. Playback saves every five seconds while playing and at transitions through an ordered application-owned writer. Added selection guards for asynchronous resume lookup, coalesced retry-safe watch events, timestamp reconciliation, and WorkManager recovery. Fixed phone system-bar handling, TV full-area video with overlay controls, and D-pad traversal out of text fields. Added isolated fixture/ADB helper scripts and [S3 verification](docs/S3_VERIFICATION.md).
- **Checks run:** Wrapper `:app-mobile:assembleDebug :app-tv:assembleDebug :app-mobile:lintDebug :app-tv:lintDebug :core:data:testDebugUnitTest :core:playback:testDebugUnitTest :core:data:connectedDebugAndroidTest :core:playback:connectedDebugAndroidTest` passed. 8 JVM tests and 5 instrumentation tests on each emulator passed. Backend suite passed 23 tests. No backend source changed in this increment; earlier backend edits are preserved.
- **Device/media/network evidence:** `A36` Android 17/API 37 phone and `FamilyTube_TV_API34` Android 14/API 34 Google TV AVD. Configured TV profile is 4K, with observed 1920x1080 app output. The isolated Python backend streamed an H.264 320x180/AAC MP4; byte-range response was 206 with 64 bytes. Phone rotation kept playback; TV D-pad play/seek and media Pause worked. Back stopped phone playback (`NONE`); TV Home released its MediaSession after lifecycle settlement. Both displayed cached entries during fixture HTTP 503 outage; title search worked without server access and category filtering worked. Phone force-stop/relaunch restored saved progress (4:22) and waited for selection. A second origin with overlapping video IDs had no old progress; returning restored it. Lost watch responses produced duplicate acknowledgements with each device's view count remaining one.
- **Pending limitations:** Full family-media/physical-device compatibility and release-like performance remain deferred. App screens still need S4/S5 polish, control timeout and focus/scroll restoration. Same-library address migration and media byte caching are not implemented. Emulator smoke evidence does not certify all supported devices or a universal five-second durability bound.
- **Architecture/API decisions:** Keep the existing API and per-installation `X-Device-ID`; isolate origins via persisted local UUIDs. Store and retry watch timestamps in epoch milliseconds, API playback values in seconds, client values in milliseconds. No validated-internet gate for LAN sync. Parents' live media/databases were not modified.
- **Next concrete action:** S4 phone browsing/watch UI and S5 remote/focus experience when authorized; resume deferred hardware/media checks later.

### 2026-10-01 / S3 start and emulator scope

- **Status:** In progress. User authorized emulator testing and S3 implementation; physical phone/TV checks are deferred, not passed.
- **Changed areas:** Preparing Room catalog/progress/outbox storage, local filtering, installation identity, retry-safe sync, and playback persistence through the shared model boundary.
- **Checks and targets:** Found configured `A36` phone and `FamilyTube_TV_API34` 4K Google TV/API 34 AVDs; neither was running at the initial ADB check. Starting both for verification.
- **Decisions:** Keep the existing backend API and unrelated backend edits. Isolate each server origin as a separate local library; returning to a saved origin restores that library. Address migration between origins requires a later explicit same-library flow.
- **Next action:** Verify current playback on both emulator types, implement S3, build/lint/test, and exercise offline catalog and resume/retry behavior.

Add dated entries using this structure:

```text
Date / stage:
Status:
Completed work and affected files:
Checks run and results:
Device / build / media / network evidence:
Pending verification or blocking prerequisite:
Architecture or API decisions:
Next concrete action:
```

Stage evidence belongs in the linked implementation, performance, and release documents as those files are created. Do not add empty reports that imply verification has happened.

### 2026-09-29 / S0

- **Status:** Verification pending.
- **Completed work and affected files:** Inspected repository and backend; recorded toolchain, user-provided device descriptions, API behavior, and media gaps in [implementation notes](docs/IMPLEMENTATION_NOTES.md). Selected Gradle/AGP/Kotlin/Compose/Media3 pins and min/compile/target SDK values.
- **Checks run and results:** Python 3.13.15; `python -m unittest discover -s backend -p 'test_*.py'` passed 23 tests. Initial `adb devices -l` showed no target; later, the user's `A36` virtual phone booted and appeared as `emulator-5554`. `ffprobe`/`ffmpeg` were not on PATH. No live server was contacted.
- **Device / build / media / network evidence:** User identified physical Samsung A36, Redmi 15, and a 43-inch 4K Android TV with Cortex-A55. Their OS versions, RAM/storage, and installation access remain unknown. The `A36` virtual phone runs Android 17/API 37 with 2 GiB configured RAM. No representative media exists in the workspace; test MP4 files are byte fixtures.
- **Pending verification or blocking prerequisite:** Obtain physical-device details/access and representative media to inspect codecs, profiles, dimensions, and MP4 layout. Confirm minSdk 26 against actual OS versions.
- **Architecture or API decisions:** Preserve the existing backend contract. Target SDK 36 uses `INTERNET` for LAN; target 37 permission work is deferred until that target is adopted.
- **Next concrete action:** Inspect real media and physical-device properties when available, then verify S1 on a TV target.

### 2026-09-29 / S1

- **Status:** Verification pending.
- **Completed work and affected files:** Created the Gradle wrapper, six Android modules, Hilt setup, phone/TV Compose launchers, TV banner/touchscreen declarations, dark themes, shared design colors, DataStore server-address settings, OkHttp health check, LAN HTTP configuration, Git exclusions, and README build instructions.
- **Checks run and results:** `:app-mobile:assembleDebug`, `:app-tv:assembleDebug`, `:app-mobile:lintDebug`, and `:app-tv:lintDebug` succeeded using the checked-in wrapper, including a final run after manifest cleanup. `:core:data:testDebugUnitTest` passed 2 tests. APK manifests were inspected with `aapt`; both packages target SDK 36 with minSdk 26. Lint reported no errors; target-SDK and cleartext-base warnings are intentional and documented.
- **Device / build / media / network evidence:** Debug APKs exist in each app's `build/outputs/apk/debug` directory. Both APKs installed and opened on the user's Android 17 `A36` virtual phone; the TV APK's phone-emulator smoke launch does not validate TV behavior. The mobile setup screen reached a temporary local `/api/health` fixture through `10.0.2.2`, displayed `2 videos`, showed an error after the fixture stopped, and restored the saved address after a cold relaunch. Screenshots are in ignored `client/build/`. No live home server was contacted.
- **Pending verification or blocking prerequisite:** Install and launch on a physical phone and TV; verify TV D-pad address entry and LAN connectivity on the real network.
- **Architecture or API decisions:** Setup accepts a server origin only and disables redirects; no backend changes. The editable setup shell precedes S7's parent PIN gate.
- **Next concrete action:** Complete TV and physical-device launch/connection verification. S2 playback work is outside this request.

### 2026-09-29 / S2

- **Status:** Verification pending.
- **Completed work and affected files:** Added Retrofit/Kotlin serialization catalog DTO mapping and a cancellable catalog ViewModel in `core:data`; added an Activity-retained playback ViewModel and single ExoPlayer/MediaSession coordinator in `core:playback`; added minimal selectable catalogs and watch controls to both apps. Phone watch supports play/pause, scrub-and-release, ±10-second seek, and landscape/inline switching. TV watch supports D-pad-selectable play/pause, ±10-second seek, and Back. Playback logs selected codecs and selection-to-first-frame time. The coordinator stops on leaving watch, releases on a non-configuration background stop, and requires Play to resume. Added [media preparation instructions](docs/MEDIA_PREPARATION.md). No backend or live media files were changed.
- **Checks run and results:** Checked-in Gradle wrapper `:app-mobile:assembleDebug :app-tv:assembleDebug :app-mobile:lintDebug :app-tv:lintDebug :core:data:testDebugUnitTest` passed after the Media3 opt-in fix. Catalog mapping test covers unknown duration and off-origin media rejection. Both APKs installed and opened on `emulator-5554`. A read-only request to the configured server returned HTTP 206 and `Content-Range: bytes 0-63/43562591` for a WebM. Phone +10-second seek advanced the displayed position from 0:34 to 0:45 (buffering immediately after the seek). Back returned to the catalog with MediaSession state `NONE`; Home subsequently removed the session. A rapid A -> Back -> B selection before A's first frame logged only B's first frame. No instrumentation suite has run.
- **Device / build / media / network evidence:** The configured home server returned 50 catalog entries (45 WebM, 5 MP4), all with `duration: 0` and no thumbnail URL. On the Android 17 phone emulator, the mobile app loaded all 50, rendered a selected WebM, displayed its 3:29 player duration, and continued playback through landscape rotation. The TV APK also loaded 50 and played the same item after D-pad selection on that **phone** emulator. Media3 selected AV1 1920×1080 video plus Opus audio; first-frame logs were 3274 ms in the mobile app and 3029 ms in the TV app on this emulator. Ignored screenshots are under `client/build/`.
- **Pending verification or blocking prerequisite:** Play and seek representative MP4/WebM files on the physical Samsung A36, Redmi 15, and Android TV; inspect their codecs and decoder support; check repeated rapid switching, audio/session release, background/return, TV remote controls, and range seeking. Prepare compatible copies only for files that fail a target device, using staged output and preserving originals. The S2 screens are intentionally minimal; persistent progress and cached catalog are S3.
- **Architecture or API decisions:** Kept the backend contract unchanged. Media URLs must match the configured server origin, and HTTP redirects remain disabled for API calls. Media3 determines duration where the API reports zero. Playback uses one coordinator per Activity-retained app session; selection commands are synchronous on the player thread, so older network preparation cannot issue a later `setMediaItem`.
- **Next concrete action:** Complete physical phone/TV playback and media checks, then begin S3's Room catalog and durable progress work when authorized.
