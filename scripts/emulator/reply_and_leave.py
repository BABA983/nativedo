#!/usr/bin/env python3
"""Sends a reply on a running emulator and leaves the topic before the site has answered.

    reply_and_leave.py APK OUTPUT_DIR [--expect-crash TEXT]

The app must have been built against the fake site's address. With `--expect-crash` the flow
succeeds only if the app crashes with TEXT in its stack: that is how a build known to be broken
proves that the flow can see the failure at all.
"""

from __future__ import annotations

import argparse
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ElementTree
from pathlib import Path

from fake_site import BASE, PORT, TOPIC_ID, FakeSite

PACKAGE = "io.github.baba983.nativedo.debug"
ACTIVITY = f"{PACKAGE}/io.github.baba983.nativedo.app.NativeDoActivity"
# Short, because the emulator's keyboard needs seconds for a key at first and Android drops the
# keys that have waited ten.
REPLY = "Hi"
# The words are upstream's, in English on builds older than the Chinese interface.
SEND = ("发送", "Send")
BACK = ("返回", "Go back", "Back")


class FlowError(Exception):
    """The flow could not be carried out, which says nothing about the app's behavior."""


def adb(*args: str, check: bool = True, timeout: float = 120) -> str:
    done = subprocess.run(["adb", *args], capture_output=True, timeout=timeout)
    out = done.stdout.decode("utf-8", "replace")
    if check and done.returncode:
        raise FlowError(f"adb {' '.join(args)}: {out}{done.stderr.decode('utf-8', 'replace')}")
    return out


def wait_for(what: str, look, seconds: float, pause: float = 0.2):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        found = look()
        # An XML element without children is false in itself, so only these two mean "not yet".
        if found is not None and found is not False:
            return found
        time.sleep(pause)
    raise FlowError(f"waited {seconds:.0f} s for {what}")


class Flow:
    def __init__(self, output: Path) -> None:
        self.output = output
        self.site = FakeSite()

    def shot(self, name: str) -> None:
        png = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60)
        (self.output / f"{name}.png").write_bytes(png.stdout)

    def screen(self, name: str = "last"):
        """The accessibility tree, or None while the screen is too busy to be read."""
        adb("shell", "rm", "-f", "/sdcard/ui.xml", check=False)
        adb("shell", "uiautomator", "dump", "/sdcard/ui.xml", check=False)
        text = adb("shell", "cat", "/sdcard/ui.xml", check=False)
        if "</hierarchy>" not in text:
            return None
        (self.output / f"{name}.xml").write_text(text, encoding="utf-8")
        return list(ElementTree.fromstring(text).iter("node"))

    def composer(self, nodes):
        return next((n for n in nodes if n.get("package") == PACKAGE
                     and n.get("class") == "android.widget.EditText"), None)

    def ready_to_send(self):
        nodes = self.screen("typed") or []
        field = self.composer(nodes)
        typed = field is not None and field.get("text") == REPLY
        return nodes if typed and self.described(nodes, SEND) is not None else None

    def described(self, nodes, words):
        return next((n for n in nodes if n.get("package") == PACKAGE
                     and n.get("content-desc") in words), None)

    def tap(self, node) -> None:
        left, top, right, bottom = map(int, re.findall(r"\d+", node.get("bounds")))
        adb("shell", "input", "tap", str((left + right) // 2), str((top + bottom) // 2))

    def tap_send(self, node) -> None:
        """Upstream's send button takes touches only on the round part at its right end."""
        _, top, right, bottom = map(int, re.findall(r"\d+", node.get("bounds")))
        half = (bottom - top) // 2
        adb("shell", "input", "tap", str(right - half), str(top + half))

    def pid(self) -> str:
        return adb("shell", "pidof", PACKAGE, check=False).strip()

    def crash(self) -> str:
        """What Android's crash log says of the app: a Java stack, or a native one."""
        log = (self.output / "crash.txt").read_text(encoding="utf-8", errors="replace")
        return log if f"Process: {PACKAGE}" in log or f">>> {PACKAGE}" in log else ""

    def follow_logs(self) -> None:
        """Copies the logs out as they are written, so they outlive an emulator that dies."""
        adb("logcat", "-b", "all", "-c", check=False)
        for name, buffer in (("logcat", "all"), ("crash", "crash")):
            with open(self.output / f"{name}.txt", "wb") as target:
                subprocess.Popen(["adb", "logcat", "-b", buffer], stdout=target,
                                 stderr=subprocess.DEVNULL)

    def emulator_alive(self) -> bool:
        return adb("get-state", check=False, timeout=20).strip() == "device"

    def run(self, apk: Path) -> None:
        self.site.start()
        adb("reverse", f"tcp:{PORT}", f"tcp:{PORT}")
        adb("install", "-r", "-g", str(apk), timeout=600)
        adb("shell", "am", "start", "-W", "-n", ACTIVITY)
        wait_for("the home list to be asked for", lambda: self.site.saw("GET /latest.json"), 180)
        time.sleep(4)
        self.shot("1-home")

        adb("shell", "am", "start", "-a", "android.intent.action.VIEW",
            "-d", f"{BASE}/t/topic/{TOPIC_ID}", "-n", ACTIVITY)
        wait_for("the topic to be asked for", lambda: self.site.saw(f"GET /t/{TOPIC_ID}"), 60)
        field = wait_for("the composer", lambda: self.composer(self.screen("topic") or []), 60)
        self.shot("2-topic")
        self.tap(field)
        time.sleep(1)
        adb("shell", "input", "text", REPLY)
        time.sleep(1)
        nodes = wait_for("the whole reply in the field", self.ready_to_send, 60)
        send, back = self.described(nodes, SEND), self.described(nodes, BACK)
        if back is None:
            raise FlowError("the topic has no back button to tap")
        self.shot("3-typed")

        before = self.pid()
        self.tap_send(send)
        wait_for("the reply to reach the site", self.site.reply_waiting.is_set, 20, 0.02)
        self.tap(back)
        # The reply is only in flight for a few seconds, so the topic has to be gone by then.
        # The home has a text field too, its search, so the back button is what tells them apart.
        wait_for("the topic to close", lambda: (
            lambda seen: seen is not None and self.described(seen, BACK) is None
        )(self.screen("left")), 8, 0)
        if self.site.reply_answered.is_set():
            raise FlowError("the reply was answered before the topic had closed")
        self.shot("4-left-while-sending")

        self.site.let_reply_go.set()
        wait_for("the reply to be answered", self.site.reply_answered.is_set, 10)
        time.sleep(5)
        self.shot("5-after-the-answer")
        if self.crash():
            return
        if self.pid() != before:
            raise FlowError("the app's process went away without a crash")
        if self.site.replies != [REPLY]:
            raise FlowError(f"the site should hold one reply, it holds {self.site.replies}")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("apk", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--expect-crash", metavar="TEXT")
    options = parser.parse_args()
    options.output.mkdir(parents=True, exist_ok=True)
    flow = Flow(options.output)
    flow.follow_logs()
    # Android stops a recording after three minutes by itself.
    recorder = subprocess.Popen(["adb", "shell", "screenrecord", "--size", "540x1200",
                                 "--bit-rate", "2000000", "/sdcard/flow.mp4"])
    problem = ""
    try:
        flow.run(options.apk)
    except (FlowError, subprocess.TimeoutExpired) as error:
        problem = str(error)
    (options.output / "requests.txt").write_text("\n".join(flow.site.requests), encoding="utf-8")
    crash = flow.crash()
    if not flow.emulator_alive():
        # Nothing on the device can be asked any more, and every adb call would wait for it.
        recorder.kill()
        print(crash)
        print(f"RESULT: the emulator itself is gone. {problem}")
        return 2
    if problem:
        flow.shot("stopped-here")
    adb("shell", "pkill", "-INT", "screenrecord", check=False)
    try:
        recorder.wait(20)
    except subprocess.TimeoutExpired:
        recorder.kill()
    time.sleep(1)
    adb("pull", "/sdcard/flow.mp4", str(options.output / "flow.mp4"), check=False)

    if crash:
        print(crash)
    if options.expect_crash:
        if options.expect_crash in crash:
            print(f"RESULT: crashed as expected ({options.expect_crash})")
            return 0
        print(f"RESULT: expected a crash in {options.expect_crash}, saw "
              f"{'another crash' if crash else 'none'}. {problem}")
        return 1
    if crash:
        print("RESULT: the app crashed")
        return 1
    if problem:
        print(f"RESULT: the flow stopped: {problem}")
        return 1
    if not flow.pid():
        print("RESULT: the app is no longer running")
        return 1
    print("RESULT: passed")
    return 0


if __name__ == "__main__":
    sys.exit(main())
