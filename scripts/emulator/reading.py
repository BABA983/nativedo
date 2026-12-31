"""python scripts/emulator/reading.py OUTPUT on a fresh Chinese fixture (ANDROID_SERIAL)."""

import argparse
import json
import os
import subprocess
import threading
import time
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

from device import PACKAGE, Device, FlowError, adb, bounds, wait_for
from fake_site import BASE, LONG_TOPIC, PORT, make_post
from flows import go_home, open_topic, send, sign_in, type_into_field, visible_floors
from telegram_probe import check, observe
from topic_reader import ReaderSite, composer, paging


class ReadingSite(ReaderSite):
    def __init__(self):
        super().__init__()
        self.cursors = []
        self.timings = []
        self.levels = []
        self.present = []
        self.refuse = False
        self.publish = False
        self.history = threading.Event()
        self.release = threading.Event()
        self.floors(105)[1].update(reply_count=4)
        for number in (4, 5, 6):
            self.floors(105)[number - 1].update(reply_to_post_number=2)
        self.floors(107)[0].update(cooked=(
            '<p>Floor 1 Needle <spoiler>Private</spoiler></p>'
            '<p>BEFORE VIDEO</p><video controlslist="nodownload"><source src="/reader/clip.mp4"></video>'
            '<p>AFTER VIDEO</p><p><audio src="/reader/audio.m4a"></audio></p>'
            '<p><iframe src="/reader/embed"></iframe></p>'
            '<details><summary>Fold</summary><video src="/reader/hidden.mp4">Private</video></details>'
            '<audio hidden src="/reader/hidden.m4a">Private</audio>'
            + ''.join(f'<p>Section {i} about reading a long article in the app.</p>' for i in range(22))
            + '<p>Needle end</p>'))
        self.floors(108)[1].update(action_code="closed.enabled", cooked="")
        self.floors(108)[2].update(action_code="split_topic")
        self.floors(108)[3].update(cooked_hidden=True, can_see_hidden_post=True)
        self.floors(108)[4].update(cooked_hidden=True, can_see_hidden_post=False)
        self.floors(110)[3].update(username="baba", name="Baba")
        for topic, end in ((109, 18), (113, 80), (114, 80), (115, 65)):
            self.floors(topic).extend(make_post(topic, n, f"Floor {n}", mine=False) for n in range(7, end + 1))
        self.floors(113)[59].update(reply_to_post_number=2)
        # Two deleted floors after the read mark are absent from the stream.
        del self.floors(115)[55:57]

    def topic(self, path, query):
        result = super().topic(path, query)
        if result.get("id") == 110 and query.get("username_filters") == ["baba"]:
            posts = [p for p in self.floors(110) if p["username"] == "baba"]
            result["post_stream"] = {"posts": posts, "stream": [p["id"] for p in posts]}
        if result.get("id") in (111, 112):
            result["suggested_topics"] = [{"id": n, "title": f"Topic {n}"}
                                          for n in (result["id"], 0, 117, 118)]
        if result.get("id") == 115:
            result.update(last_read_post_number=50, last_read_post_id=1150050, highest_post_number=65)
        return result

    def answer(self, request, body):
        address = urlsplit(request.path)
        path, query = address.path, parse_qs(address.query)
        form = parse_qs(body)

        def respond(payload, status=200):
            self.requests.append(f"{request.command} {request.path}")
            data = json.dumps(payload).encode()
            request.send_response(status)
            request.send_header("Content-Type", "application/json")
            request.send_header("Content-Length", str(len(data)))
            request.end_headers()
            request.wfile.write(data)

        if path in ("/reader/clip.mp4", "/reader/audio.m4a"):
            self.requests.append(f"{request.command} {path}")
            samples = Path(__file__).resolve().parents[2] / "apps/android/nativedo/src"
            video = path.endswith(".mp4")
            data = (samples / ("androidTest/assets/trim.mp4" if video else "test/resources/voice-editor/voice-alpha.m4a")).read_bytes()
            request.send_response(200)
            request.send_header("Content-Type", "video/mp4" if video else "audio/mp4")
            request.send_header("Content-Length", str(len(data)))
            request.end_headers()
            if request.command != "HEAD":
                request.wfile.write(data)
            return
        if path == "/session/current.json":
            return respond({"current_user": {"id": 7, "username": "baba", "name": "Baba", "trust_level": 3,
                                             "avatar_template": "", "user_option": {"hide_presence": False}}})
        if path == "/t/114/posts.json" and "1140039" in query.get("post_ids[]", []):
            self.history.set()
            if not self.release.wait(9):
                return respond({}, 500)
        if path == "/posts/by_number/113/2.json":
            return respond(self.floors(113)[1])
        if path == "/posts/1050002/replies":
            cursor = int(query["after"][0])
            self.cursors.append(cursor)
            if len(self.cursors) == 1:
                return respond({}, 500)
            # Ignore a non-child, advance by greatest floor, deduplicate the overlap,
            # then stop on an empty answer even though the site's count is larger.
            numbers = {1: [5, 4, 3], 5: [5, 6], 6: []}[cursor]
            posts = [self.floors(105)[n - 1] for n in numbers]
            if cursor == 1:
                posts[-1] = dict(posts[-1], reply_to_post_number=1)
            return respond(posts)
        if path == "/topics/timings":
            self.timings.append((form, bool(request.headers.get("X-CSRF-Token"))))
        if path == "/t/110/notifications.json":
            self.levels.append(form)
            return respond({"errors": ["拒绝"]}, 422) if len(self.levels) == 1 else respond({"success": True})
        if path == "/presence/get" and "/discourse-presence/reply/109" in query.get("channels[]", []):
            return respond({"/discourse-presence/reply/109": {"count": 2, "last_message_id": 10,
                            "users": [{"id": 7, "username": "baba"}, {"id": 8, "username": "alice"}]}})
        if path == "/presence/update":
            channels = form.get("present_channels[]", [])
            self.present.extend(channels)
            return respond({channel: True for channel in channels})
        if path == "/t/106.json" and self.refuse:
            return respond({"errors": ["无权阅读"]}, 403)
        if path.startswith("/message-bus/") and self.publish and form.get("/topic/109") == ["9100"]:
            self.publish = False
            post = make_post(109, 19, "Floor 19", mine=False)
            self.floors(109).append(post)
            return respond([{"global_id": 9101, "message_id": 9101, "channel": "/topic/109",
                             "data": {"type": "created", "id": post["id"], "post_number": 19, "username": "neo"}}])
        super().answer(request, body)


def unread(d, site):
    open_topic(d, 115, 3)
    arrow = "还有 13 条未读帖子，点按查看"
    d.wait_words(arrow, seconds=10)
    d.swipe(830, 490, 600)
    d.swipe(490, 830, 600)
    d.tap(d.wait_words(arrow, seconds=8))
    wait_for("first unread after the server's high water mark", lambda: 51 in visible_floors(d), 10)
    if site.count(r"GET /t/115/51\.json") != 1:
        raise FlowError("the unread arrow must open floor 51 once")
    go_home(d)


def anchor(d, site):
    # The explicit window begins at 40. Let the swipe settle before releasing 20..39.
    open_topic(d, 114, 45)
    d.wait_part("Floor 45")
    if not site.history.is_set():
        d.swipe(430, 1000, 700)
    wait_for("the page immediately before floor 40", site.history.is_set, 6)
    time.sleep(0.8)
    top = bounds(d.wait_part("Floor 45", seconds=3))[1]
    site.release.set()
    wait_for("the previous page response", lambda: site.count("GET /t/114/posts.json") > 0, 5)
    time.sleep(0.8)
    if bounds(d.wait_part("Floor 45", seconds=3))[1] != top:
        raise FlowError("prepending history displaced floor 45")
    d.swipe(390, 1060, 550)
    wait_for("the prepended floors on screen", lambda: 39 in visible_floors(d), 8)
    go_home(d)


def quote(d, site):
    open_topic(d, 113, 60)
    d.tap(d.wait_words("回复, Alice, Floor 2", seconds=10))
    wait_for("the referenced floor, not its post id", lambda: 2 in visible_floors(d), 10)
    if site.count(r"GET /posts/by_number/113/2\.json") != 1 or not site.count(r"GET /t/113/2\.json"):
        raise FlowError("missing quote preview or target window")
    d.tap(d.wait_words("回到刚才的 #60", seconds=10))
    wait_for("return to the quoting post", lambda: 60 in visible_floors(d), 10)
    go_home(d)


def discussion(d, site):
    open_topic(d, 105)
    d.wait_words("回复, Alice, Floor 2")
    type_into_field(d, "TopicDraft")
    d.tap(d.wait_words("4 条回复"))
    d.wait_words("回复 #2 · 4 回复")
    d.tap(d.wait_part("点击重试", seconds=10))
    for remaining in (2, 1):
        d.tap(d.wait_words(f"还有 {remaining} 条回复，点按加载更多", seconds=8))
    wait_for("the end of the thread", lambda: len(site.cursors) >= 4, 8)
    d.wait_part("Floor 6")
    if sorted(visible_floors(d)) != [2, 4, 5, 6] or site.cursors != [1, 1, 5, 6]:
        raise FlowError("wrong direct children, duplicates or cursor")
    d.shot("discussion")
    composer(d, "输入内容")
    type_into_field(d, "ThreadDraft")
    send(d)
    d.wait_words("回复失败", seconds=10)
    d.tap(d.wait_words("好"))
    composer(d, "ThreadDraft")
    d.tap(d.wait_words("返回"))
    composer(d, "TopicDraft")
    d.tap(d.wait_words("4 条回复"))
    composer(d, "ThreadDraft")
    if site.attempts != [("105", "2", "ThreadDraft")]:
        raise FlowError("the refused reply lost its root or was replayed")
    d.tap(d.wait_words("返回"))
    composer(d, "TopicDraft")
    go_home(d)


def article(d, site):
    open_topic(d, 107)
    d.tap(d.wait_words("更多"))
    d.tap(d.wait_words("阅读模式"))
    d.wait_words("Floor 1 Needle ［隐藏内容］")
    labels = ("BEFORE VIDEO", "［播放视频］", "AFTER VIDEO", "［播放音频］", "［回原帖查看嵌入内容］")
    tops = [bounds(d.wait_words(label))[1] for label in labels]
    if tops != sorted(set(tops)):
        raise FlowError("reader lost the media's position between paragraphs")
    if d.find_part("Private") is not None or d.find_part("/reader/") is not None or site.count("(GET|HEAD) /reader/"):
        raise FlowError("reader exposed hidden content, a stream address or requested media before a tap")
    d.shot("reader-media")
    before = site.count("GET /t/")
    for label, path in (("［播放音频］", "audio.m4a"), ("［播放视频］", "clip.mp4")):
        left, top, right, bottom = bounds(d.wait_words(label))
        # The accessibility node covers the paragraph, but only the text is a link.
        d.tap_at(left + (right - left) // 6, (top + bottom) // 2)
        wait_for(label, lambda: site.count(f"GET /reader/{path}"), 12)
        if path.endswith(".m4a"):
            d.tap(d.wait_words("关闭"))
        else:
            # A black viewer can still advance its clock. trim.mp4 fills the frame with blue.
            def blue_frame():
                raw = subprocess.check_output(["adb", "exec-out", "screencap"], timeout=30)
                return sum(raw.count(bytes((0, 0, b, 255))) for b in range(250, 256)) > 20000

            wait_for("visible video frame", blue_frame, 6)
            d.shot("reader-video")
            d.key("BACK")
        if bounds(d.wait_words(label))[1] != top or site.count("(GET|HEAD) /reader/(hidden|embed)"):
            raise FlowError("player changed the reading position or requested concealed media")
    d.tap(d.wait_words("目录"))
    d.tap(d.wait_words("回到开头"))
    d.tap(d.wait_words("更多选项"))
    d.wait_words("用其他应用打开…")
    d.wait_words("分享")
    d.shot("reader-menu")
    d.tap(d.wait_words("设置"))
    d.wait_words("字号")
    # SharedConfig starts at 16 on phones and 18 on tablets.
    initial = d.wait_words("字号 16", "字号 18").get("text")
    larger = "字号 18" if initial == "字号 16" else "字号 20"
    d.tap(d.wait_words("衬线字体"))
    d.tap(d.wait_words("放大字号"))
    d.wait_words(larger)
    d.key("BACK")
    d.wait_words("更多选项")
    d.wait_words(larger)
    d.tap(d.wait_words("缩小字号"))
    d.wait_words(initial)
    d.tap(d.wait_words("更多选项"))
    d.tap(d.wait_words("搜索"))
    wait_for("article search field", d.field, 8)
    d.type("Needle")
    d.wait_words("1 / 2 个结果", seconds=8)
    d.tap(d.wait_words("下一个"))
    d.wait_words("Needle end")
    d.tap(d.wait_words("放大字号"))
    d.wait_words(larger)
    d.wait_words("2 / 2 个结果")
    d.wait_words("Needle end")
    d.shot("find-after-reflow")
    d.tap(d.wait_words("返回"))
    d.wait_words("更多选项")
    d.wait_words("Needle end")
    d.tap(d.wait_words("更多选项"))
    d.tap(d.wait_words("搜索"))
    wait_for("article search field", d.field, 8)
    d.type("Section")
    d.wait_words("1 / 22 个结果")
    # This paragraph wraps. Hold the highlighted word, not the gap between lines.
    left, top, right, bottom = bounds(d.wait_part("Section 0 about"))
    x, y = str(left + (right - left) // 12), str(top + (bottom - top) // 4)
    adb("shell", "input", "swipe", x, y, x, y, "900")
    d.wait_words("更多选项", seconds=8)
    d.key("BACK")
    d.wait_words("回复")
    if site.count("GET /t/") != before or site.count("GET /search"):
        raise FlowError("local find opened a remote page")
    d.tap(d.wait_words("回复"))
    d.wait_words("取消回复")
    d.wait_part("Floor 1 Needle")
    type_into_field(d, "DraftPreview")
    d.tap(d.wait_words("Markdown 预览"))
    d.wait_words("继续编辑")
    d.wait_words(larger)
    d.wait_words("DraftPreview")
    if d.find("更多选项", "在文章中查找", "收藏", "查看回复") is not None:
        raise FlowError("preview exposed published article actions")
    d.tap(d.wait_words("继续编辑"))
    d.wait_words("取消回复")
    d.tap(d.wait_words("取消回复"))
    composer(d, "DraftPreview")
    go_home(d)


def filters(d, site):
    d.tap(d.wait_part("开发调优"))
    wait_for("category feed", lambda: site.count(r"GET /c/develop/4/l/latest.json") > 0, 10)
    d.tap(d.wait_words("标签筛选"))
    d.tap(d.wait_words("#docker"))
    wait_for("combined feed", lambda: site.count(r"GET /tags/c/develop/4/docker/13/l/latest.json") > 0, 10)
    d.tap(d.wait_words("标签筛选，已选 #docker"))
    d.tap(d.wait_words("清除"))
    wait_for("category without tag", lambda: site.count(r"GET /c/develop/4/l/latest.json") >= 2, 10)
    d.tap(d.wait_words("全部"))
    d.tap(d.wait_part("Topic 101，"))
    d.wait_words("Topic 101")
    d.wait_words("开发调优 · 5 回复")
    go_home(d)
    open_topic(d, 110)
    for attempt in (1, 2):
        d.tap(d.wait_words("更多"))
        d.tap(d.wait_words("通知级别 · 跟踪"))
        d.tap(d.wait_words("关注"))
        wait_for("notification write", lambda: len(site.levels) >= attempt, 8)
        d.wait_part("设置失败" if attempt == 1 else "通知级别 · 关注", seconds=8)
    d.tap(d.wait_words("更多"))
    d.wait_words("通知级别 · 关注")
    if site.levels != [{"notification_level": ["3"]}] * 2:
        raise FlowError("wrong or repeated notification level")
    d.tap(d.wait_words("只看楼主"))
    wait_for("only the author's floors", lambda: visible_floors(d) == [1, 4], 10)
    d.tap(d.wait_words("更多"))
    d.tap(d.wait_words("显示全部"))
    wait_for("unfiltered stream", lambda: visible_floors(d) == list(range(1, 7)), 10)
    go_home(d)


def offline(d, site):
    open_topic(d, 106)
    go_home(d)
    site.down = True
    open_topic(d, 106)
    d.wait_part("离线")
    site.down = False
    type_into_field(d, "OfflineDraft")
    send(d)
    d.wait_part("离线内容", seconds=8)
    composer(d, "OfflineDraft")
    go_home(d)
    site.refuse = True
    d.open_link(f"{BASE}/t/topic/106")
    d.wait_part("重试", seconds=12)
    if visible_floors(d) or any(topic == "106" for topic, _, _ in site.attempts):
        raise FlowError("refused read exposed cache or cached permissions authorized a write")
    site.refuse = False
    d.tap(d.wait_part("重试"))
    d.wait_part("Floor 1")
    composer(d, "OfflineDraft")
    go_home(d)


def records(d, site):
    open_topic(d, 108)
    d.wait_part("Alice 关闭了话题")
    d.wait_part("Alice 拆分了话题")
    d.wait_part("Floor 3")
    links = [n for n in d.screen() if "查看隐藏内容" in n.get("text")]
    if len(links) != 1 or "Floor 4" not in links[0].get("text"):
        raise FlowError("hidden post permissions were ignored")
    wait_for("read receipts for action records", lambda: any(
        csrf and form.get("topic_id") == ["108"] and {"timings[2]", "timings[3]"} <= form.keys()
        for form, csrf in site.timings), 8)
    go_home(d)


def live(d, site):
    open_topic(d, 109, 18)
    d.wait_part("正在回复：alice", seconds=10)
    wait_for("the old end", lambda: visible_floors(d)[-1:] == [18], 10)
    site.publish = True
    d.tap(d.wait_part("1 条新回复", seconds=16))
    d.wait_part("Floor 19", seconds=10)
    type_into_field(d, "Typing")
    wait_for("reply presence", lambda: "/discourse-presence/reply/109" in site.present, 10)
    go_home(d)


def pull(d, site):
    open_topic(d, 111)
    type_into_field(d, "Keep")
    d.swipe(990, 260, 550)
    time.sleep(1)
    composer(d, "Keep")
    go_home(d)
    open_topic(d, 112)
    d.swipe(920, 890, 400)
    time.sleep(1)
    if site.last_topic() != 112 or site.count("GET /t/117"):
        raise FlowError("draft or short pull navigated")
    d.swipe(990, 260, 550)
    d.wait_words("Topic 117", seconds=10)
    if site.count(r"GET /t/117\.json") != 1 or site.count("GET /t/118"):
        raise FlowError("pull did not open exactly the first valid suggestion")
    go_home(d)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    if not os.getenv("ANDROID_SERIAL") or not PACKAGE.endswith(".fixture"):
        parser.error("select an isolated fixture device")
    args.output.mkdir(parents=True, exist_ok=True)
    device = Device(args.output)
    site = ReadingSite()
    site.start()
    adb("reverse", "--no-rebind", f"tcp:{PORT}", f"tcp:{PORT}")
    try:
        sign_in(device, site)
        for flow in (discussion, quote, anchor, unread, article, filters, records, live, offline, pull):
            flow(device, site)
            print(f"{flow.__name__}: passed", flush=True)
        paging(device, site, warm=False)
        if not any(form.get("topic_id") == [str(LONG_TOPIC)] and int(form.get("topic_time", [0])[0]) > 0
                   and "timings[165]" in form and csrf for form, csrf in site.timings):
            raise FlowError("the forward page did not reach the timing report")
        check(observe())
        print("reading: passed", flush=True)
    except FlowError:
        device.shot("failed")
        raise
    finally:
        adb("reverse", "--remove", f"tcp:{PORT}", check=False)


if __name__ == "__main__":
    main()
