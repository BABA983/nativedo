"""Run once per side on an isolated, Chinese-locale TinyDroid, with ANDROID_SERIAL set.

    python scripts/emulator/message_actions.py telegram OUT
    python scripts/emulator/message_actions.py nativedo OUT
    python scripts/emulator/message_actions.py compare OUT

Use run-pair.sh APK_DIR NEW_OUTPUT_DIR to start both isolated fixtures in sequence.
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


def open_fixture_chat(device: Device) -> None:
    activities = adb("shell", "dumpsys", "activity", "activities")
    if not any("mResumedActivity" in line and TELEGRAM + "/offline.FixtureActivity" in line
               for line in activities.splitlines()):
        raise FlowError("expected the offline Telegram fixture")

    def first_chat():
        nodes = device.screen()
        dismiss = device.find("Not now", "暂不", nodes=nodes, package=TELEGRAM)
        if dismiss is not None:
            device.tap(dismiss)
            return None
        if device.find("林夏", nodes=nodes, package=TELEGRAM) is not None:
            return True
        # DialogCell has no accessible name here. 林夏 is the only pinned chat.
        search = device.find("Search Chats", "搜索聊天", nodes=nodes, package=TELEGRAM)
        if search is not None:
            return next((n for n in nodes if n.get("package") == TELEGRAM
                         and n.get("class") == "android.view.ViewGroup" and n.get("focusable") == "true"
                         and bounds(n)[1] >= bounds(search)[3] and bounds(n)[0] == 0), None)

    row = wait_for("pinned Telegram chat", first_chat, 40)
    if row is not True:
        device.tap(row)
    wait_for("林夏 chat", lambda: device.find("林夏", package=TELEGRAM), 30)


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
        # Back replaces last.xml. Keep the exact tree used to judge each gesture.
        (device.output / "last.xml").replace(device.output / f"{name}.xml")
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
        open_fixture_chat(device)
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
