# FamilyTube backend

The Python standard-library HTTP server streams the local family library, caches its catalog, and stores per-device watch history in SQLite. See [deployment instructions](DEPLOYMENT.md) for the Debian Docker installation.

## Docker Compose

The repository-root [compose.yaml](../compose.yaml) builds this backend with FFmpeg and starts MeTube and Samba alongside it. Docker Engine with the Compose plugin, or Docker Desktop with Linux containers, must be installed. Run commands from the repository root. For an existing installation, retain `.env` and skip the initial copy step; add the new Samba password setting before updating:

```bash
cp .env.example .env
# Edit .env: choose the shared media path and set FAMILYTUBE_SAMBA_PASSWORD.
mkdir -p backend/media
# Only for a NEW empty Linux folder, using the default MeTube UID/GID:
sudo chown 10001:10001 backend/media
docker compose config --quiet
docker compose up -d --build
docker compose ps
curl --fail http://127.0.0.1:8000/api/health
curl --fail http://127.0.0.1:8000/api/thumbnails
```

PowerShell uses `Copy-Item .env.example .env`, `New-Item -ItemType Directory -Force backend/media`, and `curl.exe`; omit Linux ownership commands. Set absolute Windows media paths with forward slashes, for example `FAMILYTUBE_MEDIA_DIR=E:/family-videos`; Docker Desktop must have access to that drive. `.env` is ignored by Git. Environment variables in your shell override values from `.env`.

| Setting | Default | Purpose |
| --- | --- | --- |
| `FAMILYTUBE_MEDIA_DIR` | `./backend/media` | Shared host folder: backend `/media` and Samba `/shares/media` read-only, MeTube `/downloads` writable; a missing folder fails startup |
| `FAMILYTUBE_BIND_IP` | `0.0.0.0` | Host interface for all published ports; use the server's LAN IP to restrict them, or `127.0.0.1` for local testing |
| `FAMILYTUBE_PORT` | `8000` | Host port; container port remains 8000 |
| `FAMILYTUBE_DATA_VOLUME` | `familytube_backend-data` | Persistent volume for SQLite history/settings/catalog and generated thumbnails; keep the existing name when upgrading |
| `FAMILYTUBE_METUBE_PORT` | `8081` | MeTube web interface host port |
| `FAMILYTUBE_MEDIA_UID/GID` | `10001` / `10001` | MeTube writer identity on Linux; UID is also used for the Samba reader |
| `FAMILYTUBE_MEDIA_WATCH_SECONDS` | `5` | Polling interval for automatic change discovery, independent of saved periodic scanning; `0` disables watching |
| `FAMILYTUBE_SAMBA_PASSWORD` | Required | Password for the `familytube` SMB account; no guest access |
| `FAMILYTUBE_METUBE_IMAGE` | `ghcr.io/alexta69/metube:latest` | Optional image tag/digest override |
| `FAMILYTUBE_SAMBA_IMAGE` | `ghcr.io/servercontainers/samba:smbd-only-latest` | Optional image tag/digest override |

The existing Dockerfile runs as UID/GID `10001:10001`. Host media must be readable and directories traversable by that user. Data volume ownership is initialized by the image. The API health check reports server/catalog availability; inspect `/api/thumbnails` separately for artwork failures. The service restarts after crashes/host reboot unless explicitly stopped, logs rotate at 10 MB with three files, and Compose sends SIGINT with 15 seconds for normal shutdown. The [Compose specification](https://docs.docker.com/reference/compose-file/) describes the configuration format.

Useful commands:

```bash
docker compose logs -f --tail=100 backend
docker compose restart backend
# After source changes, rebuild and recreate the service, retaining its data:
docker compose up -d --build
# Stop containers and remove the project's network, retaining the data volume:
docker compose down
```

Keep the data volume when updating or stopping; `docker compose down -v` deletes history, settings and generated images. [Back up SQLite](DEPLOYMENT.md#database-backup) before a production update. The `.dockerignore` allowlist excludes media, databases, Android build output, environment files and signing material from the image context. Local `catalog.json` changes are included on the next image rebuild; supplied `.info.json` metadata and artwork stay beside videos.

To discover new files or retry missing artwork immediately:

```bash
curl --fail -X POST http://127.0.0.1:8000/api/scan -H 'X-Device-ID: parent-admin-123' -H 'Content-Type: application/json' -d '{}'
curl --fail -X POST http://127.0.0.1:8000/api/thumbnails -H 'X-Device-ID: parent-admin-123' -H 'Content-Type: application/json' -d '{}'
```

Use `curl.exe` in PowerShell and adjust the port if configured. A successful scan already triggers the thumbnail worker; the second command retries the currently cached library independently. The ID supplies the existing mutation header and is not backend authentication. Clients connect to `http://<server-LAN-IP>:<port>` and refresh the library to receive generated thumbnail URLs. See [client production builds](../client/docs/PRODUCTION_BUILD.md) to package phone and TV APKs.

Verified on 2026-10-03: Compose configuration and image build passed. An isolated local project on port 18080 reached healthy status using read-only fixture media and a fresh test data volume. It generated and served two JPEGs, recorded watch progress, and retained the database/history/artwork across restart without regenerating cached images. UID 10001 and graceful SIGINT shutdown were verified; fixture containers/network/data volume were removed. The home deployment was unchanged.

## Shorts-only folders

A video under any folder named `shorts`, or starting with `shorts-`, `shorts_` or `shorts ` (case-insensitive, at any depth, e.g. `shorts-disney/` or `Kids/shorts_clips/`), gets `"shortsOnly": true` in `/api/videos`; all other videos get `false`. `Shortstop/` does not match. The Android apps show these videos only in Shorts: never in Home, Library, search, categories, Continue watching, related lists or automatic next video. In Shorts they play unzoomed from 0:00, at any length. The field is additive: older apps ignore it and treat the videos as ordinary. Recommendations still rank them, so they take their place in the Shorts feed order.

## MeTube downloads and automatic discovery

Open `http://<server-LAN-IP>:8081` and paste a video or playlist link. [MeTube's configuration reference](https://github.com/alexta69/metube#configuration) describes the upstream directory, identity and yt-dlp settings used here. Downloads, including audio-only files, go into the same host folder configured by `FAMILYTUBE_MEDIA_DIR`. Select MP4 output for videos; FamilyTube indexes `.mp4`, `.m4v`, `.mov` and `.webm`, not audio-only files or other containers. Merged downloads default to MP4. `YTDL_OPTIONS` adds `format_sort: ["res:720", "vcodec:h264", "acodec:aac"]`: MeTube's default MP4 choice then prefers H.264 up to 720p with AAC, which phone and TV chips decode in hardware and which keeps files light, instead of AV1 (often 4K). It only reorders MeTube's own format choice; MeTube's per-download codec option still works. Older AV1 downloads are handled by the converter below.

Files include the source video ID in their name to distinguish videos with the same title. Playlists/channels get subfolders. `.info.json` sidecars supply original titles, descriptions and durations; supplied thumbnails take priority over generated images. Existing IDs and `catalog.json` overrides remain unchanged. The configured names reduce collisions but do not migrate older manually named downloads.

MeTube uses `.metube-tmp/` for in-progress downloads and postprocessing, on the same filesystem as final output so completed files can be renamed into place. `.metube/` stores the persistent queue/history. Both directories are pruned from startup, scheduled and manual discovery, and hidden from Samba. Keep them when restarting/updating. MeTube starts directly as the configured UID/GID, including creation of these directories, and does not change host-folder ownership (`CHOWN_DIRS=false`); on Linux, match its identity to a writer with existing access. Its `022` umask makes new files readable by the backend's UID 10001.

Compose enables a background watcher with a five-second interval. It compares paths, sizes and nanosecond modification/change times for supported videos, metadata, supplied images and catalog overrides. Two matching observations after a change request a scan, normally within 5–10 seconds; successful scans also request missing-thumbnail work. A change during another scan queues a follow-up. Added, removed and replaced files and sidecar updates therefore reach the cached API automatically. Clients still need a catalog refresh; no push notification or APK change is added.

The watcher leaves the persisted periodic schedule intact and still works when that schedule is off. `FAMILYTUBE_MEDIA_WATCH_SECONDS=0` disables it; local runs opt in with `--media-watch-seconds 5`. Inaccessible folders retain the previous catalog and log a retry. Polling reads file metadata, not video bytes; NAS cost for large libraries still needs measurement. For manual transfers, stage under `.metube-tmp/` and rename finished files into the library: a file-size pause is not proof that a direct copy has finished.

Downloads require internet; serving the saved library and Samba access work entirely on the home network. MeTube has no login configured here, so publish its web port only on the trusted LAN. To update the external images, run `docker compose pull metube samba` before `docker compose up -d --build`; image overrides in `.env` can pin tested digests.

## Media converter (H.264, max 720p)

`backend/media_converter.py` runs as the always-on `converter` Compose service; it starts with `docker compose up -d`. It keeps looking for videos to convert, new downloads included, and replaces library videos that are not H.264, such as AV1, VP9 and HEVC, or that use 10-bit or other unusual pixel formats, with H.264 8-bit: shorter side at most 720 pixels (never upscaled), CRF 23, preset `medium`, MP4 index at the start, and a keyframe exactly at 0:10, where Shorts start. AAC, Opus and MP3 audio is copied; other audio becomes AAC 128 kb/s. This replaces originals in place, by the owner's decision of 2026-11-29. Only `.mp4`, `.m4v` and `.mov` are handled, because same-name replacement keeps catalog IDs, watch history and added dates; `.webm` files are left as they are.

Safety: one file at a time, lowest CPU priority (`nice 19`, Compose `cpus` limit, x264 threads). Files changed in the last 10 minutes are skipped. A file is converted only if the disk has 1.5× its size plus 2 GB free. The new copy is written to `.familytube-convert/` on the same filesystem and must pass these checks before an atomic `os.replace`: H.264, `yuv420p`, short side ≤ 720, same audio presence, duration within 1 s or 0.5%, and its last seconds decodable. The original's permissions and timestamps are kept. The replacement is abandoned if the original changed meanwhile. Results are remembered in `.familytube-convert/state.json`: checked files are not probed again, and failed or unreadable files are not retried, until their size or times change. The backend scanner ignores that folder. The queue is shortest first, so Shorts benefit soonest, and the library is rescanned before each file: a download that arrives during a long backlog joins the queue in duration order rather than waiting for the backlog to finish. When nothing is waiting, the service checks again every 5 minutes. A file deferred for lack of disk space is retried on the next check; a failed file is not retried until it changes.

Measured (2026-11-29, on an i5-14600K limited to 4 CPUs, not the server): a real 144 s AV1 1080p download went from 32.8 MB to 48.7 MB of H.264 720p (1.48×) in 43 s (3.3× realtime). 60 s samples of 1080p AV1 came out 1.3–1.5× larger; a 4K AV1 sample came out 0.31× its size. A Ryzen 5 3400G will be slower; each converted file logs its actual speed.

```bash
# Preview: lists files, reasons, hours and current size; changes nothing.
docker compose run --rm converter python -u backend/media_converter.py --media /media --dry-run
# Runs with the stack (docker compose up -d) and keeps running; follow it with:
docker compose logs -f converter
# Pause at any time (an interrupted file is discarded and its original kept), then resume:
docker compose stop converter
docker compose start converter
```

Options: `--crf`, `--preset`, `--max-short-side`, `--threads`, `--settle-minutes` (default 10), `--interval-minutes` (default 5), `--reserve-mb`, `--keyframe-at`, `--once`. `FAMILYTUBE_CONVERTER_CPUS` and `FAMILYTUBE_CONVERTER_THREADS` set the Compose limits (default 4 each). The service runs as `FAMILYTUBE_MEDIA_UID:GID`, MeTube's owner, so it can replace files; the API server keeps its read-only mount. A client already streaming a file at the moment it is replaced can fail on its next seek or reconnect; Retry plays the new file.

## Samba media share

Set `FAMILYTUBE_SAMBA_PASSWORD` in the ignored `.env` before starting Compose; the configuration rejects a missing/empty password. Use a private password, single-quoted in `.env` if it contains `$` or `#`. Do not commit `.env` or post rendered Compose configuration containing the password.

From another Windows PC, enter `\\<server-LAN-IP>\media` in File Explorer and sign in as `familytube`. On macOS use **Connect to Server** with `smb://<server-LAN-IP>/media`. Linux can use a file manager or `smbclient //<server-LAN-IP>/media -U familytube` (prompts for the password). The authenticated share lists and reads the media; both Samba configuration and its Docker mount are read-only. It cannot upload/delete/rename library files. [The Samba image reference](https://github.com/ServerContainers/samba#environment-variables-and-defaults) documents account and share settings.

Direct connection uses TCP 445; network discovery/NetBIOS services are disabled. Allow that port from the home LAN and keep it available on the server. If the host already runs Samba or Windows file sharing on 445, use that existing server to expose the same directory, or run this stack on the Linux home server; Windows Explorer does not support an arbitrary alternate SMB port. Docker Desktop filesystem behavior may differ from Linux, so verify read access on the actual server. All published ports honor `FAMILYTUBE_BIND_IP`.

## Run locally

From the repository root, with Python 3.13 and FFmpeg installed:

```powershell
python backend/server.py --media "E:/family-videos" --db backend/data/familytube.sqlite3
```

Use your actual library path. Normal operation needs no internet. FFmpeg is used only for background thumbnail extraction, never by catalog, artwork, or Play request handlers. Its [command documentation](https://ffmpeg.org/ffmpeg.html) describes the input seek and single-frame options used by the worker.

## Missing-thumbnail worker

The server starts one thumbnail worker automatically. Every successful startup, scheduled, or manual library scan requests a pass over the cached library. Repeated requests coalesce; a single FFmpeg process runs at a time, with one decoder/encoder/filter thread and a 60-second timeout per extraction attempt. Browsing and byte-range streaming remain available while it runs. CPU and disk contention on the actual NAS still need measurement.

Existing matching `.webp`, `.jpg`, `.jpeg`, and `.png` sidecars take priority and are never overwritten. Missing artwork gets a 640x360 JPEG with aspect-preserving scaling and black padding. The worker extracts at one second and falls back to the first frame for clips too short to provide that frame. Each completed JPEG is checked, atomically renamed, and published into the cached catalog/SQLite immediately. Clients see it on their next catalog refresh; no APK rebuild or API migration is required. Missing/failed artwork keeps the current client placeholder.

Generated images live in `thumbnails/` beside the watch database: `/data/thumbnails` in Docker. The video library remains read-only. `--thumbnail-dir` overrides this location; `--ffmpeg` accepts an executable path; `--no-thumbnail-worker` disables generation while retaining supplied and previously generated artwork. When choosing a custom output path, keep it writable and outside the original video folders.

Cache names hash the generator version, resolved library root, relative video path, file size, modification time, and change time. Changed inputs therefore use different artwork URLs; same-stem videos and different folders have separate cache files. The worker discards output if the source changes during extraction. This is a filesystem-stat identity, not a hash of all video bytes. Old generated versions are retained; automatic garbage collection is outside this increment. The existing root-video ID behavior is unchanged: root files sharing a stem need distinct IDs in `catalog.json`.

An unsupported/corrupt video, unwritable output folder, timeout, or missing FFmpeg appears in worker status. Individual video failures do not prevent other videos from being processed. A missing executable stops that pass. Failed items retry on the next successful scan or manual worker request, without a continuous retry loop. With scan interval zero, startup/manual scans still trigger generation, but periodic retries are disabled. Shutdown kills an active decoder and removes its temporary output; process-crash leftovers named `.thumbnail-*` are never served.

| Route | Behavior |
| --- | --- |
| `GET /api/thumbnails` | Worker enabled/running/requested state, current video, process-lifetime generated/failed counts, latest error and last completed pass time (epoch milliseconds) |
| `POST /api/thumbnails` with `{}` | Return 202 and request a pass over the cached catalog; use a library scan first for newly added videos. Return 503 if disabled. |
| `GET` / `HEAD /generated-thumbnails/{hash}.jpg?v=...` | Serve finished generated artwork with the existing image-cache policy |
| `GET` / `HEAD /thumbnails/{path}?v=...` | Existing supplied-artwork route, unchanged |

## Recommendations

`GET /api/recommendations` (requires `X-Device-ID`) ranks the whole library for that device and stores the ranking as a snapshot for one day. Each request without `session` starts a new snapshot with a new random seed, so a new request reshuffles. Later pages pass the returned `sessionId` and `nextOffset`.

| Query | Behavior |
| --- | --- |
| `limit`, `offset`, `session`, `exclude` | Full video items, 20 per page by default, at most 50 |
| `ids=1` | Compact items (`id`, `recommendationScore`) only. Default and maximum `limit` 5000, so one request normally returns the whole ranking (about 50 KB for 1,000 videos, versus about 2.3 MB of full items) |

The score adds most-watched (25), recent views (20, 7-day decay), random per video (25) and per folder (25, both per snapshot), discovery (10, unwatched first) and recently added (5 on the day added, 14-day decay). The per-folder term matters because every large folder has a video near the top of the per-video random range; without it, any steady bonus would decide the first picks every time. It is reduced for a video watched in the last two hours, and divided down for each earlier pick from the same folder, so no single folder, including a newly added one, fills the top. Servers before `ids=1` reject the larger limit with 400; the Android client then reads 50-item pages.

POST uses the same valid `X-Device-ID` requirement as existing mutations; this is not authentication. No internal artwork paths/flags are added to public catalog entries; only the existing `thumbnailUrl` becomes populated.

## Verification

The MeTube/Samba increment was verified on 2026-10-03. Windows ran 46 tests (45 passed, one optional FFmpeg test skipped); all 46 passed with FFmpeg in the production Linux image as UID 10001. Compose configuration, default shared `backend/media` paths, missing-password rejection, image build, CLI help and `git diff --check` passed. No database/API migration or client rebuild is required; retain the existing `.env` media path and data volume when updating, adding the private SMB password and writer identity.

An isolated Compose project (`familytube-metube-samba-fixture`) used localhost ports 18080/18081/14445, a new fixture database volume, ignored test media and a synthetic private HTTP source. A real MeTube download was catalogued automatically in 5.9 seconds with periodic scanning off; metadata, exact original bytes, generated/served thumbnail and HTTP 206 passed. Authenticated SMB listing/read passed with matching bytes; private folders were hidden and writes, guest access and wrong passwords were rejected. All three services became healthy and restart retained video, watch progress, scan settings and MeTube state. The downloader runs directly as UID/GID 10001 so its state/temp folders are writable without changing library ownership. Fixture containers/network/database volume were removed. Harnesses `check_download.py` and `check_share.py`, the override and media remain in ignored `client/build/metube-samba-check/`; these are local evidence, not tracked deployment files. Public-site downloads, the actual home-server/PC LAN connection and NAS performance remain unverified.

Verified external image digests (optional pins through the image overrides):

- MeTube: `ghcr.io/alexta69/metube@sha256:8e2fe9beeefc55a02f6e1d04cad0fc3c22e8f067d309188f016551dc99ec27b3`
- Samba: `ghcr.io/servercontainers/samba@sha256:31b90ea7fe3258d30fccd971c85743b92694605f4b43dc8a4df23a202fced06a`

The Linux regression command for this increment was:

```powershell
docker run --rm --network none --mount 'type=bind,source=E:/project/youtubelocal/backend,target=/tests/backend,readonly' --workdir /tests --env FAMILYTUBE_TEST_FFMPEG=ffmpeg --entrypoint python familytube-backend:latest -m unittest discover -s backend -p 'test_*.py'
```

Use this checkout's absolute backend path in the bind source. The locally built image supplies FFmpeg; tests create temporary fixtures and never modify the mounted library or databases.

From the repository root:

```powershell
python -m unittest discover -s backend -p "test_*.py"
# Also enable synthetic MP4/MOV/WebM decoding and JPEG validation:
$env:FAMILYTUBE_TEST_FFMPEG = 'C:/tools/ffmpeg/bin/ffmpeg.exe'
python -m unittest discover -s backend -p "test_*.py"
```

Use an existing FFmpeg executable for the second command. Without that variable, the real decoding test is explicitly skipped. All tests use temporary video/database/artwork fixtures and preserve the family library. Tests cover supplied-artwork preservation, restart reuse, replacement/version changes, filename collisions, short clips, failures/retry, partial-output cleanup, overlapping scans/requests, decoder timeout/shutdown, HTTP status/artwork/HEAD, path confinement and streaming while extraction is blocked.

Verified on 2026-10-02: all **38 tests passed** on Windows (Python 3.13.15, locally staged FFmpeg 7.1) and in the production Linux Docker image (UID 10001, FFmpeg 5.1.9). The image was built with an isolated context containing the Dockerfile and required `backend/` source files under ignored `client/build/thumbnail-docker/`:

```powershell
docker build -f client/build/thumbnail-docker/Dockerfile -t familytube-thumbnail-check client/build/thumbnail-docker
docker run --rm --network none --mount 'type=bind,source=E:/project/youtubelocal/backend,target=/tests/backend,readonly' --workdir /tests --env FAMILYTUBE_TEST_FFMPEG=ffmpeg --entrypoint python familytube-thumbnail-check -m unittest discover -s backend -p 'test_*.py'
```

The absolute mount source is specific to this checkout. A separate local production-image startup check passed with two original H.264 fixture copies mounted read-only, scan interval zero and default writable `/data/thumbnails`. It verified 640x360 dimensions, generated catalog URLs, GET/HEAD, 64-byte HTTP 206 requests, manual retry without regeneration, original-file SHA-256 preservation and graceful shutdown. Python compilation, CLI help and `git diff --check` also passed. The home server has not been updated; full-library decoding and NAS resource contention remain pending.
