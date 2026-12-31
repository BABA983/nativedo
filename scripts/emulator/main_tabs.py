"""Exercise all four tabs twice on a freshly installed, isolated fixture APK.

    ANDROID_SERIAL=emulator-5554 python scripts/emulator/main_tabs.py OUT

Start TinyDroid with --net and a WebView browser. Start each cold run with empty
fixture data. The second pass revisits the same pages without clearing their state.
"""

import argparse
import json
import os
import time
from pathlib import Path

from device import PACKAGE, Device, FlowError, adb, bounds, wait_for
from fake_site import BASE, PORT, SHORT_TOPIC, FakeSite
from flows import go_home, sign_in
from telegram_probe import check, observe


class TabSite(FakeSite):
    fail_page = False

    def topic(self, path, query):
        detail = super().topic(path, query)
        if self.fail_page and path == "/t/101.json":
            # Keep all six IDs but only three rows so even a stationary card reaches the edge.
            detail["post_stream"]["posts"] = detail["post_stream"]["posts"][:3]
        return detail

    def answer(self, request, body):
        if self.fail_page and request.path.startswith("/t/101/posts.json?"):
            self.requests.append(f"GET {request.path}")
            request.send_response(500)
            request.send_header("Content-Length", "0")
            request.end_headers()
            return
        # A change of title alone must not pass if the pager still shows the global feed.
        if request.path == "/c/feedback/2/l/latest.json?page=0" and request.command == "GET":
            self.requests.append(f"GET {request.path}")
            feed = self.feed(0)
            row = feed["topic_list"]["topics"][0]
            row.update(id=501, title="Feedback only", slug="feedback-only")
            data = json.dumps(feed).encode()
            request.send_response(200)
            request.send_header("Content-Type", "application/json")
            request.send_header("Content-Length", str(len(data)))
            request.end_headers()
            request.wfile.write(data)
        else:
            super().answer(request, body)


def tab(device, label):
    # Settings also appears in the profile action row. Use the bottommost button.
    button = wait_for(label, lambda: max(
        (n for n in device.screen() if n.get("package") == PACKAGE and n.get("content-desc") == label),
        key=lambda n: bounds(n)[1], default=None), 15)
    device.tap(button)


def swipe_page(row, forward=True):
    left, top, right, bottom = row
    x, y = (right - left) // 6, str((top + bottom) // 2)
    start, end = str(right - x), str(left + x)
    if not forward:
        start, end = end, start
    adb("shell", "input", "swipe", start, y, end, y, "350")


def home(device, site):
    device.wait_part("开发调优")
    swipe_page(bounds(device.wait_part("Topic 101，#ai #llm")))
    device.wait_words("运营反馈")
    row = device.wait_part("Feedback only")
    device.shot("feedback")
    swipe_page(bounds(row), forward=False)
    device.wait_words("NativeDo")
    swipe_page(bounds(device.wait_part("Topic 101，#ai #llm")))
    device.wait_part("Feedback only")
    device.key("4")
    device.wait_words("NativeDo")
    device.wait_part("Topic 101，#ai #llm")
    if site.count(r"GET /latest\.json\?page=0$") != 1:
        raise FlowError("returning to all topics reloaded the feed")


def search_strip(device):
    left, _, right, _ = bounds(device.wait_words("设置"))
    device.tap(device.wait_words("搜索 linux.do"))
    device.wait_words("筛选")
    # The transparent strip used to sit 40dp lower, 10dp from the fixture's bottom edge.
    nodes = wait_for("the search window", lambda: device.screen() or None, 10)
    device.tap_at((left + right) // 2, bounds(nodes[0])[3] - 20)
    time.sleep(0.5)
    nodes = device.screen()
    if device.find("筛选", nodes=nodes) is None or device.find("设置", nodes=nodes) is not None:
        raise FlowError("the hidden tab strip took a search touch or stayed accessible")
    device.key("4")
    device.wait_words("设置")


def avatar_preview(device, site):
    def hold_avatar():
        left, top, _, bottom = bounds(device.wait_part("Topic 101，#ai #llm"))
        x, y = str(left + (bottom - top) * 2 // 5), str((top + bottom) // 2)
        adb("shell", "input", "swipe", x, y, x, y, "950")
        device.wait_words("复制链接")
        return device.wait_part("Floor 3")

    hold_avatar()
    device.tap(device.wait_words("复制链接"))
    device.wait_words("发新帖")
    site.fail_page = True
    card = hold_avatar()
    page = r"GET /t/101/posts\.json\?"
    wait_for("preview page request", lambda: site.count(page), 10)
    device.wait_words("分享")
    if device.find("重试") is not None:
        raise FlowError("paging bulletin covers the preview menu")
    # Outlast both the normal read-report delay and a bulletin shown too early.
    time.sleep(6)
    device.shot("preview")
    if site.count("POST /topics/timings"):
        raise FlowError("preview marked the topic as read")
    device.tap(card)
    wait_for("expanded topic", device.field, 10)
    retry = device.wait_words("重试", seconds=5)
    if site.count(page) != 1:
        raise FlowError("promotion retried the failed page without a tap")
    site.fail_page = False
    device.tap(retry)
    device.wait_part("Floor 6")
    wait_for("reading after promotion", lambda: site.count("POST /topics/timings"), 15)
    if site.count(r"GET /t/101\.json") != 2 or device.find("复制链接") is not None:
        raise FlowError("promotion reloaded the card or left its menu open")
    go_home(device)


def profile(device, site):
    tab(device, "我的")
    device.wait_words("@baba")
    device.wait_words("信任等级: 3")
    if not site.count(r"GET /u/baba\.json$"):
        raise FlowError("profile did not load the signed-in account")
    device.tap(device.wait_words("二维码"))
    device.wait_words(f"个人主页二维码 {BASE}/u/baba")
    device.shot("profile-qr")
    device.key("4")
    device.wait_words("@baba")


def settings(device):
    tab(device, "设置")
    device.wait_part("@baba · 信任等级 3")
    device.wait_words("主题")
    device.tap(device.wait_words("搜索设置"))
    device.wait_words("返回")
    device.type("doh")
    device.wait_words("设置 > 网络")
    swipe_page(bounds(device.wait_words("DoH 服务商")), forward=False)
    device.wait_words("doh")
    device.tap(device.wait_words("DoH 解析"))
    device.wait_words("IP 协议")
    switch = device.wait_words("DoH 解析")
    if switch.get("checkable") != "true" or switch.get("checked") != "false":
        raise FlowError("search should locate DoH without enabling it")
    device.shot("network")
    tab(device, "设置")
    device.wait_words("外观")
    # The 90 dp avatar is a separate overlay on this 320 dpi fixture.
    def has_avatar():
        return any(right - left == bottom - top == 180 and left + right == 720
                   for left, top, right, bottom in map(bounds, device.screen()))

    wait_for("settings avatar", has_avatar, 5)
    device.tap(device.wait_words("搜索设置"))
    device.wait_words("返回")
    device.type("退出")
    device.tap(device.wait_words("退出登录"))
    device.wait_words("浏览器授权登录")
    device.wait_words("退出登录")
    if has_avatar():
        raise FlowError("settings avatar stayed over the sign-out row")
    tab(device, "设置")
    wait_for("avatar back at the top", has_avatar, 5)


def nested_settings(device):
    for query, result, path, page in (
        ("引擎", "搜索引擎", "浏览器设置", "浏览器设置"),
        ("域名", "添加域名例外", "浏览器设置", "浏览器设置"),
        ("地址栏", "地址栏搜索建议", "浏览器设置", "浏览器设置"),
        ("保存浏览", "保存浏览历史", "浏览器设置", "浏览器设置"),
        ("网站信息", "清除网站信息缓存", "浏览器设置", "浏览器设置"),
        ("衬线", "阅读时使用衬线字体", "浏览器设置", "浏览器设置"),
        ("保留", "保留时间", "存储使用", "存储使用"),
        ("上限", "缓存上限", "存储使用", "存储使用"),
        ("文字", "文字大小", "主题", "外观"),
        ("自动夜间", "自动夜间模式", "主题", "外观"),
        ("背景", "聊天背景", "主题", "外观"),
        ("双击", "双击反应", "主题", "外观"),
    ):
        device.tap(device.wait_words("搜索设置"))
        device.wait_words("最近访问")  # The preceding settings flow located sign-out.
        device.type(query)
        device.wait_words("设置 > " + path)
        device.tap(device.wait_words(result))
        device.wait_words(page)
        target = device.wait_words(result)
        expected = {"地址栏": "false", "保存浏览": "true", "衬线": "false"}.get(query)
        if expected and (target.get("checkable") != "true" or target.get("checked") != expected):
            raise FlowError(f"locating {result} changed the default switch")
        device.key("4")
        device.wait_words(query)
        device.wait_words("设置 > " + path)
        device.key("4")
    device.tap(device.wait_words("搜索设置"))
    device.wait_words("最近访问")
    device.wait_words("双击反应")
    device.tap(device.wait_words("清除"))
    device.wait_words("输入关键词搜索设置")
    device.key("4")
    device.wait_words("搜索设置")


def messages(device, site):
    tab(device, "消息")
    # A swipe on the notification itself marks it read instead of changing pages.
    left, _, right, bottom = bounds(device.wait_part("Test reply"))
    nodes = wait_for("the message center", lambda: device.screen() or None, 15)
    for label in ("通知", "私信", "聊天"):
        if device.find(label, nodes=nodes) is None:
            raise FlowError(f"missing message tab: {label}")
    device.hold(device.wait_part("Test reply"))
    device.tap(device.wait_words("多选"))
    device.wait_words("选中项标为已读")
    swipe_page((left, bottom, right, bounds(device.wait_words("我的"))[1]))
    device.wait_part("关于构建脚本的私信")
    if not site.count(r"GET /topics/private-messages/baba\.json\?page=0"):
        raise FlowError("swiping did not open the reader's inbox")
    compose = device.wait_words("写私信")
    if bounds(compose)[3] > bounds(device.wait_words("我的"))[1]:
        raise FlowError("the tab strip covers the compose button")
    device.tap(device.wait_words("聊天"))
    device.wait_part("站点反馈")
    channels = r"GET /chat/api/channels\.json\?.*offset=0\b"
    reads = site.count(channels)
    device.tap(device.wait_words("更多"))
    device.tap(device.wait_words("刷新"))
    wait_for("refresh to reload channels", lambda: site.count(channels) > reads, 15)
    device.tap(device.wait_part("站点反馈"))
    device.wait_part("Chat 3")
    device.key("4")
    device.wait_words("聊天")
    device.wait_part("站点反馈")
    device.shot("channels-after-back")
    device.tap(device.wait_words("通知"))
    device.wait_part("Test reply")
    if device.find("选中项标为已读") is not None or site.count("PUT /notifications/mark-read"):
        raise FlowError("leaving notifications kept the selection or marked it read")
    tab(device, "话题")
    device.wait_part("Topic 101，#ai #llm")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    if not os.getenv("ANDROID_SERIAL") or not PACKAGE.endswith(".fixture"):
        parser.error("select an isolated ANDROID_SERIAL and disable the legacy control")
    args.output.mkdir(parents=True, exist_ok=True)
    device, site = Device(args.output), TabSite()
    site.notify(SHORT_TOPIC, 3, "Test reply")
    site.start()
    adb("reverse", f"tcp:{PORT}", f"tcp:{PORT}")
    try:
        sign_in(device, site)
        search_strip(device)
        avatar_preview(device, site)
        for phase in ("cold", "warm"):
            home(device, site)
            profile(device, site)
            settings(device)
            if phase == "cold":
                nested_settings(device)
            messages(device, site)
            check(observe())
            print(f"{phase} pass complete", flush=True)
    finally:
        adb("reverse", "--remove", f"tcp:{PORT}", check=False)
