"""Run once per side on an isolated, Chinese-locale TinyDroid, with ANDROID_SERIAL set.

    python scripts/emulator/message_actions.py telegram OUT
    python scripts/emulator/message_actions.py nativedo OUT
    python scripts/emulator/message_actions.py compare OUT

Open the offline FixtureActivity's 林夏 chat first. On the other device install a fresh
assembleDebug -Pnativedo.fakeSite=true -PabiFilter=arm64-v8a build. TinyDroid needs --net
and a WebView browser for loopback login. Use a new output directory per pair.
"""

import argparse
import json
import os
from pathlib import Path

from device import PACKAGE, Device, FlowError, adb, bounds, wait_for
from fake_site import PORT, SHORT_TOPIC, FakeSite
from flows import open_topic, sign_in

TEXT = "集合地点：图书馆"
TELEGRAM = "org.telegram.messenger.beta"


def message_actions(device: Device, package: str) -> dict:
    def message():
        return device.find_part(TEXT, package=package)

    def state():
        nodes = device.screen()
        return {name: device.find(*labels, nodes=nodes, package=package) is not None
                for name, labels in (("reply", ("Reply", "回复")), ("copy", ("Copy", "复制")),
                                     ("selected", ("1 Selected", "已选 1 条")))}

    result = {}
    for name in ("menu", "selection"):
        row = wait_for("the fixture message", message, 30)
        if state()["copy"]:
            raise FlowError("message actions already visible before gesture")
        if name == "menu":
            device.shot("message")
            left, top, right, bottom = bounds(row)
            device.tap_at(left + (right - left) // 3, (top + bottom) // 2)
        else:
            device.hold(row)
        def ready():
            current = state()
            if current["copy"] and current["selected"] == (name == "selection"):
                return current

        result[name] = wait_for(name + " with Copy", ready, 10)
        device.shot(name)
        device.key("4")
        wait_for("back to the same message", lambda: message() is not None and not state()["copy"], 10)
    return result


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("side", choices=("telegram", "nativedo", "compare"))
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    if args.side == "compare":
        reference, actual = [json.loads((args.output / side / "actions.json").read_text())
                             for side in ("telegram", "nativedo")]
        if reference != actual:
            raise SystemExit(f"Message actions differ: Telegram {reference}, NativeDo {actual}")
        print("Message actions match:", actual)
        return
    if not os.getenv("ANDROID_SERIAL") or not PACKAGE.endswith(".fixture"):
        parser.error("select an isolated ANDROID_SERIAL and disable the legacy control")
    output = args.output / args.side
    output.mkdir(parents=True, exist_ok=True)
    device = Device(output)
    report = output / "actions.json"
    report.unlink(missing_ok=True)
    if args.side == "telegram":
        activities = adb("shell", "dumpsys", "activity", "activities")
        if not any("mResumedActivity" in line and TELEGRAM + "/offline.FixtureActivity" in line
                   for line in activities.splitlines()):
            raise FlowError("open the offline Telegram fixture first")
        report.write_text(json.dumps(message_actions(device, TELEGRAM)))
        return

    site = FakeSite()
    site.floors(SHORT_TOPIC)[1]["cooked"] = (
        f"<p><strong>{TEXT}</strong><br>拍照后沿河边步道往南走，过桥再右转。如果明天下雨，就改去室内展厅。</p>"
    )
    site.start()
    adb("reverse", f"tcp:{PORT}", f"tcp:{PORT}")
    try:
        sign_in(device, site)
        open_topic(device, SHORT_TOPIC)
        report.write_text(json.dumps(message_actions(device, PACKAGE)))
    finally:
        adb("reverse", "--remove", f"tcp:{PORT}", check=False)


if __name__ == "__main__":
    main()
