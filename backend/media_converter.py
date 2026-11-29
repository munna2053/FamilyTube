"""Replace library videos that family devices cannot decode in hardware with verified H.264 copies.

Owner decision (2026-11-29): AV1 and other non-H.264 video is converted to H.264 with the shorter side
capped at 720 pixels, and the original file is replaced in place. A file is replaced only after the new copy
is verified, under the same name, so catalog IDs, watch history and added dates are unchanged. This runs as
its own always-on service with write access to the library, one file at a time, at the lowest CPU priority:
it keeps looking for non-H.264 videos, queues them shortest first, and picks up new downloads as they settle.
"""
import argparse
import json
import logging
import os
import shutil
import signal
import subprocess
import tempfile
import threading
import time
from pathlib import Path

WORK_DIR_NAME = '.familytube-convert'
# Same-name replacement keeps the MP4 family only; other containers would change the file name and ID.
SUFFIXES = {'.mp4', '.m4v', '.mov'}
SKIP_DIRS = {'.metube', '.metube-tmp', WORK_DIR_NAME}
COPY_AUDIO = {'aac', 'opus', 'mp3'}
HARDWARE_PIXEL_FORMATS = {'yuv420p', 'yuvj420p'}
log = logging.getLogger('familytube.converter')


class ConversionError(RuntimeError):
    pass


def conversion_reason(info):
    """Why a probed file needs converting, or None to keep it as it is."""
    codec = info.get('video_codec')
    if codec is None:
        return None  # Audio-only or unreadable video streams are left alone.
    if codec != 'h264':
        return f'{codec} video'
    if info.get('pix_fmt') not in HARDWARE_PIXEL_FORMATS:
        return f"{info.get('pix_fmt')} pixel format"
    return None


def scale_filter(max_short_side):
    """Cap the shorter side, keep the aspect ratio and even dimensions, and never upscale."""
    side = f'trunc(min({max_short_side},{{d}})/2)*2'
    width = f"if(gte(iw,ih),-2,{side.format(d='iw')})"
    height = f"if(gte(iw,ih),{side.format(d='ih')},-2)"
    return f"scale=w='{width}':h='{height}'"


def encode_command(ffmpeg, source, target, info, options):
    audio = (['-c:a', 'copy'] if info['audio_codecs'] and set(info['audio_codecs']) <= COPY_AUDIO
             else ['-c:a', 'aac', '-b:a', '128k'])
    return [ffmpeg, '-hide_banner', '-nostdin', '-loglevel', 'error', '-y', '-i', str(source),
            '-map', f"0:{info['video_index']}", '-map', '0:a?', '-map_metadata', '0', '-sn', '-dn',
            '-vf', scale_filter(options.max_short_side), '-c:v', 'libx264', '-preset', options.preset,
            '-crf', str(options.crf), '-profile:v', 'high', '-pix_fmt', 'yuv420p', '-threads', str(options.threads),
            # One keyframe exactly at the Shorts start (0:10) so it shows without decoding earlier frames;
            # elsewhere x264's own spacing keeps files light (every 2 s cost about 9% more on a real sample).
            '-force_key_frames', str(options.keyframe_at),
            *audio, '-max_muxing_queue_size', '4096', '-movflags', '+faststart', '-f', 'mp4', str(target)]


def verification_problems(source_info, result_info, max_short_side):
    problems = []
    if result_info.get('video_codec') != 'h264':
        problems.append(f"video codec is {result_info.get('video_codec')}")
    if result_info.get('pix_fmt') != 'yuv420p':
        problems.append(f"pixel format is {result_info.get('pix_fmt')}")
    if min(result_info.get('width', 0), result_info.get('height', 0)) > max_short_side:
        problems.append(f"{result_info.get('width')}x{result_info.get('height')} exceeds {max_short_side}p")
    if bool(source_info['audio_codecs']) != bool(result_info['audio_codecs']):
        problems.append('audio stream count changed')
    tolerance = max(1.0, source_info['duration'] * 0.005)
    if source_info['duration'] > 0 and abs(result_info['duration'] - source_info['duration']) > tolerance:
        problems.append(f"duration {result_info['duration']:.2f}s differs from {source_info['duration']:.2f}s")
    return problems


def identity(stat):
    return [stat.st_size, stat.st_mtime_ns, stat.st_ctime_ns]


def _lower_priority():
    try:
        os.nice(19)
    except (AttributeError, OSError):
        pass


class MediaConverter:
    def __init__(self, media_dir, options, ffmpeg='ffmpeg', ffprobe='ffprobe', clock=time.time):
        self.media_dir = Path(media_dir).resolve()
        self.options = options
        self.ffmpeg = str(ffmpeg)
        self.ffprobe = str(ffprobe)
        self.clock = clock
        self.work_dir = self.media_dir / WORK_DIR_NAME
        self.state_path = self.work_dir / 'state.json'
        self.stop_event = threading.Event()
        self.process = None
        self.state = {'ok': {}, 'failed': {}}

    # State: files already checked or failed are skipped until their size, mtime or ctime changes.
    def load_state(self):
        try:
            loaded = json.loads(self.state_path.read_text(encoding='utf-8'))
            self.state = {'ok': dict(loaded.get('ok', {})), 'failed': dict(loaded.get('failed', {}))}
        except (OSError, ValueError):
            self.state = {'ok': {}, 'failed': {}}

    def save_state(self):
        self.work_dir.mkdir(exist_ok=True)
        descriptor, name = tempfile.mkstemp(prefix='.state-', suffix='.json', dir=self.work_dir)
        with os.fdopen(descriptor, 'w', encoding='utf-8') as handle:
            json.dump(self.state, handle)
        os.replace(name, self.state_path)

    def clean_temporary_files(self):
        if self.work_dir.is_dir():
            for leftover in self.work_dir.glob('convert-*.mp4'):
                leftover.unlink(missing_ok=True)

    def library_videos(self):
        for folder, directories, names in os.walk(self.media_dir):
            directories[:] = sorted(name for name in directories if name not in SKIP_DIRS)
            for name in sorted(names):
                path = Path(folder) / name
                if path.suffix.lower() in SUFFIXES and path.is_file() and not path.is_symlink():
                    yield path

    def probe(self, path):
        result = self._run([self.ffprobe, '-v', 'error', '-print_format', 'json', '-show_format',
                            '-show_streams', str(path)], timeout=120, capture=True)
        try:
            data = json.loads(result)
        except ValueError as error:
            raise ConversionError('ffprobe returned unreadable output') from error
        streams = data.get('streams', [])
        video = next((s for s in streams if s.get('codec_type') == 'video'
                      and not s.get('disposition', {}).get('attached_pic')), None)
        duration = float(data.get('format', {}).get('duration') or (video or {}).get('duration') or 0)
        return dict(video_codec=video.get('codec_name') if video else None,
                    video_index=int(video.get('index', 0)) if video else None,
                    width=int(video.get('width') or 0) if video else 0,
                    height=int(video.get('height') or 0) if video else 0,
                    pix_fmt=video.get('pix_fmt') if video else None,
                    audio_codecs=[s.get('codec_name') for s in streams if s.get('codec_type') == 'audio'],
                    duration=duration)

    def candidates(self, save=True):
        """Settled files needing conversion, shortest first so Shorts benefit soonest."""
        found = []
        settle_ns = self.options.settle_minutes * 60 * 1_000_000_000
        now_ns = int(self.clock() * 1_000_000_000)
        for path in self.library_videos():
            if self.stop_event.is_set():
                break
            relative = path.relative_to(self.media_dir).as_posix()
            stat = path.stat()
            # Downloads are renamed into place, which updates ctime; wait until a file is settled.
            if now_ns - max(stat.st_mtime_ns, stat.st_ctime_ns) < settle_ns:
                continue
            if self.state['ok'].get(relative) == identity(stat):
                continue
            failed = self.state['failed'].get(relative)
            if failed and failed.get('identity') == identity(stat):
                continue
            try:
                info = self.probe(path)
            except (ConversionError, OSError, subprocess.SubprocessError) as error:
                self._record_failure(relative, stat, f'probe failed: {error}')
                continue
            reason = conversion_reason(info)
            if reason is None:
                self.state['ok'][relative] = identity(stat)
                continue
            found.append((path, info, reason))
        if save:
            self.save_state()
        return sorted(found, key=lambda item: (item[1]['duration'], str(item[0])))

    def run_pass(self):
        """Converts until nothing is waiting. The library is rescanned before each file, so videos that
        arrive during a long backlog join the queue; checked files are not probed again, so this is cheap."""
        self.work_dir.mkdir(exist_ok=True)
        self.load_state()
        self.clean_temporary_files()
        converted, deferred = 0, set()
        while not self.stop_event.is_set():
            waiting = [item for item in self.candidates() if item[0] not in deferred]
            if not waiting:
                break
            path, info, reason = waiting[0]
            log.info('Converting %s (%s, %.1f min); %d waiting, %.1f h in total',
                     path.relative_to(self.media_dir).as_posix(), reason, info['duration'] / 60,
                     len(waiting), sum(item[1]['duration'] for item in waiting) / 3600)
            result = self.convert(path, info, reason)
            if result == 'converted':
                converted += 1
            elif result == 'deferred':
                deferred.add(path)  # Not enough space now; retried on the next pass.
        return converted

    def convert(self, path, info, reason):
        relative = path.relative_to(self.media_dir).as_posix()
        before = path.stat()
        needed = int(before.st_size * 1.5) + self.options.reserve_mb * 1024 * 1024
        if shutil.disk_usage(self.work_dir).free < needed:
            log.warning('Deferring %s: needs %d MB free for the temporary copy', relative, needed // 2**20)
            return 'deferred'
        descriptor, name = tempfile.mkstemp(prefix='convert-', suffix='.mp4', dir=self.work_dir)
        os.close(descriptor)
        temporary = Path(name)
        started = time.monotonic()
        try:
            timeout = max(600, int(info['duration'] * self.options.timeout_factor))
            self._run(encode_command(self.ffmpeg, path, temporary, info, self.options), timeout=timeout)
            result = self.probe(temporary)
            problems = verification_problems(info, result, self.options.max_short_side)
            if problems:
                raise ConversionError('; '.join(problems))
            # A truncated file fails when its last seconds are decoded.
            self._run([self.ffmpeg, '-hide_banner', '-nostdin', '-v', 'error', '-sseof', '-3', '-i', str(temporary),
                       '-map', '0:v:0', '-f', 'null', '-'], timeout=300)
            self.replace_if_unchanged(path, temporary, before)
            after = path.stat()
            self.state['ok'][relative] = identity(after)
            self.state['failed'].pop(relative, None)
            self.save_state()
            elapsed = time.monotonic() - started
            log.info('Converted %s (%s %dx%d -> h264 %dx%d): %.1f MB -> %.1f MB in %.0f s (%.1fx realtime)',
                     relative, reason, info['width'], info['height'], result['width'], result['height'],
                     before.st_size / 1e6, after.st_size / 1e6, elapsed,
                     info['duration'] / elapsed if elapsed else 0)
            return 'converted'
        except Exception as error:
            if self.stop_event.is_set():
                return 'stopped'
            # Recorded, so the queue moves on; retried only after the file changes.
            self._record_failure(relative, before, str(error) or type(error).__name__)
            self.save_state()
            log.warning('Not converted %s: %s', relative, str(error)[:500])
            return 'failed'
        finally:
            temporary.unlink(missing_ok=True)

    @staticmethod
    def replace_if_unchanged(path, temporary, before):
        current = path.stat()
        if identity(current) != identity(before):
            raise ConversionError('the original changed during conversion')
        shutil.copymode(path, temporary)
        os.utime(temporary, ns=(before.st_atime_ns, before.st_mtime_ns))
        os.replace(temporary, path)

    def _record_failure(self, relative, stat, message):
        self.state['failed'][relative] = dict(identity=identity(stat), error=message[:1000], at=int(self.clock()))

    def _run(self, command, timeout, capture=False):
        try:
            self.process = subprocess.Popen(command, stdin=subprocess.DEVNULL,
                                            stdout=subprocess.PIPE if capture else subprocess.DEVNULL,
                                            stderr=subprocess.PIPE,
                                            preexec_fn=_lower_priority if os.name == 'posix' else None)
        except FileNotFoundError as error:
            raise ConversionError(f'{command[0]} executable not found') from error
        deadline = time.monotonic() + timeout
        try:
            while True:
                if self.stop_event.is_set():
                    raise ConversionError('converter stopped')
                if time.monotonic() >= deadline:
                    raise ConversionError(f'{Path(command[0]).name} exceeded {timeout} seconds')
                try:
                    output, errors = self.process.communicate(timeout=.5)
                    break
                except subprocess.TimeoutExpired:
                    continue
            if self.process.returncode:
                raise ConversionError(errors.decode('utf-8', errors='replace').strip()[-1200:]
                                      or f'{Path(command[0]).name} exited with code {self.process.returncode}')
            return output.decode('utf-8', errors='replace') if capture else ''
        finally:
            if self.process.poll() is None:
                self.process.kill()
                self.process.communicate()
            self.process = None

    def stop(self, *_):
        self.stop_event.set()


def dry_run(converter):
    """Read-only: probes and lists candidates without writing state or touching any file."""
    converter.load_state()
    found = converter.candidates(save=False)
    total = sum(item[1]['duration'] for item in found)
    size = sum(item[0].stat().st_size for item in found)
    for path, info, reason in found:
        print(f"{reason:22s} {info['width']}x{info['height']:<5d} {info['duration'] / 60:6.1f} min  "
              f"{path.relative_to(converter.media_dir).as_posix()}")
    print(f'{len(found)} files to convert: {total / 3600:.1f} h of video, {size / 1e9:.1f} GB now. '
          f"{len(converter.state['failed'])} files could not be read or converted.")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument('--media', type=Path, required=True)
    parser.add_argument('--dry-run', action='store_true', help='List what would be converted; change nothing')
    parser.add_argument('--once', action='store_true', help='Run one pass and exit')
    parser.add_argument('--interval-minutes', type=float, default=5, help='Idle wait before looking for new files')
    parser.add_argument('--settle-minutes', type=float, default=10)
    parser.add_argument('--max-short-side', type=int, default=720)
    parser.add_argument('--crf', type=int, default=23)
    parser.add_argument('--keyframe-at', default='10', help='ffmpeg -force_key_frames value; 10 matches the Shorts start')
    parser.add_argument('--preset', default='medium')
    parser.add_argument('--threads', type=int, default=4)
    parser.add_argument('--timeout-factor', type=float, default=4.0, help='Encode timeout as a multiple of duration')
    parser.add_argument('--reserve-mb', type=int, default=2048, help='Free space to keep beyond the temporary copy')
    parser.add_argument('--ffmpeg', default='ffmpeg')
    parser.add_argument('--ffprobe', default='ffprobe')
    options = parser.parse_args(argv)
    logging.basicConfig(level=logging.INFO, format='%(asctime)s %(levelname)s %(message)s')
    converter = MediaConverter(options.media, options, options.ffmpeg, options.ffprobe)
    if options.dry_run:
        dry_run(converter)
        return
    signal.signal(signal.SIGINT, converter.stop)
    signal.signal(signal.SIGTERM, converter.stop)
    while not converter.stop_event.is_set():
        converted = converter.run_pass()
        if converted:
            log.info('Queue empty: %d converted; checking for new videos every %g minutes', converted,
                     options.interval_minutes)
        if options.once:
            break
        converter.stop_event.wait(options.interval_minutes * 60)
    converter.clean_temporary_files()


if __name__ == '__main__':
    main()
