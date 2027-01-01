"""Run composing.py OUTPUT on a fresh isolated Chinese fixture with ANDROID_SERIAL set."""

import argparse
import json
import os
import time
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

from device import EDIT_TEXT, PACKAGE, Device, FlowError, adb, bounds, wait_for
from fake_site import BASE, PORT, SHORT_TOPIC, load
from flows import go_home, open_topic, send, sign_in, type_into_field
from main_tabs import tab
from telegram_probe import check, observe
from topic_reader import ReaderSite, composer, draft


class WritingSite(ReaderSite):
    def __init__(self):
        super().__init__()
        self.forms = []
        self.unauthenticated = False

    def answer(self, request, body):
        path = urlsplit(request.path).path
        if path == "/posts.json" and request.command == "POST":
            if (request.headers.get("X-CSRF-Token") != load("csrf")["csrf"] or
                    "_t=emulator" not in request.headers.get("Cookie", "")):
                self.unauthenticated = True
        if path == "/emojis.json":
            payload = {"custom": [{"name": "smile", "url": "/emoji/probe/smile.png"}]}
        elif path in ("/gifs/categories.json", "/gifs/search.json"):
            if "_t=emulator" not in request.headers.get("Cookie", ""):
                self.unauthenticated = True
            payload = load("gif-" + Path(path).stem)
        elif path == "/u/search/users":
            payload = load("mention-users")
        elif path == "/u/alice.json":
            payload = load("user-profile-full")
            payload["user"].update(username="alice", can_send_private_message_to_user=True)
        elif path == "/tags/filter/search.json":
            query = parse_qs(urlsplit(request.path).query)
            payload = load("tag-search")
            if query.get("q") == ["zzzz"]:
                payload["results"] = []
            if query.get("categoryId") != ["4"] or query.get("selected_tag_ids[]") != ["13"]:
                payload.pop("required_tag_group")
        else:
            return super().answer(request, body)
        self.requests.append(f"{request.command} {request.path}")
        data = json.dumps(payload).encode()
        request.send_response(200)
        request.send_header("Content-Type", "application/json")
        request.send_header("Content-Length", str(len(data)))
        request.end_headers()
        request.wfile.write(data)

    def take_reply(self, form, send):
        if "topic_id" in form:
            if self.reject and self.hold_replies:
                self.reply_waiting.set()
                self.let_reply_go.wait(8)
                super().take_reply(form, send)
                self.reply_answered.set()
                return
            return super().take_reply(form, send)
        self.forms.append(form)
        if self.reject:
            send(load("error-422-post"), code=422)
        else:
            send(load("private-message-post" if "target_recipients" in form else "new-topic-post"))


def write(device, hint, value):
    device.tap(device.wait_words(hint, seconds=10))
    device.type(value)
    device.wait_words(value, seconds=10)


def new_post(device, site, private):
    if private:
        tab(device, "消息")
        device.tap(device.wait_words("私信"))
        device.wait_part("关于构建脚本的私信")
    button = "写私信" if private else "发新帖"
    title, body = ("给 @alice 的私信", "Secret") if private else ("Title", "Body")
    device.tap(device.wait_words(button))
    if private:
        write(device, "收件人（用逗号分隔）", "alice")
        device.tap(device.wait_words("下一步"))
        device.wait_words(title)
        write(device, "输入内容", body)
    else:
        left, top, _, bottom = bounds(device.wait_words("标题"))
        body_left, start, _, end = bounds(device.wait_words("输入内容"))
        height = bottom - top
        if left != body_left or not bottom <= start < bottom + height or end - start < 4 * height:
            raise FlowError("new topic body is not a full writing area immediately below its title")
        write(device, "标题", title)
        device.tap(device.wait_words("选择分类"))
        device.tap(device.wait_words("● 运营反馈"))
        device.tap(device.wait_part("选择标签"))
        device.tap(device.wait_words("#docker"))
        device.tap(device.wait_part("搜索标签"))
        device.type("zzzz")
        device.wait_part("没有找到结果")
        device.wait_part("#docker")
        device.tap(device.wait_words("完成"))
        device.tap(device.wait_part("● 运营反馈"))
        device.tap(device.wait_words("● 开发调优"))
        device.wait_part("「开发类型」至少选 1 个")
        device.wait_part("#docker")
        device.tap(device.wait_words("长文编辑器"))
        device.wait_words("完成并返回")
        write(device, "输入内容…", body)
        device.tap(device.wait_words("完成并返回"))
        device.wait_words(title)
        device.tap(device.wait_words(body))
        device.key("123")
        for line in ("Middle", "End"):
            device.key("66")
            device.type(line)
        body = "Body\nMiddle\nEnd"
        device.wait_words(body)
        device.wait_words("Markdown 预览")
        # A second expand target used to sit directly under Send at three lines.
        editors = [n for n in device.screen() if n.get("content-desc") == "长文编辑器"]
        if len(editors) != 1:
            raise FlowError("expected one article button above the new topic")
        device.tap(editors[0])
        device.wait_words("完成并返回")
        device.key("4")
        device.wait_words(title)
        if site.forms:
            raise FlowError("expanding a new topic sent it")
    before = len(site.forms)
    site.reject = True
    send(device)
    device.wait_words("发送失败" if private else "发帖失败", seconds=12)
    device.wait_part("标题过短")
    device.tap(device.wait_words("好"))
    device.wait_words(body)
    device.shot(button + "-refused")
    device.tap(device.wait_words("返回"))
    if private:
        device.wait_words("选择收件人")
        device.wait_words("alice")
        device.tap(device.wait_words("下一步"))
    else:
        device.wait_words("搜索 linux.do")
        device.tap(device.wait_words(button))
    for value in (title, body, "发给 @alice" if private else "● 开发调优"):
        device.wait_words(value, seconds=10)
    expected = {"title": title, "raw": body}
    if private:
        expected.update(archetype="private_message", target_recipients="alice")
    else:
        device.wait_part("「开发类型」至少选 1 个", seconds=10)
        device.wait_part("#docker", seconds=5)
        device.wait_words("添加附件", seconds=5)
        expected.update(category="4")
        expected["tags[][id]"] = "13"
    if site.forms[before:] != [expected]:
        raise FlowError(f"wrong or repeated {button} write")
    site.reject = False
    send(device)
    if private:
        device.wait_part("Floor 1")
        if site.last_topic() != load("private-message-post")["topic_id"]:
            raise FlowError("opened a different private conversation")
    else:
        device.wait_words("搜索 linux.do")
        device.tap(device.wait_words(button))
        for hint in ("标题", "选择分类", "输入内容"):
            device.wait_words(hint, seconds=10)
        go_home(device)
    if site.forms[before:] != [expected, expected]:
        raise FlowError(f"retry changed or duplicated {button}")


def attachments(device):
    open_topic(device, SHORT_TOPIC + 7)
    device.wait_words("按住录音")
    device.tap(device.wait_words("添加附件"))
    for label in ("图库", "文件", "长文", "投票"):
        device.wait_words(label, seconds=10)
    device.key("4")
    composer(device, "输入内容")
    device.tap(device.wait_words("添加附件"))
    device.tap(device.wait_words("投票"))
    write(device, "问一个问题", "Where")
    device.wait_part("投票至少需要两个选项")
    for option in ("Here", "There"):
        field = wait_for("empty poll option", lambda: next((n for n in device.screen()
            if n.get("class") == EDIT_TEXT and n.get("text") == "选项"), None), 10)
        device.tap(field)
        device.type(option)
        device.wait_words(option)
    device.tap(device.wait_words("创建"))
    raw = "[poll type=regular results=always chartType=bar]\n# Where\n* Here\n* There\n[/poll]\n"
    composer(device, raw)
    device.shot("poll")
    go_home(device)
    open_topic(device, SHORT_TOPIC + 7)
    composer(device, raw)
    go_home(device)


def pickers(device, site):
    topic = SHORT_TOPIC + 8
    open_topic(device, topic)
    device.tap(device.wait_words("站点表情"))
    device.tap(device.wait_words(":smile:", seconds=10))
    wait_for("shortcode inserted into the composer", lambda: any(
        n.get("class") == EDIT_TEXT and n.get("text") == ":smile:" for n in device.screen()), 10)
    device.key("4")
    wait_for("Back closes only emoji and keeps the topic", lambda: bool(nodes := device.screen())
             and device.find(f"Topic {topic}", nodes=nodes) is not None
             and device.find("站点表情", nodes=nodes) is not None
             and device.find("退格", "GIF", nodes=nodes) is None, 10)
    composer(device, ":smile:")
    device.shot("emoji-back")
    device.tap(device.wait_words("站点表情"))
    device.tap(device.wait_words("退格"))
    device.wait_words("输入内容")
    if site.count("GET /gifs/"):
        raise FlowError("emoji requested GIFs before opening the GIF tab")
    device.tap(device.wait_words("GIF"))
    device.tap(device.wait_words("Trending", seconds=10))
    device.tap(device.wait_words("Dancing Cat", seconds=10))
    composer(device, f"\n![Dancing Cat|480x270]({BASE}/gifs/dancing-cat.webp)\n")
    searches = [parse_qs(urlsplit(r.split(" ", 1)[1]).query) for r in site.requests
                if r.startswith("GET /gifs/search.json")]
    if searches != [{"q": ["trending"], "pos": ["0"]}]:
        raise FlowError("GIF category did not use the site's search term and initial cursor")
    device.shot("gif")
    go_home(device)


def mentions_and_editor(device, site):
    topic = SHORT_TOPIC + 10
    open_topic(device, topic)
    type_into_field(device, "@or")
    device.wait_words("@team", seconds=10)
    device.tap(device.wait_words("@orchid.hu"))
    composer(device, "@orchid.hu ")
    searches = [parse_qs(urlsplit(r.split(" ", 1)[1]).query) for r in site.requests
                if r.startswith("GET /u/search/users?")]
    if not any(q.get("term") == ["or"] and q.get("topic_id") == [str(topic)]
               and q.get("include_groups") == ["true"] for q in searches):
        raise FlowError("mention search lost the topic or groups")
    device.tap(device.wait_words("富文本"))
    device.wait_words("完成并返回")
    device.tap(device.wait_words("@orchid.hu"))
    device.key("123")  # KEYCODE_MOVE_END
    device.key("62")  # End the mention before typing so Back doesn't dismiss another candidate list.
    device.type("X")
    device.wait_words("@orchid.hu X")
    device.tap(device.wait_words("完成并返回"))
    composer(device, "@orchid.hu X")
    go_home(device)
    open_topic(device, topic)
    composer(device, "@orchid.hu X")
    go_home(device)


def reply_options(device):
    topic = SHORT_TOPIC + 12
    open_topic(device, topic)
    type_into_field(device, "Draft")
    time.sleep(0.7)
    left, top, right, bottom = bounds(device.wait_part("Floor 4"))
    y = str((top + bottom) // 2)
    adb("shell", "input", "swipe", str(left + (right - left) * 2 // 5), y, str(left + 40), y, "350")
    composer(device, "Draft", 4)
    device.tap(device.wait_words("Floor 4"))
    device.wait_words("跳到原消息", seconds=8)
    device.tap(device.wait_words("选段引用", seconds=8))
    device.wait_words("引用选中部分")
    adb("shell", "input", "swipe", "22", "550", "671", "550", "370")
    time.sleep(1)
    device.wait_words("引用选中部分")
    # The preview has its own inset row. The underlying list also contains Floor 4.
    rows = [bounds(n) for n in device.screen() if n.get("text", "").startswith("Floor 4\n")]
    if len(rows) != 1 or rows[0][2] - rows[0][0] != 688:
        raise FlowError("unrecognized selection handle geometry")
    left, _, _, bottom = rows[0]
    adb("shell", "input", "swipe", str(left + 165), str(bottom), str(left + 138), str(bottom), "440")
    time.sleep(1)
    device.shot("reply-selection")
    device.tap(device.wait_words("引用选中部分"))
    quoted = f'Draft\n\n[quote="neo, post:4, topic:{topic}"]\nFloor\n[/quote]\n\n'
    composer(device, quoted, 4)
    device.tap(device.wait_words("Floor 4"))
    device.wait_words("跳到原消息", seconds=8)
    # The strip's close button has the same description as the menu item's text.
    device.tap(next(node for node in device.screen() if node.get("text") == "取消回复"))
    composer(device, quoted)
    go_home(device)


def long_reply_quote(device, site):
    topic = SHORT_TOPIC + 13
    lines = [f"第{i:03}段 ❤️ 中文" for i in range(1, 81)]
    site.floors(topic)[3]["cooked"] = "".join(f"<p>{line}</p>" for line in lines)
    open_topic(device, topic)
    device.wait_part(lines[0])
    time.sleep(0.7)
    left, top, right, bottom = bounds(device.wait_part(lines[0]))
    y = str((top + bottom) // 2)
    adb("shell", "input", "swipe", str(left + (right - left) // 2), y, str(left + 40), y, "410")
    device.wait_words("取消回复")
    time.sleep(0.7)
    _, top, _, bottom = bounds(device.wait_words("取消回复"))
    device.tap_at((left + right) // 2, (top + bottom) // 2)
    device.tap(device.wait_words("选段引用"))
    device.wait_words("引用选中部分")
    time.sleep(0.8)
    device.shot("long-reply-selection")
    device.tap(device.wait_words("引用选中部分"))
    device.wait_part("[/quote]")
    text = device.field().get("text")
    body = text.split("\n")[1:-3]
    if not 2 <= len(body) < len(lines) // 2 or body != lines[-len(body):]:
        raise FlowError("initial quote did not preserve the visible final paragraphs")
    go_home(device)


def late_refusal(device, site):
    topic = SHORT_TOPIC + 11
    open_topic(device, topic)
    type_into_field(device, "Later")
    site.reply_waiting.clear()
    site.reply_answered.clear()
    site.reject = site.hold_replies = True
    send(device)
    wait_for("pending reply", site.reply_waiting.is_set, 5)
    go_home(device)
    if site.reply_answered.is_set():
        raise FlowError("reply already answered before leaving")
    site.let_reply_go.set()
    wait_for("refusal", site.reply_answered.is_set, 5)
    open_topic(device, topic)
    composer(device, "Later")
    go_home(device)
    if site.attempts[2:] != [(str(topic), None, "Later")]:
        raise FlowError("leaving replayed or changed the refused reply")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    if not os.getenv("ANDROID_SERIAL") or not PACKAGE.endswith(".fixture"):
        parser.error("select an isolated fixture device")
    args.output.mkdir(parents=True, exist_ok=True)
    device, site = Device(args.output), WritingSite()
    site.start()
    adb("reverse", "--no-rebind", f"tcp:{PORT}", f"tcp:{PORT}")
    try:
        sign_in(device, site)
        pid = device.pid()
        new_post(device, site, False)
        attachments(device)
        pickers(device, site)
        mentions_and_editor(device, site)
        reply_options(device)
        long_reply_quote(device, site)
        draft(device, site, SHORT_TOPIC)
        late_refusal(device, site)
        new_post(device, site, True)
        if not pid or device.pid() != pid or site.unauthenticated or len(site.forms) != 4 or len(site.attempts) != 3:
            raise FlowError("process changed, missing session/CSRF or unexpected write")
        check(observe())
        print("composing: passed")
    except FlowError:
        device.shot("failed")
        raise
    finally:
        adb("reverse", "--remove", f"tcp:{PORT}", check=False)


if __name__ == "__main__":
    main()
