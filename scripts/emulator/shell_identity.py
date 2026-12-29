"""Run on a freshly installed fixture APK: ANDROID_SERIAL=... python shell_identity.py OUTPUT."""

import argparse
import json
import os
from pathlib import Path
from threading import Event

from device import ACTIVITY, PACKAGE, Device, FlowError, adb, wait_for
from fake_site import BASE, PORT, SHORT_TOPIC, FakeSite, load
from flows import go_home, visible_floors
from telegram_probe import check, observe


class IdentitySite(FakeSite):
    def __init__(self):
        super().__init__()
        self.login = Event()
        self.release = Event()
        self.authenticated_feed = False
        self.refusal = 'forbidden'
        self.error = None

    def answer(self, request, body):
        path = request.path.split('?')[0]
        if path == '/login':
            self.login.set()
            if not self.release.wait(45):
                self.error = 'login was never released'
        elif not self.release.is_set() and (request.command not in ('GET', 'HEAD') or
                path.startswith(('/latest', '/categories', '/tags', '/notifications', '/chat/', '/t/', '/topics/'))):
            self.error = 'private request or write before login'
        if path == '/latest.json':
            self.authenticated_feed = '_t=emulator' in request.headers.get('Cookie', '')
        if path == '/u/baba/bookmarks.json':
            code, data = 200, json.dumps(load('user-bookmarks')).encode()
        elif path == '/challenge':
            code, data = 200, b'<html>Verification pending</html>'
        elif path == '/notifications.json' and self.refusal:
            code = 403
            data = b'<html>challenge-platform</html>' if self.refusal == 'challenge' else b'{"errors":["forbidden"]}'
        else:
            return super().answer(request, body)
        self.requests.append(f'{request.command} {request.path}')
        request.send_response(code)
        request.send_header('Content-Type', 'text/html' if data.startswith(b'<') else 'application/json')
        if code == 403 and self.refusal == 'challenge':
            request.send_header('cf-mitigated', 'challenge')
        request.send_header('Content-Length', str(len(data)))
        request.end_headers()
        request.wfile.write(data)


def notify_reader(reader, path=None):
    data = ['-d', BASE + path] if path else []
    adb('shell', 'am', 'start', '-n', ACTIVITY, '-a', 'io.github.baba983.nativedo.OPEN_NOTIFICATION',
        *data, '--es', 'notification_reader', reader)


def run(device, site):
    device.open_link(f'nativedo://topic/{SHORT_TOPIC}/3')
    if not site.login.wait(90):
        raise FlowError('expected a fresh fixture with no session')
    device.wait_part('登录')
    device.shot('pending-login')
    site.release.set()
    wait_for('the linked floor', lambda: 3 in visible_floors(device), 60)
    device.shot('cold-link')
    go_home(device)
    device.wait_part('Topic 101，#ai #llm')
    if site.error or not site.authenticated_feed or site.count(r'GET /t/101/3\.json\b') != 1:
        raise FlowError(site.error or 'wrong topic or missing session cookie')

    # A tap addressed to someone else must fall back to this reader's inbox.
    notify_reader('someone_else', '/t/topic/105/4')
    def refusal():
        if site.count(r'GET /t/105\b'):
            raise FlowError('opened another reader’s target')
        return device.find_part('站点拒绝了这次请求')
    refused = wait_for('a retryable refusal in the inbox', refusal, 15)
    site.refusal = None
    device.tap(refused)
    device.wait_part('Current reader only', seconds=15)
    device.shot('wrong-recipient')
    go_home(device)
    site.refusal = 'challenge'
    notify_reader('baba')
    device.tap(device.wait_part('站点要求完成验证', seconds=35))
    wait_for('the challenge page', lambda: site.count('GET /challenge') > 0, 15)
    reads = site.count('GET /notifications.json')
    device.key('4')
    # The message center refreshes once whenever it comes to the front.
    wait_for('the foreground refresh', lambda: site.count('GET /notifications.json') > reads, 15)
    device.wait_part('站点要求完成验证', seconds=35)
    if site.count('GET /notifications.json') != reads + 1:
        raise FlowError('verification cancellation triggered an extra inbox read')
    if site.count('GET /login') != 1:
        raise FlowError('cancelling verification requested login')
    go_home(device)
    notify_reader('baba', '/t/topic/106/4')
    wait_for('the recipient’s own floor', lambda: 4 in visible_floors(device), 20)
    go_home(device)
    if site.count(r'GET /t/106/4\.json\b') != 1 or site.count(r'GET /t/105\b'):
        raise FlowError('warm notification opened a wrong or duplicate target')
    device.tap(device.wait_words('更多'))
    device.wait_words('夜间模式', '日间模式')
    device.tap(device.wait_words('书签'))
    wait_for('bookmarks', lambda: site.count(r'GET /u/baba/bookmarks\.json') > 0, 15)
    go_home(device)
    device.tap(device.wait_words('更多'))
    device.wait_words('书签')
    device.tap(device.wait_words('发新帖'))
    device.wait_words('标题')
    check(observe())


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    if not os.getenv('ANDROID_SERIAL') or not PACKAGE.endswith('.fixture'):
        parser.error('select an isolated ANDROID_SERIAL and disable the legacy control')
    args.output.mkdir(parents=True, exist_ok=True)
    site = IdentitySite()
    site.notify(SHORT_TOPIC, 2, 'Current reader only')
    site.start()
    adb('reverse', f'tcp:{PORT}', f'tcp:{PORT}')
    try:
        run(Device(args.output), site)
    finally:
        site.release.set()
        adb('reverse', '--remove', f'tcp:{PORT}', check=False)
