"""Run once per side on an isolated, Chinese-locale TinyDroid, with ANDROID_SERIAL set.

    python scripts/emulator/message_actions.py telegram OUT
    python scripts/emulator/message_actions.py nativedo OUT
    python scripts/emulator/message_actions.py compare OUT

Use run-pair.sh APK_DIR NEW_OUTPUT_DIR to start both isolated fixtures in sequence.
"""

import argparse
import json
import os
import time
from pathlib import Path

from composing import WritingSite
from device import PACKAGE, Device, FlowError, adb, bounds, wait_for
from fake_site import PORT, SHORT_TOPIC
from flows import open_topic, sign_in
from topic_reader import cancel_selection_share, slide_out

TEXT = "集合地点：图书馆"
TELEGRAM = "org.telegram.messenger.beta"


class MenuSite(WritingSite):
    def topic(self, path, query):
        topic = super().topic(path, query)
        topic["valid_reactions"] = ["heart", "rocket", "+1", "laughing", "eyes", "tada"]
        return topic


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


def paired_actions(device: Device, package: str) -> dict:
    result = message_actions(device, package)

    def find(*labels):
        return device.find(*labels, package=package)

    def panel():
        return find("搜索表情", "Search")

    # The left gutter above the avatar selects the message, the avatar itself opens its menu.
    row = wait_for("message before gutter hold", lambda: device.find_part(TEXT, package=package), 10)
    _, top, _, bottom = bounds(row)
    if package == PACKAGE:
        y = str(bottom - 46)
        adb("shell", "input", "swipe", "52", y, "52", y, "920")
        device.wait_words("查看主页", seconds=5)
        device.key("4")
        wait_for("avatar menu dismissed", lambda: find("查看主页") is None, 5)
    y = str(top + 24)
    adb("shell", "input", "swipe", "9", y, "9", y, "920")
    wait_for("left gutter selection", lambda: find("1 Selected", "已选 1 条"), 5)
    device.key("4")
    wait_for("left gutter selection cleared", lambda: find("1 Selected", "已选 1 条") is None, 5)

    device.tap(wait_for("emoji button", lambda: find("站点表情", "Emoji, stickers, and GIFs"), 10))
    wait_for("emoji panel", panel, 10)
    time.sleep(0.7)  # Let the panel finish moving the message before tapping it.
    row = wait_for("message above emoji panel", lambda: device.find_part(TEXT, package=package), 10)
    left, top, right, bottom = bounds(row)
    device.tap_at(left + (right - left) // 3, (top + bottom) // 2)
    wait_for("menu over emoji panel", lambda: find("Copy", "复制"), 10)
    time.sleep(0.5)
    device.shot("panel-menu")
    # Compare against a complete label on this device, not a hard-coded pixel height.
    labels = ("Reply", "Copy", "Forward") if package == TELEGRAM else ("全部反应", "复制", "复制链接")
    nodes = device.screen()
    heights = []
    for label in labels:
        item = device.find(label, nodes=nodes, package=package)
        if item is None:
            raise FlowError(f"missing menu action above emoji panel: {label}")
        _, top, _, bottom = bounds(item)
        heights.append(bottom - top)
    if min(heights) < max(heights) - 1:
        raise FlowError(f"clipped menu action above emoji panel: {heights}")
    device.key("4")
    panel_top = bounds(wait_for("Back leaves emoji panel open", panel, 10))[1]
    device.shot("panel-back")
    device.hold(wait_for("message above panel", lambda: device.find_part(TEXT, package=package), 10))
    wait_for("selection over emoji panel", lambda: find("1 Selected", "已选 1 条"), 10)
    time.sleep(0.5)
    device.shot("panel-selection")
    # While picking, the keyboard is visible but disabled for accessibility.
    action = (wait_for("Forward above keyboard", lambda: find("Forward", "转发"), 5)
              if package == TELEGRAM else cancel_selection_share(device, 1, TEXT))
    if bounds(action)[3] > panel_top:
        raise FlowError("selection actions displaced the emoji panel")
    device.key("4")
    wait_for("Back clears selection", lambda: find("1 Selected", "已选 1 条") is None, 10)
    if abs(bounds(wait_for("restored emoji panel", panel, 5))[1] - panel_top) > 2:
        raise FlowError("emoji panel moved after selection")
    device.shot("panel-restored")

    home = ("Search Chats", "搜索聊天", "搜索 linux.do")
    slide_out(device, package, ("搜索表情", "Search"), home)
    if package == TELEGRAM:
        open_fixture_chat(device)
    else:
        open_topic(device, SHORT_TOPIC)
    row = wait_for("message after reopening", lambda: device.find_part(TEXT, package=package), 10)
    _, top, _, bottom = bounds(row)
    y = str((top + bottom) // 2)
    adb("shell", "input", "swipe", "696", y, "696", y, "900")
    slide_out(device, package, ("1 Selected", "已选 1 条"), home)

    if package == TELEGRAM:
        open_fixture_chat(device)
    else:
        open_topic(device, SHORT_TOPIC)
    row = wait_for("reply source", lambda: device.find_part(TEXT, package=package), 10)
    left, top, right, bottom = bounds(row)
    device.tap_at(left + (right - left) // 3, (top + bottom) // 2)
    device.tap(wait_for("reply action", lambda: find("Reply", "回复"), 5))
    wait_for("reply strip", lambda: find("Cancel reply", "取消回复"), 5)
    device.tap(wait_for("composer", lambda: find("Message", "输入内容"), 5))
    device.type("Question")
    device.key("66")
    device.type("Paragraph")
    wait_for("two lines", lambda: find("Question\nParagraph"), 5)
    if find("Rich Editor", "长文编辑器") is not None:
        raise FlowError("expanded editor offered before the third line")
    device.key("66")
    device.type("Details")
    expand = wait_for("expand three lines", lambda: find("Rich Editor", "长文编辑器"), 5)
    device.key("19")  # Up, then End: the caret belongs on the middle line.
    device.key("123")
    device.shot("before-expand")
    device.tap(expand)
    wait_for("editor toolbar", lambda: find("Text style", "文字样式"), 5)
    # Don't tap to focus. A non-focusable sheet lets the hidden composer consume the key.
    device.type("X")
    wait_for("typing in the visible editor", lambda: find("ParagraphX", "Question\nParagraphX\nDetails"), 5)
    device.shot("expanded")
    slide_out(device, package, ("Text style", "文字样式"), ("Question\nParagraphX\nDetails",))
    wait_for("reply after collapse", lambda: find("Cancel reply", "取消回复"), 5)
    device.shot("collapsed")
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
        report.write_text(json.dumps(paired_actions(device, TELEGRAM)))
        return

    site = MenuSite()
    # Keep the same target above the composer when the emoji panel opens.
    site.floors(SHORT_TOPIC)[3]["cooked"] = (
        f"<p><strong>{TEXT}</strong><br>拍照后沿河边步道往南走，过桥再右转。如果明天下雨，就改去室内展厅。</p>"
    )
    site.start()
    adb("reverse", f"tcp:{PORT}", f"tcp:{PORT}")
    try:
        sign_in(device, site)
        open_topic(device, SHORT_TOPIC)
        report.write_text(json.dumps(paired_actions(device, PACKAGE)))
    finally:
        adb("reverse", "--remove", f"tcp:{PORT}", check=False)


if __name__ == "__main__":
    main()
