import argparse
import json
import os
import shutil
import subprocess
import tempfile
import time
import unittest
from pathlib import Path

import media_converter
from media_converter import (MediaConverter, ConversionError, conversion_reason, encode_command,
                             identity, scale_filter, verification_problems, WORK_DIR_NAME)


def options(**overrides):
    values = dict(max_short_side=720, crf=23, keyframe_at='10', preset='veryfast', threads=2, timeout_factor=60,
                  reserve_mb=0, settle_minutes=0)
    values.update(overrides)
    return argparse.Namespace(**values)


def info(codec='av1', width=1920, height=1080, pix_fmt='yuv420p', audio=('opus',), duration=60.0, index=0):
    return dict(video_codec=codec, video_index=index, width=width, height=height, pix_fmt=pix_fmt,
                audio_codecs=list(audio), duration=duration)


class DecisionTests(unittest.TestCase):
    def test_only_non_h264_or_unusual_pixel_formats_are_converted(self):
        self.assertEqual(conversion_reason(info('av1')), 'av1 video')
        self.assertEqual(conversion_reason(info('vp9')), 'vp9 video')
        self.assertEqual(conversion_reason(info('hevc')), 'hevc video')
        self.assertIsNone(conversion_reason(info('h264')))
        self.assertIsNone(conversion_reason(info('h264', pix_fmt='yuvj420p')))
        self.assertEqual(conversion_reason(info('h264', pix_fmt='yuv420p10le')), 'yuv420p10le pixel format')
        self.assertIsNone(conversion_reason(info(None)))

    def test_verification_rejects_wrong_codec_size_audio_and_duration(self):
        source = info(duration=300)
        good = info('h264', 1280, 720, audio=('opus',), duration=300.4)
        self.assertEqual(verification_problems(source, good, 720), [])
        self.assertEqual(verification_problems(source, {**good, 'width': 720, 'height': 1280}, 720), [])
        self.assertTrue(verification_problems(source, {**good, 'video_codec': 'av1'}, 720))
        self.assertTrue(verification_problems(source, {**good, 'width': 1920, 'height': 1080}, 720))
        self.assertTrue(verification_problems(source, {**good, 'audio_codecs': []}, 720))
        self.assertTrue(verification_problems(source, {**good, 'duration': 290.0}, 720))
        self.assertTrue(verification_problems(source, {**good, 'pix_fmt': 'yuv444p'}, 720))

    def test_command_maps_the_real_video_stream_copies_common_audio_and_caps_the_short_side(self):
        command = encode_command('ffmpeg', 'in.mp4', 'out.mp4', info(index=1, audio=('opus',)), options())
        self.assertIn('0:1', command)
        self.assertEqual(command[command.index('-c:a') + 1], 'copy')
        self.assertEqual(command[command.index('-c:v') + 1], 'libx264')
        self.assertIn('+faststart', command)
        self.assertEqual(command[command.index('-force_key_frames') + 1], '10')
        reencoded = encode_command('ffmpeg', 'in.mp4', 'out.mp4', info(audio=('vorbis',)), options())
        self.assertEqual(reencoded[reencoded.index('-c:a') + 1], 'aac')
        self.assertIn('min(720,ih)', scale_filter(720))
        self.assertIn('min(720,iw)', scale_filter(720))

    def test_scanner_ignores_the_converter_work_folder(self):
        import server
        self.assertIn(WORK_DIR_NAME, server.DOWNLOAD_PRIVATE_DIRS)


class StubConverter(MediaConverter):
    def __init__(self, media, probes, **kw):
        super().__init__(media, options(**kw))
        self.probes = probes
        self.probed = []

    def probe(self, path):
        self.probed.append(path.name)
        result = self.probes[path.name]
        if isinstance(result, Exception):
            raise result
        return result


class CandidateTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.media = Path(self.temp.name)
        for name in ('Songs/long.mp4', 'Songs/short.mp4', 'Songs/fine.mp4', 'Songs/clip.webm',
                     '.metube-tmp/partial.mp4', WORK_DIR_NAME / Path('convert-x.mp4'), 'Songs/broken.mp4'):
            path = self.media / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(b'video')
        self.probes = {'long.mp4': info(duration=600), 'short.mp4': info(duration=90),
                       'fine.mp4': info('h264'), 'broken.mp4': ConversionError('unreadable')}

    def tearDown(self):
        self.temp.cleanup()

    def test_settled_candidates_shortest_first_and_unchanged_results_are_remembered(self):
        converter = StubConverter(self.media, self.probes)
        converter.load_state()
        self.assertEqual([path.name for path, _, _ in converter.candidates()], ['short.mp4', 'long.mp4'])
        self.assertNotIn('partial.mp4', converter.probed)
        self.assertNotIn('clip.webm', converter.probed)
        state = json.loads((self.media / WORK_DIR_NAME / 'state.json').read_text())
        self.assertIn('Songs/fine.mp4', state['ok'])
        self.assertIn('Songs/broken.mp4', state['failed'])
        # Checked and failed files are not probed again until they change.
        again = StubConverter(self.media, self.probes)
        again.load_state()
        again.candidates()
        self.assertNotIn('fine.mp4', again.probed)
        self.assertNotIn('broken.mp4', again.probed)
        (self.media / 'Songs/broken.mp4').write_bytes(b'replaced video')
        retry = StubConverter(self.media, {**self.probes, 'broken.mp4': info(duration=30)})
        retry.load_state()
        self.assertEqual(retry.candidates()[0][0].name, 'broken.mp4')

    def test_recently_written_files_wait_to_settle(self):
        converter = StubConverter(self.media, self.probes, settle_minutes=10)
        converter.load_state()
        self.assertEqual(converter.candidates(), [])
        later = StubConverter(self.media, self.probes, settle_minutes=10)
        later.clock = lambda: time.time() + 11 * 60
        later.load_state()
        self.assertEqual(len(later.candidates()), 2)

    def test_dry_run_writes_nothing(self):
        shutil.rmtree(self.media / WORK_DIR_NAME)
        converter = StubConverter(self.media, self.probes)
        media_converter.dry_run(converter)
        self.assertFalse((self.media / WORK_DIR_NAME).exists())

    def test_queue_rescans_between_files_takes_new_short_videos_first_and_moves_past_problems(self):
        media = self.media
        order = []

        class Queue(StubConverter):
            def convert(self, path, info, reason):
                order.append(path.name)
                if path.name == 'short.mp4':
                    # A new download arrives while the backlog is being converted.
                    (media / 'Songs/new.mp4').write_bytes(b'video')
                    self.probes['new.mp4'] = info_new
                    self.state['ok']['Songs/short.mp4'] = identity(path.stat())
                    return 'converted'
                if path.name == 'new.mp4':
                    self.state['ok']['Songs/new.mp4'] = identity(path.stat())
                    return 'converted'
                if path.name == 'long.mp4':
                    return 'deferred'  # Not enough disk space: skipped for this pass, not retried in a loop.
                raise AssertionError(path.name)

        info_new = info(duration=30)
        queue = Queue(media, dict(self.probes))
        self.assertEqual(queue.run_pass(), 2)
        self.assertEqual(order, ['short.mp4', 'new.mp4', 'long.mp4'])

    def test_a_changed_original_is_never_replaced(self):
        source = self.media / 'Songs/long.mp4'
        temporary = self.media / 'new.mp4'
        temporary.write_bytes(b'converted')
        before = source.stat()
        time.sleep(0.01)
        source.write_bytes(b'downloaded again')
        with self.assertRaises(ConversionError):
            MediaConverter.replace_if_unchanged(source, temporary, before)
        self.assertEqual(source.read_bytes(), b'downloaded again')


FFMPEG, FFPROBE = shutil.which('ffmpeg'), shutil.which('ffprobe')


def encoders():
    if not FFMPEG:
        return ''
    return subprocess.run([FFMPEG, '-hide_banner', '-encoders'], capture_output=True, text=True).stdout


@unittest.skipUnless(FFPROBE and all(name in encoders() for name in ('libaom-av1', 'libx264', 'libopus')),
                     'Needs ffmpeg/ffprobe with libaom-av1, libx264 and libopus (the backend image has them)')
class ConversionIntegrationTests(unittest.TestCase):
    def make(self, path, size, audio=True, codec=('-c:v', 'libaom-av1', '-cpu-used', '8', '-row-mt', '1')):
        path.parent.mkdir(parents=True, exist_ok=True)
        command = [FFMPEG, '-hide_banner', '-loglevel', 'error', '-y', '-f', 'lavfi', '-i',
                   f'testsrc2=size={size}:rate=12:duration=1.5']
        if audio:
            command += ['-f', 'lavfi', '-i', 'sine=frequency=440:duration=1.5', '-c:a', 'libopus']
        subprocess.run(command + [*codec, '-pix_fmt', 'yuv420p', str(path)], check=True)

    def test_av1_files_are_replaced_in_place_with_verified_h264_and_others_untouched(self):
        with tempfile.TemporaryDirectory() as folder:
            media = Path(folder)
            landscape, portrait, fine = (media / 'Songs/landscape [a].mp4', media / 'Songs/portrait [b].mp4',
                                         media / 'Songs/fine [c].mp4')
            broken = media / 'Songs/broken [d].mp4'
            self.make(landscape, '1920x1080')
            self.make(portrait, '360x640', audio=False)
            self.make(fine, '640x360', codec=('-c:v', 'libx264'))
            broken.write_bytes(os.urandom(4096))
            old_mtime = landscape.stat().st_mtime_ns
            fine_bytes = fine.read_bytes()
            converter = MediaConverter(media, options(), FFMPEG, FFPROBE)
            self.assertEqual(converter.run_pass(), 2)
            first = converter.probe(landscape)
            self.assertEqual((first['video_codec'], first['width'], first['height']), ('h264', 1280, 720))
            self.assertEqual(first['audio_codecs'], ['opus'])
            second = converter.probe(portrait)
            self.assertEqual((second['video_codec'], second['width'], second['height']), ('h264', 360, 640))
            self.assertEqual(second['audio_codecs'], [])
            self.assertEqual(landscape.stat().st_mtime_ns, old_mtime)
            self.assertEqual(fine.read_bytes(), fine_bytes)
            self.assertTrue(broken.exists())
            self.assertEqual(sorted(p.name for p in (media / WORK_DIR_NAME).iterdir()), ['state.json'])
            # Idempotent: nothing left to convert and the failed file is not retried while unchanged.
            again = MediaConverter(media, options(), FFMPEG, FFPROBE)
            self.assertEqual(again.run_pass(), 0)


if __name__ == '__main__':
    unittest.main()
