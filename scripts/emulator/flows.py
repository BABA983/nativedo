#!/usr/bin/env python3
"""What a reader does every day, on a running emulator against the fake site.

    flows.py FLOW APK OUTPUT_DIR [--expect-crash TEXT | --expect-stop TEXT]

The app must have been built against the fake site's address. With `--expect-crash` the run succeeds
only if the app crashes with TEXT in its stack, with `--expect-stop` only if the flow stops at a step
whose message has TEXT: that is how a build known to be broken proves that a flow can fail at all.
"""

from __future__ import annotations

import argparse
import re
import subprocess
import sys
import time
from pathlib import Path

from device import ACTIVITY, EDIT_TEXT, HOME_KEY, PACKAGE, Device, FlowError, adb, bounds, wait_for
from fake_site import BASE, LONG_FLOORS, LONG_READ, LONG_TOPIC, PORT, SHORT_TOPIC, FakeSite
from telegram_probe import check, observe

# Short, because the emulator's keyboard needs seconds for a key at first and the system drops the
# keys that have waited ten.
TYPED = "Hi"
# The words are upstream's, in English on builds older than the Chinese interface.
SEND = ("发送", "Send")
BACK = ("返回", "Go back", "Back")
# SystemNotifications.JOB_ID
NOTIFICATION_JOB = "20036"


# -------------------------------------------------------------------- steps the flows share

def sign_in(device: Device, site: FakeSite) -> None:
    logins, lists = site.count("GET /login"), site.count("GET /latest")
    adb("shell", "am", "start", "-W", "-n", ACTIVITY)
    wait_for("the login page", lambda: site.count("GET /login") > logins, 180)
    wait_for("the home after the login", lambda: device.find("话题"), 60)
    wait_for("the home list to be asked for", lambda: site.count("GET /latest") > lists, 30)


def open_tab(device: Device, name: str) -> None:
    """One of the four at the bottom; pages have buttons and rows of the same names."""
    device.tap(wait_for(f"the tab {name}", lambda: next(
        (n for n in device.screen() if n.get("package") == PACKAGE
         and n.get("content-desc") == name and bounds(n)[1] > 2000), None), 40))


def open_topic(device: Device, topic: int, floor: int | None = None) -> None:
    device.open_link(f"{BASE}/t/topic/{topic}" + (f"/{floor}" if floor else ""))
    device.wait_part("Floor ")


def at_home(device: Device):
    """The home has a text field too, its search, so the missing back button tells it from a topic."""
    nodes = device.screen()
    return bool(nodes) and device.find("话题", nodes=nodes) is not None \
        and device.find(*BACK, nodes=nodes) is None


def go_home(device: Device) -> None:
    device.tap(device.wait_words(*BACK))
    wait_for("the home after going back", lambda: at_home(device), 30)


def type_into_field(device: Device, text: str = TYPED, whole: str | None = None) -> None:
    device.tap(wait_for("the text field", device.field, 40))
    time.sleep(1)
    device.type(text)
    expected = whole or text

    def typed():
        field = device.field()
        return field is not None and field.get("text") == expected
    wait_for(f"“{expected}” in the field", typed, 60)


def send(device: Device) -> None:
    device.tap_send(device.wait_words(*SEND))


def scroll_down_to(device: Device, last: str) -> None:
    for _ in range(8):
        if device.find_part(last) is not None:
            return
        device.swipe(1900, 700, 400)
        time.sleep(1)
    raise FlowError(f"scrolling down never led to {last}")


def visible_floors(device: Device) -> list[int]:
    """The floors on the screen from top to bottom."""
    shown = [(bounds(node)[1], int(found[1])) for node in device.screen()
             if node.get("package") == PACKAGE
             and (found := re.search(r"^Floor (\d+)$", node.get("text"), re.MULTILINE))]
    return [floor for _, floor in sorted(shown)]


# -------------------------------------------------------------------- the flows

def login(device: Device, site: FakeSite) -> None:
    """Signs in again and again, at once or a moment later, so that some logins are done while their
    page is still sliding in. Each has to lead to the home."""
    for site.login_seconds in (0.3, 0.0, 0.6, 0.0, 0.3, 0.0, 0.6):
        adb("shell", "pm", "clear", PACKAGE)
        sign_in(device, site)
    device.shot("home")


def home(device: Device, site: FakeSite) -> None:
    """Scrolls into the third page, opens a topic, comes back to the same place, and refreshes."""
    for _ in range(40):
        if site.count(r"GET /latest\.json\?page=2"):
            break
        device.swipe(1800, 700, 400)
        time.sleep(0.4)
    else:
        raise FlowError("scrolling never asked for the third page")
    time.sleep(3)
    device.shot("third-page")

    def open_row() -> int:
        before = site.count("GET /t/")
        device.tap_at(560, 1100)
        wait_for("a topic to be asked for", lambda: site.count("GET /t/") > before, 30)
        device.wait_part("Floor ")
        return site.last_topic()

    opened = open_row()
    if opened < SHORT_TOPIC + 20:
        raise FlowError(f"after all that scrolling the row was topic {opened}")
    go_home(device)
    device.shot("back-in-the-list")
    again = open_row()
    if again != opened:
        raise FlowError(f"the list had moved: the same row was topic {opened}, then {again}")
    go_home(device)

    open_tab(device, "话题")
    time.sleep(3)
    first = site.count(r"GET /latest\.json\?page=0")
    device.swipe(700, 1900, 500)
    wait_for("a pull at the top to refresh", lambda: site.count(r"GET /latest\.json\?page=0") > first, 20)
    time.sleep(3)
    device.shot("refreshed")
    top = open_row()
    if top > SHORT_TOPIC + 10:
        raise FlowError(f"the list was not back at its top: the row was topic {top}")


def long_topic(device: Device, site: FakeSite) -> None:
    """Resumes in the middle of 300 floors, reads both ways without a gap, and jumps to the end."""
    open_topic(device, LONG_TOPIC)

    def look(where: str) -> list[int]:
        time.sleep(1.5)
        floors = wait_for(f"floors {where}", lambda: visible_floors(device) or None, 40)
        if floors != list(range(floors[0], floors[0] + len(floors))):
            raise FlowError(f"the floors {where} are not one after another: {floors}")
        return floors

    start = look("on opening")
    device.shot("resumed")
    if not any(abs(floor - LONG_READ) <= 15 for floor in start):
        raise FlowError(f"it should open near floor {LONG_READ}, it shows {start}")
    top = start
    for _ in range(6):
        device.swipe(800, 1900)
        top = look("while reading back")
    if top[0] >= start[0] - 15:
        raise FlowError(f"reading back got only from {start} to {top}")
    device.shot("read-back")
    down = top
    for _ in range(6):
        device.swipe(1900, 800)
        down = look("while reading on")
    if down[0] <= top[0] + 15:
        raise FlowError(f"reading on got only from {top} to {down}")
    device.shot("read-on")

    # The arrow goes to the first unread floor below, one screen after another.
    for _ in range(2):
        arrow = wait_for("the page-down arrow", lambda: next(
            (n for n in device.screen() if n.get("package") == PACKAGE
             and "未读帖子" in n.get("content-desc")), None), 20)
        device.tap(arrow)
        time.sleep(2)
        further = look("after the arrow")
        if further[-1] <= down[-1]:
            raise FlowError(f"the arrow did not lead on: {down}, then {further}")
        down = further
    device.shot("after-the-arrow")

    go_home(device)
    device.open_link(f"{BASE}/t/topic/{LONG_TOPIC}/{LONG_FLOORS}")
    floors = look("at the end")
    device.shot("at-the-end")
    if floors[-1] != LONG_FLOORS:
        raise FlowError(f"a link to the last floor shows {floors}")


def leave_editor(device: Device, site: FakeSite) -> None:
    """Leaves an unfinished edit, finds it again, and sends it."""
    def edit() -> None:
        device.hold(device.wait_part("Floor 1"))
        device.tap(device.wait_words("编辑", "Edit"))

    open_topic(device, SHORT_TOPIC)
    edit()
    wait_for("the post's own text in the field",
             lambda: (f := device.field()) is not None and f.get("text") == "Floor 1", 40)
    type_into_field(device, "x", whole="Floor 1x")
    device.shot("editing")
    go_home(device)
    if site.edits:
        raise FlowError("leaving sent the edit")
    open_topic(device, SHORT_TOPIC)
    edit()
    wait_for("the unsent edit to be back in the field",
             lambda: (f := device.field()) is not None and f.get("text") == "Floor 1x", 40)
    device.shot("edit-is-back")
    device.tap(device.wait_words("提交修改", *SEND))
    wait_for("the edit to reach the site", lambda: site.edits, 20)
    device.wait_part("Floor 1x")
    device.shot("edited")
    if site.edits != ["Floor 1x"]:
        raise FlowError(f"the site should hold one edit, it holds {site.edits}")


def offline(device: Device, site: FakeSite) -> None:
    """Loses the network in a list and in a reply, and goes on where it stopped."""
    site.down = True
    device.tap(device.wait_part("开发调优"))
    failed = device.wait_part("没能读到话题列表", seconds=60)
    device.shot("list-failed")
    site.down = False
    before = site.count("GET /c/")
    device.tap(failed)
    wait_for("the retry to ask again", lambda: site.count("GET /c/") > before, 20)
    wait_for("the failure to go away", lambda: (nodes := device.screen())
             and device.find_part("没能读到话题列表", nodes) is None, 30)
    time.sleep(2)
    device.shot("list-is-there")
    before = site.count("GET /t/")
    device.tap_at(560, 1100)
    wait_for("a row of the loaded list to open", lambda: site.count("GET /t/") > before, 30)
    device.wait_part("Floor ")

    type_into_field(device)
    site.down = True
    send(device)
    wait_for("the send to be tried", lambda: site.count(r"(POST|GET) .*\(down\)"), 20)
    time.sleep(12)
    device.shot("reply-failed")
    device.wait_part("没有收到网站的回应")
    device.tap(device.wait_words("好"))
    wait_for("the unsent reply to stay in the field",
             lambda: (f := device.field()) is not None and f.get("text") == TYPED, 40)
    site.down = False
    send(device)
    wait_for("the reply to reach the site", lambda: site.replies, 30)
    time.sleep(4)
    device.shot("reply-sent")
    if site.replies != [TYPED]:
        raise FlowError(f"the site should hold one reply, it holds {site.replies}")


def theme(device: Device, site: FakeSite) -> None:
    """Switches to dark and back with the other pages already open behind the settings."""
    open_tab(device, "我的")
    wait_for("the profile to be asked for", lambda: site.count(r"GET /u/baba\.json"), 40)
    time.sleep(3)
    open_tab(device, "设置")
    device.tap(device.wait_words("主题"))

    def pick(*names: str) -> None:
        device.tap(device.wait_words(*names))
        time.sleep(4)

    def check(dark: bool, where: str) -> None:
        # The upper left corner of the page, where there is never anything but its background.
        level = device.brightness(12, 300)
        device.shot(f"{where}-{'dark' if dark else 'light'}")
        if (level < 90) != dark:
            raise FlowError(f"{where} should be {'dark' if dark else 'light'}, its brightness is {level}")

    check(False, "themes")
    pick("深色", "Dark")
    check(True, "themes")
    go_home(device)
    for tab in ("我的", "消息", "话题"):
        open_tab(device, tab)
        time.sleep(2)
        check(True, {"我的": "profile", "消息": "messages", "话题": "home"}[tab])
    open_tab(device, "设置")
    device.tap(device.wait_words("主题"))
    pick("经典", "Classic")
    check(False, "themes")
    go_home(device)
    open_tab(device, "话题")
    time.sleep(2)
    check(False, "home")


def chat(device: Device, site: FakeSite) -> None:
    """Reads a channel, sends a message, loses the network on the next one, and sends it again."""
    open_tab(device, "消息")
    device.tap(device.wait_words("聊天"))
    wait_for("the channels to be asked for", lambda: site.count("GET /chat/api/"), 40)
    time.sleep(3)
    device.shot("channels")
    device.tap_at(560, 800)
    # It opens at the first unread message.
    device.wait_part("Chat 3")
    scroll_down_to(device, "Chat 30")
    device.shot("channel")
    before = len(site.chat_messages)

    type_into_field(device)
    send(device)
    wait_for("the message to reach the site", lambda: len(site.chat_messages) == before + 1, 30)
    time.sleep(3)
    device.shot("sent-with-the-keyboard-open")
    nodes = wait_for("the screen after sending", lambda: device.screen() or None, 30)
    covered_from = bounds(device.field(nodes))[1]
    in_sight = any(re.search(rf"^{TYPED}$", n.get("text"), re.MULTILINE) and bounds(n)[3] <= covered_from + 20
                   for n in nodes if n.get("package") == PACKAGE and n.get("class") != EDIT_TEXT)
    type_into_field(device, "Yo")
    site.down = True
    send(device)
    wait_for("the send to be tried", lambda: site.count(r"(POST|GET) .*\(down\)"), 20)
    time.sleep(12)
    site.down = False
    device.shot("message-failed")
    # Builds that took the message back said so in a dialog.
    refused = device.find("好")
    if refused is not None:
        device.tap(refused)

    # A page still closing refuses the next one, and on slow frames that takes seconds. The screen
    # can only be read once it stands still.
    device.tap(device.wait_words(*BACK))
    wait_for("the channels after going back", lambda: at_home(device), 30)
    device.tap_at(560, 800)
    device.wait_part("Chat ")
    scroll_down_to(device, "Chat 30")

    def unsent():
        nodes = device.screen()
        field = device.field(nodes)
        row = next((n for n in nodes if n.get("package") == PACKAGE and n.get("class") != EDIT_TEXT
                    and re.search(r"^Yo$", n.get("text"), re.MULTILINE)), None)
        if row is None or field is None:
            return None
        if bounds(row)[3] > bounds(field)[1]:
            # The list also has rows under the text field, where a tap is the field's.
            device.swipe(1900, 900, 400)
            return None
        return row
    kept = wait_for("the unsent message in its place", unsent, 30)
    device.tap(kept)
    device.tap(device.wait_words("重新发送"))
    wait_for("the message sent again to reach the site",
             lambda: len(site.chat_messages) == before + 2, 30)
    time.sleep(3)
    device.shot("sent-again")
    sent = [message["message"] for message in site.chat_messages[before:]]
    if sent != [TYPED, "Yo"]:
        raise FlowError(f"the site should hold both messages once, it holds {sent}")
    if not in_sight:
        raise FlowError("a message sent with the keyboard open stays hidden behind it")


def notification(device: Device, site: FakeSite) -> None:
    """A reply arrives while the app is gone; its notification opens the topic at that floor."""
    title = "Somebody replied"
    device.key(HOME_KEY)
    time.sleep(3)
    adb("shell", "am", "kill", PACKAGE)
    wait_for("the app's process to be gone", lambda: not device.pid(), 20)
    before = site.count("GET /notifications")
    site.notify(LONG_TOPIC, 200, title)
    adb("shell", "cmd", "jobscheduler", "run", "-f", PACKAGE, NOTIFICATION_JOB, check=False)
    wait_for("the notification check", lambda: site.count("GET /notifications") > before, 40)
    wait_for("the notification in the shade",
             lambda: title in adb("shell", "dumpsys", "notification", "--noredact", check=False), 30)
    adb("shell", "cmd", "statusbar", "expand-notifications")
    row = wait_for("the notification to be shown", lambda: device.find_part(
        title, package="com.android.systemui"), 30)
    device.shot("shade")
    device.tap(row)
    wait_for("the topic to be asked for", lambda: site.last_topic() == LONG_TOPIC, 60)
    floors = wait_for("floor 200", lambda: (
        shown if 200 in (shown := visible_floors(device)) else None), 60, 1)
    device.shot("opened")
    print(f"opened at floors {floors}")
    go_home(device)


def reply_and_leave(device: Device, site: FakeSite) -> None:
    """Leaves a topic while the reply is still on its way; the answer finds no screen any more."""
    site.hold_replies = True
    open_topic(device, SHORT_TOPIC)
    type_into_field(device)
    nodes = wait_for("the send and back buttons", lambda: (
        nodes if (nodes := device.screen()) and device.find(*SEND, nodes=nodes) is not None
        and device.find(*BACK, nodes=nodes) is not None else None), 30)
    device.shot("typed")
    before = device.pid()
    device.tap_send(device.find(*SEND, nodes=nodes))
    wait_for("the reply to reach the site", site.reply_waiting.is_set, 20, 0.02)
    device.tap(device.find(*BACK, nodes=nodes))
    # The reply is only in flight for a few seconds, so the topic has to be gone by then.
    wait_for("the topic to close", lambda: at_home(device), 8, 0)
    if site.reply_answered.is_set():
        raise FlowError("the reply was answered before the topic had closed")
    site.let_reply_go.set()
    wait_for("the reply to be answered", site.reply_answered.is_set, 10)
    time.sleep(5)
    device.shot("after-the-answer")
    if device.crash():
        return
    if device.pid() != before:
        raise FlowError("the app's process went away without a crash")
    if site.replies != [TYPED]:
        raise FlowError(f"the site should hold one reply, it holds {site.replies}")


def emoji_recovery(device: Device, site: FakeSite) -> None:
    """A corrupt 200 must be fetched again; an adjacent valid emoji must stay cached."""
    site.emoji_recovered = False
    prefix = f"/emoji/probe/{time.time_ns()}"
    site.floors(SHORT_TOPIC)[1]["cooked"] = "<p>Emoji test: " + " ".join(
        f"{key}<img class='emoji' alt=':{key}:' src='{BASE}{prefix}/{key}.png' width='20' height='20'>"
        for key in ("bad", "ok")) + "</p>"

    def painted(recovered: bool):
        # Count the actual painted pixels, not just requests or the presence of an emoji span.
        raw = subprocess.check_output(["adb", "exec-out", "screencap"], timeout=30)
        healthy = raw.count(bytes.fromhex("00 d0 b8 ff")) > 100
        repaired = raw.count(bytes.fromhex("e4 2f 9d ff")) > 100
        return healthy and repaired == recovered

    open_topic(device, SHORT_TOPIC)
    device.wait_part("Emoji test:")
    wait_for("the initial failed request", lambda: site.count(f"GET {prefix}/bad.png") > 0, 15)
    wait_for("one decoded emoji", lambda: painted(False), 15)
    device.shot("corrupt-and-valid")
    go_home(device)
    site.emoji_recovered = True
    open_topic(device, SHORT_TOPIC)
    device.wait_part("Emoji test:")
    wait_for("both emoji painted after recovery", lambda: painted(True), 15)
    device.shot("recovered")
    if site.count(f"GET {prefix}/ok.png") != 1:
        raise FlowError("the healthy emoji was fetched again")
    go_home(device)


FLOWS = {
    "emoji-recovery": emoji_recovery,
    "login": login,
    "home": home,
    "long-topic": long_topic,
    "leave-editor": leave_editor,
    "offline": offline,
    "theme": theme,
    "chat": chat,
    "notification": notification,
    "reply-and-leave": reply_and_leave,
}


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("flow", choices=FLOWS)
    parser.add_argument("apk", type=Path)
    parser.add_argument("output", type=Path)
    expected = parser.add_mutually_exclusive_group()
    expected.add_argument("--expect-crash", metavar="TEXT")
    expected.add_argument("--expect-stop", metavar="TEXT")
    parser.add_argument("--login-seconds", type=float, default=0.0,
                        help="how long the login page stays; builds that go blank after a fast "
                             "login need a slow one to get to another flow's subject")
    options = parser.parse_args()
    options.output.mkdir(parents=True, exist_ok=True)

    device, site = Device(options.output), FakeSite()
    site.login_seconds = options.login_seconds
    site.start()
    device.follow_logs()
    # The system stops a recording after three minutes by itself.
    recorder = subprocess.Popen(["adb", "shell", "screenrecord", "--size", "540x1200",
                                 "--bit-rate", "2000000", "/sdcard/flow.mp4"])
    problem = ""
    try:
        adb("reverse", f"tcp:{PORT}", f"tcp:{PORT}")
        adb("install", "-r", "-g", str(options.apk), timeout=600)
        sign_in(device, site)
        FLOWS[options.flow](device, site)
        # Notification delivery deliberately kills and restarts the process. A single
        # observation cannot span that boundary, and the historical control has no probe.
        if PACKAGE.endswith(".fixture") and options.flow != "notification":
            check(observe())
    except (FlowError, subprocess.TimeoutExpired) as error:
        problem = str(error)
    (options.output / "requests.txt").write_text("\n".join(site.requests), encoding="utf-8")
    if not device.alive():
        # Nothing on the device can be asked any more, and every adb call would wait for it.
        recorder.kill()
        print(device.crash())
        print(f"RESULT: the emulator itself is gone. {problem}")
        return 2
    if problem:
        device.shot("stopped-here")
    time.sleep(1)
    crash = device.crash()
    gone = not device.pid()
    adb("shell", "pkill", "-INT", "screenrecord", check=False)
    try:
        recorder.wait(20)
    except subprocess.TimeoutExpired:
        recorder.kill()
    time.sleep(1)
    adb("pull", "/sdcard/flow.mp4", str(options.output / "flow.mp4"), check=False)

    if crash:
        print(crash)
    outcome = "the app crashed" if crash else f"the flow stopped: {problem}" if problem \
        else "the app is no longer running" if gone else "passed"
    if options.expect_crash:
        good = options.expect_crash in crash
    elif options.expect_stop:
        good = not crash and options.expect_stop in problem
    else:
        good = outcome == "passed"
    wanted = options.expect_crash or options.expect_stop
    print(f"RESULT: {outcome}" + (f" ({'as' if good else 'not what was'} expected: {wanted})" if wanted else ""))
    return 0 if good else 1


if __name__ == "__main__":
    sys.exit(main())
