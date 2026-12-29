"""Run Android contracts on a freshly installed fixture, including its JNI checks."""

import os
import re
import subprocess

from device import PACKAGE, FlowError, adb
from telegram_probe import check, observe


def run_group(selector):
    runner = f'{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner'
    gate = 'io.github.baba983.nativedo.auth.SessionGateTest'
    run = subprocess.run(['adb', 'shell', 'am', 'instrument', '-w', '-r', '-e', selector, gate, runner],
                         capture_output=True, text=True, errors='replace', timeout=900)
    result = run.stdout
    # adb can exit 0 for a missing runner, zero tests, a crashed process or a failed test.
    count = re.search(r'^OK \(([1-9]\d*) tests?\)$', result, re.MULTILINE)
    statuses = re.findall(r'^INSTRUMENTATION_STATUS_CODE: (-?\d+)$', result, re.MULTILINE)
    if (run.returncode or not count or statuses != ['1', '0'] * int(count[1])
            or not result.rstrip().endswith('INSTRUMENTATION_CODE: -1')):
        # Avoid logging assertion payloads that might contain request data.
        failed = []
        for block in result.split('INSTRUMENTATION_STATUS_CODE:')[:-1]:
            names = re.findall(r'^INSTRUMENTATION_STATUS: (?:class|test)=([\w.$]+)$', block, re.MULTILINE)
            if 'INSTRUMENTATION_STATUS: stack=' in block:
                failed.append('.'.join(names))
        raise FlowError(f'Instrumentation failed or incomplete: {failed or "no complete test run"}')
    check(observe(finished=True))
    print(selector, gate, count[0], flush=True)


if __name__ == '__main__':
    if not os.getenv('ANDROID_SERIAL') or not PACKAGE.endswith('.fixture'):
        raise SystemExit('Select an isolated fixture and disable the legacy control')
    # A stale login callback opens a WebView. Its browser state can survive CookieManager
    # cleanup and contaminate the next challenge test. Run both partitions from cold starts.
    run_group('notClass')
    if adb('shell', 'pm', 'clear', PACKAGE).strip() != 'Success':
        raise FlowError('Could not reset fixture between instrumentation processes')
    run_group('class')
