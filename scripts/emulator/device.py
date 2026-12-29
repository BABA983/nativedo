"""What a flow does to the emulator: reads the screen, touches it, and keeps the evidence."""

from __future__ import annotations

import os
import re
import struct
import subprocess
import time
import xml.etree.ElementTree as ElementTree
from pathlib import Path

PACKAGE = ("io.github.baba983.nativedo.debug" if os.getenv("NATIVEDO_LEGACY_CONTROL") == "1"
           else "io.github.baba983.nativedo.fixture")
ACTIVITY = f"{PACKAGE}/io.github.baba983.nativedo.app.NativeDoActivity"
EDIT_TEXT = "android.widget.EditText"
HOME_KEY = "3"


class FlowError(Exception):
    """A step did not come about. The message says which, and is what a broken build is judged by."""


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


def words_of(node) -> str:
    return f"{node.get('text')}\n{node.get('content-desc')}"


def bounds(node) -> tuple[int, int, int, int]:
    left, top, right, bottom = map(int, re.findall(r"-?\d+", node.get("bounds")))
    return left, top, right, bottom


class Device:
    def __init__(self, output: Path) -> None:
        self.output = output
        self._shots = 0

    # ---------------------------------------------------------------- evidence

    def shot(self, name: str) -> None:
        self._shots += 1
        png = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60)
        (self.output / f"{self._shots}-{name}.png").write_bytes(png.stdout)

    def follow_logs(self) -> None:
        """Copies the logs out as they are written, so they outlive an emulator that dies."""
        adb("logcat", "-b", "all", "-c", check=False)
        for name, buffer in (("logcat", "all"), ("crash", "crash")):
            with open(self.output / f"{name}.txt", "wb") as target:
                subprocess.Popen(["adb", "logcat", "-b", buffer], stdout=target,
                                 stderr=subprocess.DEVNULL)

    def crash(self) -> str:
        """What the system's crash log says of the app: a Java stack, or a native one."""
        log = (self.output / "crash.txt").read_text(encoding="utf-8", errors="replace")
        return log if f"Process: {PACKAGE}" in log or f">>> {PACKAGE}" in log else ""

    def alive(self) -> bool:
        return adb("get-state", check=False, timeout=20).strip() == "device"

    def pid(self) -> str:
        return adb("shell", "pidof", PACKAGE, check=False).strip()

    # ---------------------------------------------------------------- the screen

    def screen(self) -> list:
        """The accessibility tree, empty while the screen is too busy to be read."""
        adb("shell", "rm", "-f", "/sdcard/ui.xml", check=False)
        adb("shell", "uiautomator", "dump", "/sdcard/ui.xml", check=False)
        text = adb("shell", "cat", "/sdcard/ui.xml", check=False)
        if "</hierarchy>" not in text:
            return []
        (self.output / "last.xml").write_text(text, encoding="utf-8")
        return list(ElementTree.fromstring(text).iter("node"))

    def brightness(self, x: int, y: int) -> int:
        """How light one pixel is, from 0 to 255."""
        raw = subprocess.run(["adb", "exec-out", "screencap"], capture_output=True, timeout=60).stdout
        width, height = struct.unpack_from("<II", raw)
        at = len(raw) - width * height * 4 + (y * width + x) * 4
        return sum(raw[at:at + 3]) // 3

    def find(self, *words: str, nodes: list | None = None, package: str = PACKAGE):
        """A node whose text or description is exactly one of [words]."""
        for node in self.screen() if nodes is None else nodes:
            if node.get("package") == package and (
                    node.get("text") in words or node.get("content-desc") in words):
                return node
        return None

    def find_part(self, part: str, nodes: list | None = None, package: str = PACKAGE):
        """A node that has [part] somewhere in its text or description."""
        for node in self.screen() if nodes is None else nodes:
            if node.get("package") == package and part in words_of(node):
                return node
        return None

    def field(self, nodes: list | None = None):
        for node in self.screen() if nodes is None else nodes:
            if node.get("package") == PACKAGE and node.get("class") == EDIT_TEXT:
                return node
        return None

    def wait_words(self, *words: str, seconds: float = 40):
        return wait_for(" or ".join(words), lambda: self.find(*words), seconds)

    def wait_part(self, part: str, seconds: float = 40):
        return wait_for(f"“{part}” on the screen", lambda: self.find_part(part), seconds)

    # ---------------------------------------------------------------- touches

    def tap_at(self, x: int, y: int) -> None:
        adb("shell", "input", "tap", str(x), str(y))

    def tap(self, node) -> None:
        left, top, right, bottom = bounds(node)
        self.tap_at((left + right) // 2, (top + bottom) // 2)

    def tap_send(self, node) -> None:
        """Upstream's send button takes touches only on the round part at its right end."""
        _, top, right, bottom = bounds(node)
        half = (bottom - top) // 2
        self.tap_at(right - half, top + half)

    def hold(self, node) -> None:
        left, top, right, bottom = bounds(node)
        x, y = str(left + (right - left) // 3), str((top + bottom) // 2)
        adb("shell", "input", "swipe", x, y, x, y, "900")

    def swipe(self, start: int, end: int, millis: int = 330) -> None:
        adb("shell", "input", "swipe", "560", str(start), "560", str(end), str(millis))

    def key(self, code: str) -> None:
        adb("shell", "input", "keyevent", code)

    def type(self, text: str) -> None:
        adb("shell", "input", "text", text)

    def open_link(self, url: str) -> None:
        adb("shell", "am", "start", "-a", "android.intent.action.VIEW", "-d", url, "-n", ACTIVITY)
