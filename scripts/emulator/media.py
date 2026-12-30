"""Run python scripts/emulator/media.py OUTPUT on a fresh Chinese fixture installation."""

import argparse
import base64
import mimetypes
import os
import struct
import subprocess
import threading
import time
import zlib
from pathlib import Path
from urllib.parse import urlsplit

from device import PACKAGE, Device, FlowError, adb, wait_for
from fake_site import PORT, FakeSite
from flows import emoji_recovery, go_home, open_topic, sign_in
from telegram_probe import check, observe


def png(rgb, width, height):
    def chunk(tag, data):
        return struct.pack('>I', len(data)) + tag + data + struct.pack('>I', zlib.crc32(tag + data))

    header = struct.pack('>IIBBBBB', width, height, 8, 2, 0, 0, 0)
    rows = (b'\0' + rgb * width) * height
    return b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', header) + chunk(b'IDAT', zlib.compress(rows)) + chunk(b'IEND', b'')


# These survive both RGB565 and ARGB8888 decoding unchanged.
PREVIEW = bytes.fromhex('ff 00 ff')
ORIGINAL = bytes.fromhex('00 ff ff')
AVATAR = bytes.fromhex('00 ff 00')
COVER = bytes.fromhex('ff ff 00')


class MediaSite(FakeSite):
    def __init__(self):
        super().__init__()
        self.release = threading.Event()
        self.anonymous = set()
        # External photo storage can survive pm clear on TinyDroid.
        run = time.time_ns()
        self.files = {
            # Two frames, red and blue, 400ms each. A decoded still cannot satisfy both checks.
            '/uploads/loop.gif': base64.b64decode(
                'R0lGODlhCAAIAPAAAP8AAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQAKAAAACwAAAAACAAIAAAC'
                'B4SPqcvtXQAAIfkEACgAAAAsAAAAAAgACACAAAD/AAAAAgeEj6nL7V0AADs='),
            '/uploads/preview.png': png(PREVIEW, 320, 120),
            '/uploads/full.png': png(ORIGINAL, 1600, 600),
            '/uploads/face.png': png(AVATAR, 96, 96),
            '/uploads/cover.png': png(COVER, 320, 120),
            '/uploads/guide.pdf': b'%PDF-1.4\n%%EOF',
        }
        self.floors(103)[1].update(username='iris', name='Iris', avatar_template=f'/uploads/face.png?v={run}',
                                   user_title='种子用户', cooked=f"""
            <div><h2>Alpha<a class='lightbox' href='/uploads/full.png?v={run}'>
            <img src='/uploads/preview.png?v={run}' width='320' height='120'></a>Omega</h2></div>
            <p><a href='/t/106/2'>Destination</a></p>
            <details><summary>Folded</summary><a href='/t/107'>Secret link</a></details>""")
        self.floors(103)[2].update(username='river', name='River', cooked=f"""
            <p>Floor 3</p><img src='/uploads/cover.png?v={run}' width='320' height='120'>""")
        self.floors(104)[1]['cooked'] = f"""
            <p>Guide</p><p><a class='attachment' href='/uploads/guide.pdf?v={run}'>guide.pdf</a> (14 bytes)</p>
            <video src='/uploads/clip.mp4' poster='/uploads/cover.png?v={run}' width='320' height='120'></video>
            <div class='spoiler'><table><tr><td><img src='/uploads/secret.png' width='320'></td></tr></table></div>"""
        self.floors(105)[1]['cooked'] = f"""
            <p>Animation</p><img width='240' height='120' src='/uploads/loop.gif?v={run}'>
            <img width='240' height='120' src='/uploads/full.png?v={run}'>"""
        self.floors(108)[1]['cooked'] = (
            f"<p>Wide post</p><img width='1600' height='600' src='/uploads/full.png?v={run}'>"
            + '<p>Continue reading the long post.</p>' * 20)

    def answer(self, request, body):
        path = urlsplit(request.path).path
        if not path.startswith('/uploads/'):
            return super().answer(request, body)
        self.requests.append(f'{request.command} {path}')
        if '_t=emulator' not in request.headers.get('Cookie', ''):
            self.anonymous.add(path)
        if path == '/uploads/full.png':
            self.release.wait(9)
        if path not in self.files:
            request.send_error(404)
            return
        data = self.files[path]
        request.send_response(200)
        request.send_header('Content-Type', mimetypes.guess_type(path)[0])
        request.send_header('Content-Length', str(len(data)))
        request.end_headers()
        if request.command != 'HEAD':
            request.wfile.write(data)


def painted(color, minimum):
    raw = subprocess.check_output(['adb', 'exec-out', 'screencap'], timeout=30)
    return raw.count(color + b'\xff') >= minimum


def photos(device, site):
    open_topic(device, 103)
    row = device.wait_part('Alpha')
    if '种子用户' not in row.get('text') or 'Secret link' in row.get('text'):
        raise FlowError('missing author title or exposed folded content')
    wait_for('preview before original', lambda: painted(PREVIEW, 5000), 10)
    device.shot('preview')
    site.release.set()
    wait_for('original in the bubble', lambda: painted(ORIGINAL, 5000), 15)
    wait_for('author avatar', lambda: painted(AVATAR, 300), 10)
    device.shot('original')
    device.tap(device.wait_words('图片'))
    device.wait_words('图片编辑器', seconds=8)
    device.wait_part('Iris', seconds=8)
    # The bubble already paints more pixels than its accessibility bounds. The landscape
    # original must span the viewer's middle row and stay there past the opening animation.
    def full_width(color):
        raw = subprocess.check_output(['adb', 'exec-out', 'screencap'], timeout=30)
        width, height = struct.unpack_from('<II', raw)
        center = len(raw) - width * (height - height // 2) * 4
        # Count aligned pixels: a run of yellow RGBA also contains cyan across byte boundaries.
        return sum(raw[i:i + 4] == color + b'\xff' for i in range(center, center + width * 4, 4)) >= width * 0.9

    wait_for('full-width original in viewer', lambda: full_width(ORIGINAL), 10)
    for _ in range(2):
        time.sleep(0.5)
        if not full_width(ORIGINAL):
            raise FlowError('viewer lost the original after opening')
    device.shot('viewer')
    # The title and original must follow the swipe together, even across different authors.
    width, height = struct.unpack_from('<II', subprocess.check_output(['adb', 'exec-out', 'screencap'], timeout=30))
    adb('shell', 'input', 'swipe', str(width * 4 // 5), str(height // 2), str(width // 5), str(height // 2), '360')
    device.wait_part('River', seconds=8)
    wait_for('next post photo', lambda: full_width(COVER), 12)
    device.shot('next-photo')
    # Starting paint must keep the current photo onscreen, including during the toolbar animation.
    device.tap(device.wait_words('图片编辑器'))
    until = time.monotonic() + 1
    while time.monotonic() < until:
        if not full_width(COVER):
            raise FlowError('photo disappeared while entering paint mode')
    device.wait_words('绘制', seconds=8)
    device.shot('paint')
    adb('shell', 'input', 'keyevent', '4')
    device.wait_words('River', seconds=8)
    wait_for('same gallery photo after cancel', lambda: full_width(COVER), 8)
    # A clickable full-width author title used to intercept the middle of the toolbar buttons.
    device.tap(device.wait_words('分享'))
    device.wait_words('分享消息链接', seconds=8)
    adb('shell', 'input', 'keyevent', '4')
    device.wait_words('River', seconds=8)
    device.tap(device.wait_words('返回'))
    device.wait_part('Alpha', seconds=10)
    go_home(device)
    open_topic(device, 103)
    device.wait_part('Omega')
    wait_for('cached original', lambda: painted(ORIGINAL, 5000), 15)
    if site.count('GET /uploads/full.png') != 1 or site.count('GET /uploads/preview.png') != 1:
        raise FlowError('reopening fetched a cached photo again')
    media_index(device)
    destination = device.wait_part('#2  Destination', seconds=8)
    if device.find_part('Secret link') is not None or site.count('GET /t/10[67]'):
        raise FlowError('index exposed folded content or prefetched a link')
    device.tap(destination)
    device.wait_part('Topic 106', seconds=10)
    device.tap(device.wait_words('返回'))
    device.wait_part('Alpha', seconds=10)


def media_index(device):
    device.tap(device.wait_words('更多'))
    device.tap(device.wait_words('媒体与文件', seconds=8))
    device.wait_words('本页媒体与文件', seconds=8)


def documents(device, site):
    open_topic(device, 104)
    device.wait_part('Guide')
    wait_for('video cover', lambda: painted(COVER, 5000), 15)
    device.shot('cover')
    media_index(device)
    guide = device.wait_part('guide.pdf', seconds=8)
    if site.count('GET /uploads/(guide.pdf|clip.mp4|secret.png)'):
        raise FlowError('opening the post fetched a document, clip or hidden image')
    if device.find_part('secret.png') is not None:
        raise FlowError('index exposed a hidden filename')
    device.tap(guide)
    device.wait_part('另存为', seconds=10)
    device.shot('downloaded')
    if site.count('GET /uploads/guide.pdf') != 1:
        raise FlowError('expected one document download')
    adb('shell', 'input', 'keyevent', '4')
    device.wait_part('Guide', seconds=8)


def animation(device):
    open_topic(device, 105)
    device.wait_part('Animation')
    wait_for('adjacent still', lambda: painted(ORIGINAL, 5000), 10)
    for color in ('ff 00 00', '00 00 ff'):
        wait_for('animated GIF frame ' + color, lambda: painted(bytes.fromhex(color), 5000), 10)
        if not painted(ORIGINAL, 5000):
            raise FlowError('the still disappeared during GIF playback')
    device.shot('animation')


def wide_selection(device):
    open_topic(device, 108)
    wait_for('wide photo', lambda: painted(ORIGINAL, 100000), 10)
    device.hold(device.wait_part('Wide post'))
    device.wait_words('已选 1 条', seconds=8)
    # The count and highlight alone also pass when the article's checkbox is offscreen.
    # At 320 dpi the default checked circle has about 1,000 solid green pixels.
    wait_for('visible check before the post ends', lambda: painted(bytes.fromhex('5e c2 45'), 800), 5)
    if not painted(ORIGINAL, 100000):
        raise FlowError('selection clipped or shrank the wide photo')
    device.shot('wide-selection')
    device.swipe(985, 370, 750)
    device.wait_words('已选 1 条', seconds=5)
    # A single frame during the fling can still show the check before a neighbour redraws.
    time.sleep(0.5)
    if not painted(bytes.fromhex('5e c2 45'), 800):
        raise FlowError('selection check disappeared in the middle of the post')
    device.shot('wide-selection-scrolled')
    device.key('4')
    device.wait_words('输入内容')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    if not os.getenv('ANDROID_SERIAL') or not PACKAGE.endswith('.fixture'):
        parser.error('select an isolated fixture device')
    args.output.mkdir(parents=True, exist_ok=True)
    device = Device(args.output)
    site = MediaSite()
    site.start()
    adb('reverse', '--no-rebind', f'tcp:{PORT}', f'tcp:{PORT}')
    try:
        sign_in(device, site)
        pid = device.pid()
        photos(device, site)
        go_home(device)
        documents(device, site)
        go_home(device)
        animation(device)
        go_home(device)
        wide_selection(device)
        go_home(device)
        emoji_recovery(device, site)
        if not pid or device.pid() != pid or site.anonymous or site.replies or site.edits:
            raise FlowError('process changed, unauthenticated media request or unexpected write')
        check(observe())
    except FlowError:
        device.shot('failed')
        raise
    finally:
        site.release.set()
        adb('reverse', '--remove', f'tcp:{PORT}', check=False)


if __name__ == '__main__':
    main()
