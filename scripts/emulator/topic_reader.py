"""Run on a fresh, isolated Chinese fixture installation with ANDROID_SERIAL set.

    python scripts/emulator/topic_reader.py OUT

Each pass returns home. The second uses the same process and different draft topics.
The system selection toolbar fallback is calibrated for TinyDroid (720 px, 320 dpi).
"""

import argparse
import os
import re
import time
from pathlib import Path

from device import PACKAGE, Device, FlowError, adb, bounds, wait_for, words_of
from fake_site import CHANNEL, LONG_FLOORS, LONG_READ, LONG_TOPIC, PORT, SHORT_TOPIC, FakeSite, load
from flows import emoji_recovery, go_home, open_topic, send, sign_in, type_into_field, visible_floors
from telegram_probe import check, observe


class ReaderSite(FakeSite):
    def __init__(self):
        super().__init__()
        self.attempts = []
        self.reject = True

    def take_reply(self, form, send):
        self.attempts.append((form.get("topic_id"), form.get("reply_to_post_number"), form.get("raw")))
        if self.reject:
            send(load("error-422-post"), code=422)
        else:
            super().take_reply(form, send)


def paging(device: Device, site: ReaderSite, warm: bool):
    # A warm reader has already visited the last floor. Ask explicitly for the midpoint.
    before = len(site.requests)
    open_topic(device, LONG_TOPIC, LONG_READ if warm else None)
    device.wait_part(f"Floor {LONG_READ}")
    for back in (True, False):
        seam = LONG_READ - 6 if back else LONG_READ + 15
        for _ in range(10):
            time.sleep(0.8)
            floors = wait_for("visible floors", lambda: visible_floors(device) or None, 10)
            if floors != list(range(floors[0], floors[-1] + 1)):
                raise FlowError(f"gap or duplicate in the reader: {floors}")
            # FakeSite's initial slice spans floors 145 through 164. Require a fully
            # visible row beyond each seam, not just a prefetched network response.
            if len(floors) >= 4 and (floors[2] <= seam if back else floors[-3] >= seam):
                break
            _, _, _, bottom = bounds(device.field())
            start, end = bottom * 3 // 10, bottom * 3 // 4
            if not back:
                start, end = end, start
            device.swipe(start, end, 480)
        else:
            raise FlowError(f"could not cross the {'previous' if back else 'next'} page: {floors}")
        post_id = site.floors(LONG_TOPIC)[seam - 1]["id"]
        page = rf"GET /t/{LONG_TOPIC}/posts\.json\?.*={post_id}(&|$)"
        if not any(re.match(page, request) for request in site.requests[before:]):
            raise FlowError(f"missing page request for floor {seam}")
        device.shot("previous" if back else "next")
    go_home(device)
    open_topic(device, LONG_TOPIC, LONG_FLOORS)
    wait_for("last floor at the end", lambda: visible_floors(device)[-1:] == [LONG_FLOORS], 15)
    go_home(device)


def composer(device: Device, text: str, target: int | None = None):
    def matches():
        nodes = device.screen()
        field = device.field(nodes)
        if field is None or field.get("text") != text:
            return False
        close = device.find("取消回复", nodes=nodes)
        if target is None:
            return close is None
        # Exact text distinguishes the two strip labels from the multiline message cell.
        return (close is not None and device.find("Alice", nodes=nodes) is not None
                and device.find(f"Floor {target}", nodes=nodes) is not None)

    wait_for(f"expected composer text and reply target {target}", matches, 10)


def draft(device: Device, site: ReaderSite, topic: int):
    def swipe(floor: int):
        left, top, right, bottom = bounds(device.wait_part(f"Floor {floor}"))
        y = str((top + bottom) // 2)
        adb("shell", "input", "swipe", str(left + (right - left) * 2 // 5), y, str(left + 40), y, "350")
        composer(device, "Draft", floor)

    before = len(site.attempts)
    site.reject = True
    open_topic(device, topic)
    type_into_field(device, "Draft")
    time.sleep(0.7)  # The formatting bar moves the rows above it.
    swipe(3)
    device.tap(device.wait_words("取消回复"))
    composer(device, "Draft")
    swipe(4)
    go_home(device)
    open_topic(device, topic + 2)
    composer(device, "输入内容")
    go_home(device)
    open_topic(device, topic)
    composer(device, "Draft", 4)
    if len(site.attempts) != before:
        raise FlowError("leaving a draft sent it")
    send(device)
    wait_for("the rejected write", lambda: len(site.attempts) > before, 10)
    device.wait_words("回复失败", seconds=10)
    device.tap(device.wait_words("好", seconds=5))
    composer(device, "Draft", 4)
    device.shot("refused")
    go_home(device)
    open_topic(device, topic)
    composer(device, "Draft", 4)
    if site.attempts[before:] != [(str(topic), "4", "Draft")]:
        raise FlowError("wrong or repeated refused reply")
    site.reject = False
    send(device)
    wait_for("accepted reply", site.reply_answered.is_set, 10)
    composer(device, "输入内容")
    go_home(device)
    open_topic(device, topic)
    composer(device, "输入内容")
    device.wait_part("\nDraft\n", seconds=10)
    go_home(device)
    if site.attempts[before:] != [(str(topic), "4", "Draft")] * 2:
        raise FlowError("retry changed the reply or sent it more than once")
    site.reply_answered.clear()


def selection(device: Device, topic: int, handle: str | None = None):
    open_topic(device, topic)
    type_into_field(device, "Draft")
    time.sleep(0.7)
    left, top, right, bottom = bounds(device.wait_part("Floor 4"))
    device.tap_at(left + (right - left) // 4, top + (bottom - top) * 2 // 3)
    device.tap(device.wait_words("选择文本", seconds=8))
    time.sleep(1)
    device.shot("selected")
    # TinyDroid omits both handles and the floating ActionMode from uiautomator.
    # On this one-line fixture the knobs sit below the F and the trailing 4.
    left, top, right, bottom = bounds(device.wait_part("Floor 4"))
    selected = "Floor 4"
    if handle:
        if right - left != 720 or bottom - top != 120:
            raise FlowError("unrecognized selection handle geometry")
        start, end, selected = {"start": (118, 137, "loor 4"), "end": (261, 234, "Floor")}[handle]
        adb("shell", "input", "swipe", str(left + start), str(bottom), str(left + end), str(bottom), "440")
        time.sleep(1)
        device.shot(f"dragged-{handle}")
    quote = device.find("引用", "Quote")
    if quote is not None:
        device.tap(quote)
    elif right - left == 720 and bottom - top == 120:
        device.tap_at(left + 235, top + 2)
    else:
        raise FlowError("no accessible Quote action on this display")
    try:
        composer(device, f'Draft\n\n[quote="neo, post:4, topic:{topic}"]\n{selected}\n[/quote]\n\n', 4)
    except FlowError as error:
        raise FlowError(f"incorrect quote or draft after {handle or 'whole text'} selection") from error
    device.shot("quoted")
    go_home(device)


def slide_out(device: Device, package: str, layer: tuple[str, ...], home: tuple[str, ...]):
    # Release short of the threshold on the 720px fixture, then complete a second drag.
    wait_for(f"visible {layer}", lambda: device.find(*layer, package=package), 5)
    adb("shell", "input", "swipe", "22", "550", "95", "550", "530")
    time.sleep(0.7)
    wait_for(f"cancelled slide keeps {layer}", lambda: device.find(*layer, package=package), 5)
    adb("shell", "input", "swipe", "22", "550", "671", "550", "370")
    wait_for(f"slide leaves chat with {layer}", lambda: device.find(*home, package=package), 10)


def selected_body(device: Device, message: str):
    """Back should leave text selection first and message selection second."""
    device.hold(device.wait_part(message))
    device.wait_words("已选 1 条", seconds=8)
    time.sleep(0.7)
    left, top, right, bottom = bounds(device.wait_part(message))
    x = str(left + (right - left) // 4)
    y = str(top + (bottom - top) * 2 // 3)
    adb("shell", "input", "swipe", x, y, x, y, "900")
    time.sleep(1)
    device.shot("held-selected-body")
    if device.field() is not None:
        raise FlowError("holding selected text deselected the message")
    adb("shell", "input", "swipe", "22", "550", "671", "550", "370")
    time.sleep(0.7)
    device.wait_part(message, seconds=5)
    device.key("4")
    time.sleep(0.7)
    device.wait_words("已选 1 条", seconds=5)
    device.key("4")
    composer(device, "输入内容")


def cancel_selection_share(device: Device, count: int, preview: str):
    # The action bar has a Share icon too. Tap the text on the bottom button.
    def button():
        return next((n for n in device.screen() if n.get("package") == PACKAGE and n.get("text") == "分享"), None)

    share = wait_for("Share above keyboard", button, 5)
    device.tap(share)
    wait_for("system share preview", lambda: device.find_part(preview, package="android"), 8)
    device.key("4")
    device.wait_words(f"已选 {count} 条", seconds=5)
    if abs(bounds(wait_for("Share after cancellation", button, 5))[1] - bounds(share)[1]) > 3:
        raise FlowError("share cancellation moved the selection actions")
    return share


def channel_actions(device: Device):
    device.tap(device.wait_words("站点表情"))
    device.wait_words("搜索表情")
    time.sleep(0.7)
    backspace = bounds(device.wait_words("退格"))
    limit = bounds(device.wait_words("切换到键盘"))[1]
    rows = [n for n in device.screen() if "Chat " in words_of(n)
            and bounds(n)[1] > 160 and bounds(n)[3] <= limit]
    if len(rows) < 2:
        raise FlowError("need two messages above the emoji panel")
    device.hold(rows[-1])
    device.wait_words("已选 1 条", seconds=8)
    device.wait_words("回复", "Reply", seconds=5)
    device.shot("channel-panel-selection")
    device.tap(rows[-2])
    device.wait_words("已选 2 条", seconds=5)
    time.sleep(0.5)
    if device.find("回复", "Reply") is not None:
        raise FlowError("multiple messages cannot have a single reply target")
    cancel_selection_share(device, 2, "Chat ")
    device.key("4")
    device.wait_words("搜索表情", seconds=5)
    time.sleep(0.5)
    if bounds(device.wait_words("退格")) != backspace:
        raise FlowError("emoji panel moved after selection")
    device.key("4")
    device.wait_words("站点表情", seconds=5)
    time.sleep(0.7)
    device.hold(device.wait_part("Chat 7"))
    device.wait_words("已选 1 条", seconds=8)
    device.tap(device.wait_words("回复", "Reply", seconds=5))
    device.tap(device.wait_words("取消回复", seconds=5))
    composer(device, "输入内容")


def selection_lifecycle(device: Device):
    open_topic(device, SHORT_TOPIC)
    selected_body(device, "Floor 4")
    go_home(device)

    open_topic(device, LONG_TOPIC, LONG_READ)
    row = f"Floor {LONG_READ + 6}"
    original = bounds(device.wait_part(row))[0]
    device.hold(device.wait_part(row))
    device.wait_words("已选 1 条", seconds=8)
    device.swipe(490, 840, 820)
    wait_for("selected row off screen", lambda: device.find_part(row) is None, 5)
    device.key("4")
    composer(device, "输入内容")
    device.swipe(850, 470, 820)
    device.wait_part(row, seconds=5)
    time.sleep(0.7)
    device.shot("returned-row")
    if bounds(device.wait_part(row))[0] != original:
        raise FlowError("row still indented after leaving selection off screen")
    go_home(device)

    device.tap(device.wait_words("消息"))
    device.tap(device.wait_words("聊天"))
    device.tap(device.wait_part("站点反馈"))
    selected_body(device, "Chat 7")
    channel_actions(device)
    device.hold(device.wait_part("Chat 7"))
    slide_out(device, PACKAGE, ("已选 1 条",), ("聊天",))
    device.tap(device.wait_part("站点反馈"))
    device.tap(device.wait_words("站点表情"))
    slide_out(device, PACKAGE, ("搜索表情",), ("聊天",))
    device.tap(device.wait_words("话题"))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    scenario = parser.add_mutually_exclusive_group()
    scenario.add_argument("--selected-body", action="store_true", help="hold a selected message's text")
    scenario.add_argument("--emoji-recovery", action="store_true", help="reopen after a corrupt image response")
    args = parser.parse_args()
    if not os.getenv("ANDROID_SERIAL") or not PACKAGE.endswith(".fixture"):
        parser.error("select an isolated fixture device")
    site = ReaderSite()
    site.start()
    adb("reverse", "--no-rebind", f"tcp:{PORT}", f"tcp:{PORT}")
    try:
        for warm in (False, True):
            output = args.output / ("warm" if warm else "cold")
            output.mkdir(parents=True, exist_ok=True)
            device = Device(output)
            if not warm:
                sign_in(device, site)
                pid = device.pid()
            if args.selected_body:
                selection_lifecycle(device)
                if site.count(rf"POST /chat/{CHANNEL}\.json"):
                    raise FlowError("selecting or replying sent a channel message")
                expected = 0
            elif args.emoji_recovery:
                emoji_recovery(device, site)
                expected = 0
            else:
                topic = SHORT_TOPIC + (10 if warm else 0)
                paging(device, site, warm)
                draft(device, site, topic)
                selection(device, topic + 3)
                selection(device, topic + 4, "end")
                selection(device, topic + 5, "start")
                expected = 4 if warm else 2
            if not pid or device.pid() != pid or len(site.attempts) != expected:
                raise FlowError("process changed or unexpected reply during selection")
            check(observe())
            print(f"{output.name}: passed", flush=True)
    except FlowError:
        device.shot("failed")
        raise
    finally:
        adb("reverse", "--remove", f"tcp:{PORT}", check=False)


if __name__ == "__main__":
    main()
