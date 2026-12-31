"""Run inbox.py OUTPUT with ANDROID_SERIAL pointing at a clean NativeDo fixture.

main_tabs covers pager gestures, refresh and back. Here an error must not advance a
cursor, a live count must reload the visible inbox, and the site's echo must
replace the pending message without duplicating it.
"""

import argparse
import json
import os
import time
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

from device import PACKAGE, Device, FlowError, adb, bounds, wait_for, words_of
from fake_site import CHANNEL, PORT, SHORT_TOPIC, FakeSite, load, make_chat_message
from flows import send, sign_in, type_into_field
from main_tabs import tab
from telegram_probe import check, observe

# TinyDroid can retain downloaded documents across pm clear. Exercise a cold URL.
FILE = f"/uploads/chat/fixture-report-{time.time_ns()}.pdf"
INBOX = "/topics/private-messages/baba.json"
CHANNELS = "/chat/api/channels.json"
NOTICES = "/notifications.json"


class InboxSite(FakeSite):
    def __init__(self):
        super().__init__()
        self.notify(SHORT_TOPIC, 3, "First reply")
        self.chat_messages[4]["cooked"] = f'<p><a class="attachment" href="{FILE}">fixture-report.pdf</a></p>'
        self.chat_messages[27] = make_chat_message(9028, "Chat 28", mine=True)
        self.chat_event = None
        self.chat_cursor = 50000
        self.pages = {path: [] for path in (NOTICES, INBOX, CHANNELS)}
        self.marks = []
        self.archived = False
        self.letter_read = False
        self.topics[5101] = self.floors(5101)[:3]
        self.reads = []
        self.push = False
        self.echoed = False

    def answer(self, request, body):
        url = urlsplit(request.path)
        path, query = url.path, parse_qs(url.query)

        def reply(payload, status=200):
            self.requests.append(f"{request.command} {request.path}")
            data = payload if isinstance(payload, bytes) else json.dumps(payload).encode()
            request.send_response(status)
            request.send_header("Content-Type", "application/pdf" if path == FILE else "application/json")
            request.send_header("Content-Length", str(len(data)))
            request.end_headers()
            request.wfile.write(data)

        if path.startswith("/message-bus/") and self.push and "/notification/7" in parse_qs(body):
            self.push = False
            event = load("message-bus-poll")[2]
            event.update(message_id=4110, global_id=4111)
            event["data"].update(unread_notifications=9, all_unread_notifications_count=9)
            return reply([event])
        if path.startswith("/message-bus/") and f"/chat/{CHANNEL}" in parse_qs(body):
            event = self.chat_event
            if event:
                self.chat_event = None
            elif not self.echoed and "9031" in self.reads:
                self.echoed = True
                message = dict(self.chat_messages[-1], cooked="<p>Once confirmed</p>")
                event = dict(type="sent", chat_message=message)
            if event:
                self.chat_cursor += 1
                return reply([dict(channel=f"/chat/{CHANNEL}", message_id=self.chat_cursor,
                                   global_id=self.chat_cursor + 1, data=event)])
        if path == FILE:
            return reply(b"%PDF-1.4\n" + b" " * 4096)
        if path == "/notifications/mark-read.json" and request.command == "PUT":
            identity = parse_qs(body).get("id", [None])[0]
            self.marks.append(identity)
            if len(self.marks) == 1:
                return reply({"errors": ["refused"]}, 422)
            for row in self.notifications:
                if identity is None or str(row["id"]) == identity:
                    row["read"] = True
            return reply({"success": "OK"})
        if path == NOTICES:
            result = load("notifications")
            if "before_id" not in query:
                result["notifications"] = self.notifications
                return reply(result)
            expected = parse_qs(urlsplit(result["load_more_notifications"]).query)
            if query != expected:
                return reply({}, 400)
            self.pages[path].append(query)
            if len(self.pages[path]) == 1:
                return reply({}, 503)
            return reply({"notifications": [dict(self.notifications[-1], id=4088, fancy_title="Older reply", read=True)]})
        if request.command == "PUT" and path in ("/t/5101/archive-message.json", "/t/5101/move-to-inbox.json"):
            self.archived = path.endswith("/archive-message.json")
            return reply(b"")
        if path == "/topics/private-messages-archive/baba.json" or (path == INBOX and self.archived):
            page = load("private-messages")
            first, second = page["topic_list"]["topics"]
            rows = [second] if path == INBOX else ([first] if self.archived else [])
            page["topic_list"] = {"topics": rows}
            return reply(page)
        if path == INBOX and query == {"page": ["1"]}:
            self.pages[path].append(query)
            if len(self.pages[path]) == 1:
                return reply({}, 503)
            page = load("private-messages")
            row = dict(page["topic_list"]["topics"][0], id=5132, title="Older letter")
            page["topic_list"] = {"topics": [row]}
            return reply(page)
        if path == "/topics/timings" and parse_qs(body).get("topic_id") == ["5101"] and "timings[3]" in parse_qs(body):
            self.letter_read = True
        if path == "/topics/private-messages-sent/baba.json":
            return reply(load("private-messages-sent"))
        if path == "/topics/private-messages-unread/baba.json":
            page = load("private-messages-unread")
            if self.letter_read:
                page["topic_list"]["topics"] = []
            return reply(page)
        return super().answer(request, body)

    def chat(self, path, method, form, query, send):
        if path == CHANNELS and query.get("offset") == ["25"]:
            self.pages[path].append(query)
            if len(self.pages[path]) == 1:
                return send({}, code=503)
            page = load("chat-channels")
            page["channels"] = [dict(page["channels"][0], id=99, title="Older channel")]
            return send(page)
        if path.endswith("/read.json") and method == "PUT":
            self.reads.append(form.get("message_id"))
        return super().chat(path, method, form, query, send)


def retry_page(device, site, path, first, next_row):
    retry = device.wait_part("加载失败，点击重试", 15)
    device.wait_part(first)
    if len(site.pages[path]) != 1:
        raise FlowError(f"automatic page retry: {path}")
    device.tap(retry)
    device.wait_part(next_row, 15)
    device.wait_part(first)
    attempts = site.pages[path]
    if len(attempts) != 2 or attempts[0] != attempts[1]:
        raise FlowError(f"retry changed the cursor: {path}")


def preview(device, title, action):
    left, top, _, bottom = bounds(device.wait_part(title))
    x, y = str(left + (bottom - top) * 2 // 5), str((top + bottom) // 2)
    adb("shell", "input", "swipe", x, y, x, y, "950")
    device.wait_words(action)
    if device.field() is not None:
        raise FlowError("a preview exposed its composer")


def notifications(device, site):
    tab(device, "消息")
    retry_page(device, site, NOTICES, "First reply", "Older reply")
    site.notify(SHORT_TOPIC, 4, "Live reply")
    site.notify(SHORT_TOPIC, 3, "Card reply")
    site.notify(SHORT_TOPIC, 3, "Menu reply")
    site.push = True
    device.wait_part("Live reply", 20)
    preview(device, "First reply", "打开")
    device.wait_part("打开话题：")
    device.key("4")
    device.wait_part("First reply")
    topic_reads = site.count(r"GET /t/")
    if site.marks or not site.count(rf"GET /t/{SHORT_TOPIC}/3\.json"):
        raise FlowError("preview wrote a read mark or missed the notification floor")
    device.hold(device.wait_part("First reply"))
    device.tap(device.wait_words("多选"))
    device.tap(device.wait_part("Live reply"))
    device.tap(device.wait_words("选中项标为已读"))
    device.wait_part("标记已读失败，已停止", 10)
    if site.marks != ["9500"] or "未读 1" not in words_of(device.wait_part("First reply")):
        raise FlowError("a refused selection changed the row or continued to the next one")
    device.tap(device.wait_words("选中项标为已读"))
    wait_for("both selections to reach the site", lambda: len(site.marks) >= 3, 10)
    wait_for("the two unread badges to clear", lambda: all(
        "未读" not in words_of(device.wait_part(title)) for title in ("First reply", "Live reply")), 10)
    if site.marks != ["9500", "9500", "9501"] or site.count(r"GET /t/") != topic_reads:
        raise FlowError("selection opened a topic, marked everything or changed pick order")
    device.shot("selected-read")
    device.tap(device.wait_part("First reply"))
    device.wait_part("Floor 3")
    if not site.count(rf"GET /t/{SHORT_TOPIC}/3\.json") or len(site.marks) != 3:
        raise FlowError("opening a read reply wrote again or opened another topic")
    device.key("4")
    device.wait_part("First reply")
    for title, via_card in (("Card reply", True), ("Menu reply", False)):
        preview(device, title, "打开")
        card = device.wait_part("打开话题：")
        before = list(site.marks)
        device.tap(card if via_card else device.wait_words("打开"))
        device.wait_part("Floor 3")
        wait_for("notification mark on expansion", lambda: len(site.marks) > len(before), 10)
        device.key("4")
        device.wait_part(title)
    if site.marks != ["9500", "9500", "9501", "9502", "9503"]:
        raise FlowError("card and menu should each mark only the expanded notification once")


def letters(device, site):
    device.tap(device.wait_words("私信"))
    retry_page(device, site, INBOX, "关于构建脚本的私信", "Older letter")
    device.wait_part("未读 2")
    preview(device, "关于构建脚本的私信", "归档")
    device.wait_part("打开话题：")
    device.tap(device.wait_words("复制链接"))
    left, top, right, bottom = bounds(device.wait_part("关于构建脚本的私信"))
    y = str((top + bottom) // 2)
    swipe = ("shell", "input", "swipe", str(right - (bottom - top) // 3), y, str(left + (right - left) // 5), y, "450")
    adb(*swipe)
    device.tap(device.wait_words("撤销", seconds=5))
    time.sleep(6)
    if site.letter_read or site.count(r"PUT /t/5101/(archive-message|move-to-inbox)\.json"):
        raise FlowError("preview marked a letter read or Undo wrote to the site")
    adb(*swipe)
    device.wait_words("撤销", seconds=5)
    wait_for("archive to remove the letter", lambda: site.archived and device.find_part("关于构建脚本的私信") is None, 10)
    device.tap(device.wait_words("更多"))
    device.tap(device.wait_words("归档"))
    device.hold(device.wait_part("关于构建脚本的私信"))
    device.tap(device.wait_words("移回收件箱"))
    device.wait_part("没有归档的私信")
    if site.archived or site.count(r"PUT /t/5101/(archive-message|move-to-inbox)\.json") != 2:
        raise FlowError("archive and restore should each write once")
    device.tap(device.wait_words("更多"))
    device.tap(device.wait_words("已发送"))
    device.wait_part("回复：构建脚本")
    device.tap(device.wait_words("更多"))
    device.tap(device.wait_words("未读"))
    device.tap(device.wait_part("关于构建脚本的私信"))
    device.wait_part("Floor ")
    if site.last_topic() != 5101 or not site.count(r"GET /topics/private-messages-unread/baba\.json\?page=0"):
        raise FlowError("the unread box did not open its own message")
    wait_for("the final floor to be marked read", lambda: site.letter_read, 15)
    device.key("4")
    device.wait_part("还没有私信", 15)


def conversation(device, site):
    device.tap(device.wait_words("聊天"))
    retry_page(device, site, CHANNELS, "站点反馈", "Older channel")
    if bounds(device.wait_part("Carol，"))[1] >= bounds(device.wait_part("站点反馈"))[1]:
        raise FlowError("the direct conversation lost its place above public channels")
    preview(device, "站点反馈", "复制链接")
    card = device.wait_part("打开频道：站点反馈")
    wait_for("preview messages", lambda: site.count(rf"GET /chat/api/channels/{CHANNEL}/messages\.json") > 0, 10)
    if site.reads or device.field() is not None:
        raise FlowError("preview marked the chat read or exposed Send")
    device.tap(card)
    wait_for("composer on promotion", device.field, 10)
    marker = device.wait_words("未读消息")
    if bounds(marker)[3] > bounds(device.wait_part("Chat 3\n"))[1] or "9030" in site.reads:
        raise FlowError("opening at the first unread message marked the unseen tail read")
    # The rich document exposes only its parent bubble in the accessibility tree.
    # Its download circle is on the left, between the two neighbouring messages.
    left, _, right, top = bounds(device.wait_part("Chat 4\n"))
    bottom = bounds(device.wait_part("Chat 6\n"))[1]
    if site.count("GET " + FILE):
        raise FlowError("download started without a tap")
    device.tap_at(left + (right - left) // 4, (top + bottom) // 2)
    wait_for("the attachment request", lambda: site.count("GET " + FILE) == 1, 10)
    channel_selection(device, site)
    device.tap(device.wait_words("到底部"))
    device.wait_part("Chat 30")
    wait_for("read up to the last visible message", lambda: "9030" in site.reads, 10)
    type_into_field(device, "Once")
    send(device)
    device.wait_part("Once confirmed", 15)
    if sum("Once" in words_of(node) for node in device.screen()) != 1:
        raise FlowError("the live echo did not replace the pending message")
    if site.count(rf"POST /chat/{CHANNEL}\.json") != 1 or site.chat_messages[-1]["message"] != "Once":
        raise FlowError("sending repeated or changed the write")
    device.shot("accepted-once")
    channel_deletions(device, site)


def channel_selection(device, site):
    # TinyDroid omits the floating toolbar from accessibility. Selection hides the page-down button.
    def select(number):
        left, top, right, bottom = bounds(device.wait_part(f"Chat {number}\n"))
        device.tap_at(left + (right - left) // 4, (top + bottom) // 2)
        device.tap(device.wait_words("选择文本"))
        wait_for("text selection", lambda: (nodes := device.screen())
                 and device.find_part(f"Chat {number}\n", nodes=nodes) is not None
                 and device.find("到底部", nodes=nodes) is None, 5)

    device.wait_words("到底部")
    select(7)
    site.chat_messages[6] = make_chat_message(9007, "X", mine=False)
    site.chat_event = dict(type="edit", chat_message=site.chat_messages[6])
    wait_for("shortened message", lambda: site.chat_event is None and (nodes := device.screen())
             and device.find_part("Chat 7\n", nodes=nodes) is None, 15)
    device.wait_words("到底部", seconds=15)
    select(6)
    delete_chat(device, site, 8)
    if device.find("到底部") is not None:
        raise FlowError("an unrelated deletion cancelled text selection")
    delete_chat(device, site, 6)
    device.wait_words("到底部", seconds=15)


def delete_chat(device, site, number):
    label = f"Chat {number}\n"
    device.wait_part(label)
    site.chat_messages.remove(next(m for m in site.chat_messages if m["id"] == 9000 + number))
    site.chat_event = dict(type="delete", deleted_id=9000 + number)
    wait_for(f"delete Chat {number}", lambda: site.chat_event is None and (nodes := device.screen())
             and device.find_part(label, nodes=nodes) is None, 15)


def channel_deletions(device, site):
    device.hold(device.wait_part("Chat 26\n"))
    device.wait_words("已选 1 条")
    device.tap(device.wait_part("Chat 27\n"))
    device.wait_words("已选 2 条")
    delete_chat(device, site, 25)
    device.wait_words("已选 2 条")
    delete_chat(device, site, 26)
    device.wait_words("已选 1 条")
    delete_chat(device, site, 27)
    wait_for("composer after the last pick disappears", device.field, 10)

    type_into_field(device, "Draft")
    for cancel in (True, False):
        left, top, right, bottom = bounds(device.wait_part("Chat 28\n"))
        device.tap_at(right - (right - left) // 5, (top + bottom) // 2)
        device.tap(device.wait_words("编辑"))
        device.wait_words("取消编辑")
        if cancel:
            device.tap(device.wait_words("取消编辑"))
        else:
            delete_chat(device, site, 29)
            device.wait_words("取消编辑")
            delete_chat(device, site, 28)
        wait_for("restore the original draft", lambda: (field := device.field()) is not None
                 and field.get("text") == "Draft" and device.find("取消编辑") is None, 10)
    if site.count(rf"POST /chat/{CHANNEL}\.json") != 1 or site.count(r"PUT /chat/.*/messages/"):
        raise FlowError("ending an edit sent a write")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    if not os.getenv("ANDROID_SERIAL") or not PACKAGE.endswith(".fixture"):
        parser.error("select an isolated ANDROID_SERIAL and disable the legacy control")
    args.output.mkdir(parents=True, exist_ok=True)
    device, site = Device(args.output), InboxSite()
    site.start()
    adb("reverse", f"tcp:{PORT}", f"tcp:{PORT}")
    try:
        sign_in(device, site)
        notifications(device, site)
        letters(device, site)
        conversation(device, site)
        check(observe())
    finally:
        adb("reverse", "--remove", f"tcp:{PORT}", check=False)
