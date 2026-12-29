"""Check an installed -Pnativedo.fakeSite=true debug APK on an isolated ANDROID_SERIAL.

Run `python scripts/emulator/telegram_probe.py self-test` to exercise the guards, then
`... start` to launch a fresh observation and `... check` after the flow settles.
Only the fixture's probe files are removed. No logcat filters or network access needed.
"""

import argparse
from collections import Counter
import os
import time

from device import ACTIVITY, PACKAGE, FlowError, adb, wait_for

JOURNAL = 'files/telegram-probe'
FORBIDDEN = ('native_init', 'native_sendRequest', 'sqlite_opendb')
EVENTS = ('request_attempts', *FORBIDDEN)
CONTROL = 'files/telegram-control-'


def private(*args, check=True):
    return adb('shell', 'run-as', PACKAGE, *args, check=check)


def launch(control=None):
    adb('shell', 'am', 'force-stop', PACKAGE)
    private('mkdir', '-p', 'files')
    private('rm', '-f', JOURNAL, *(CONTROL + key for key in EVENTS))
    if 'start ' in private('cat', JOURNAL, check=False):
        raise FlowError('Could not clear previous observation')
    if control:
        private('touch', CONTROL + control)
    adb('shell', 'am', 'start', '-n', ACTIVITY)
    marker = 'control_done' if control else 'start '
    wait_for(marker, lambda: marker in private('cat', JOURNAL, check=False), 40)


def observe(control=None, *, finished=False):
    events = private('cat', JOURNAL).splitlines()
    # AndroidJUnitRunner exits before am instrument returns. Its fresh journal
    # must still contain exactly one process, with no events from other runs.
    pid = (events[0].removeprefix('start ') if finished and events
           else adb('shell', 'pidof', PACKAGE).strip())
    if not pid.isdigit() or events.count('start ' + pid) != 1:
        raise FlowError('Missing or stale Telegram probe')
    events.remove('start ' + pid)
    if control:
        index = events.index('control_begin')
        if events[index:index + 3] != ['control_begin', control, 'control_done']:
            raise FlowError(f'Expected one {control} in the control window')
        events.remove('control_begin')
        events.remove('control_done')
    counts = Counter(events)
    if counts.keys() - set(EVENTS):
        raise FlowError('Unexpected probe event or process restart')
    print(control or 'fixture', ' '.join(f'{key}={counts[key]}' for key in EVENTS))
    return counts


def check(counts):
    # A Java request attempt does not imply a call through JNI.
    if any(counts[key] for key in FORBIDDEN):
        raise FlowError('Telegram service isolation failed')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('command', choices=('start', 'check', 'self-test'))
    args = parser.parse_args()
    if not os.getenv('ANDROID_SERIAL') or not PACKAGE.endswith('.fixture'):
        parser.error('select an isolated ANDROID_SERIAL and disable the legacy control')
    if args.command != 'check':
        launch()
    if args.command == 'self-test':
        time.sleep(3)
    check(observe())
    if args.command == 'self-test':
        for key in EVENTS:
            launch(key)
            counts = observe(key)
            if key == 'request_attempts':
                check(counts)
                continue
            if sum(counts[k] for k in FORBIDDEN) != 1:
                raise FlowError(f'Expected only {key}')
            try:
                check(counts)
            except FlowError:
                continue
            raise FlowError(f'Missed {key}')
        print('Each blocked call independently fails the isolation check.')


if __name__ == '__main__':
    main()
