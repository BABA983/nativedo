"""python scripts/emulator/post_actions.py OUTPUT on a fresh zh-CN TinyDroid fixture."""

import argparse
import json
import os
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

from device import PACKAGE, Device, FlowError, adb, bounds, wait_for
from fake_site import PORT, SHORT_TOPIC, FakeSite, load
from flows import go_home, open_topic, sign_in, type_into_field
from message_actions import TEXT, message_actions
from telegram_probe import check, observe
from topic_reader import selection

EDIT = SHORT_TOPIC + 2
POLL = EDIT + 1
REPORT = EDIT + 2
REACTION = EDIT + 3
RANKED = EDIT + 5
READBACK = EDIT + 6


class ActionSite(FakeSite):
    def __init__(self):
        super().__init__()
        self.writes = []
        own, other = self.floors(EDIT)[:2]
        own.update(can_edit=False, can_delete=False)
        other.update(can_edit=True, can_delete=True, raw="**original**")
        self.target = other
        for topic, fixture in ((POLL, "post-polls"), (READBACK, "post-polls"), (RANKED, "post-poll-ranked")):
            poll = load(fixture)
            self.floors(topic)[0].update({k: poll[k] for k in ("cooked", "polls", "polls_votes")})
        self.readback_id = self.floors(READBACK)[0]["id"]
        self.floors(SHORT_TOPIC)[1].update(cooked=f"<p><strong>{TEXT}</strong><br>继续往南走，过桥再右转。</p>")
        self.floors(REPORT)[1].update(actions_summary=[
            {"id": i, "can_act": i != 4} for i in (2, 3, 4, 1002, 7)])
        self.floors(REPORT)[2].update(can_boost=True, boosts=[])

    def topic(self, path, query):
        topic = super().topic(path, query)
        if topic.get("id") == EDIT:
            # Only the individual post read includes the Markdown used for conflict detection.
            topic["post_stream"]["posts"] = [dict(post, raw="") for post in topic["post_stream"]["posts"]]
        if topic.get("id") == REACTION:
            topic["valid_reactions"] = ["heart", "tieba_087", "rocket"]
        return topic

    def answer(self, request, body):
        path = urlsplit(request.path).path
        route = f"{request.command} {path}"
        if route == "GET /site.json":
            payload = dict(load("site"), **load("site-report-reasons"))
            code = 200
        elif route == f"GET /posts/{self.readback_id}.json":
            self.requests.append(route)
            payload, code = {}, 503
        elif route == "GET /polls/voters.json":
            self.requests.append(f"GET {request.path}")
            payload, code = ({}, 503) if self.count(route) == 1 else (load("poll-voters"), 200)
        elif request.command == "GET" or path.startswith(("/message-bus/", "/topics/timings", "/presence/")):
            return super().answer(request, body)
        else:
            self.requests.append(route)
            form = parse_qs(body, keep_blank_values=True)
            self.writes.append((route, form, request.headers.get("X-CSRF-Token") == load("csrf")["csrf"]))
            payload, code = self.write(route, form)
        data = b"" if code == 204 else json.dumps(payload).encode()
        request.send_response(code)
        request.send_header("Content-Type", "application/json")
        request.send_header("Content-Length", str(len(data)))
        request.end_headers()
        request.wfile.write(data)

    def write(self, route, form):
        post = self.target
        path = f"/posts/{post['id']}"
        if route in (f"PUT {path}.json", "POST /post_actions.json") and self.requests.count(route) == 1:
            return {"errors": ["拒绝写入"]}, 422
        if route == f"PUT {path}.json":
            post.update(cooked="<p>Server edit</p>", version=3)
            return {"post": post}, 200
        if route == f"DELETE {path}.json":
            post.update(cooked="<p>Deleted floor</p>", deleted_at=post["updated_at"],
                        can_delete=False, can_edit=False, can_recover=True)
            return None, 204
        if route == f"PUT {path}/recover.json":
            post.update(cooked="<p>Recovered floor</p>", deleted_at=None,
                        can_delete=True, can_edit=True, can_recover=False)
            return post, 200
        if route == "PUT /polls/vote":
            if form.get("poll_name") == ["order"]:
                return load("poll-vote-ranked-response"), 200
            if form.get("post_id") == [str(self.readback_id)]:
                return {}, 200
            return load("poll-vote-response"), 200
        if route == "DELETE /polls/vote":
            return {"poll": self.floors(RANKED)[0]["polls"][0]}, 200
        if route == "POST /post_actions.json":
            return dict(self.floors(REPORT)[1], actions_summary=[{"id": 7, "acted": True}]), 200
        if route == f"POST /discourse-boosts/posts/{self.floors(REPORT)[2]['id']}/boosts":
            return dict(id=32, cooked="<p>收藏了</p>", can_delete=True, user=dict(id=7, username="baba")), 200
        if route == "DELETE /discourse-boosts/boosts/32":
            return None, 204
        if route.startswith("PUT /discourse-reactions/"):
            return dict(self.floors(REACTION)[1], reactions=[dict(id="tieba_087", count=1)],
                        current_user_reaction=dict(id="tieba_087"), reaction_users_count=1), 200
        return {}, 404

    def expect(self, route, fields=None):
        wait_for(route, lambda: bool(self.writes), 8)
        if self.writes.pop(0) != (route, fields or {}, True) or self.writes:
            raise FlowError(f"wrong target, form, CSRF or repeated write for {route}")


def menu(device, text, *allowed):
    left, top, right, bottom = bounds(device.wait_part(text, seconds=10))
    device.tap_at(left + (right - left) // 4, top + min(80, (bottom - top) * 2 // 3))
    device.wait_words("复制", seconds=6)
    nodes = device.screen()
    controls = ("编辑", "删除", "恢复", "举报", "Boost", "撤回 Boost", "全部反应")
    if {label for label in controls if device.find(label, nodes=nodes) is not None} != set(allowed):
        raise FlowError(f"wrong site permissions on {text}")
    device.wait_words("选择文本", seconds=3)


def manage(device, site):
    open_topic(device, EDIT)
    device.wait_part("4月5日", seconds=6)
    device.wait_words("输入内容", seconds=6)
    menu(device, "Floor 1")
    device.key("4")
    menu(device, "Floor 2", "编辑", "删除")
    device.tap(device.wait_words("编辑"))
    device.wait_words("**original**", seconds=8)
    device.wait_words("编辑 #2")
    device.key("123")  # Move to the end of the Markdown.
    device.type("xyz")
    device.wait_words("**original**xyz", seconds=5)
    path = f"/posts/{site.target['id']}"
    fields = {"post[raw]": ["**original**xyz"], "post[original_text]": ["**original**"]}
    device.tap(device.wait_words("提交修改"))
    device.wait_words("编辑失败", seconds=8)
    device.tap(device.wait_words("好"))
    device.wait_words("**original**xyz", seconds=5)
    site.expect(f"PUT {path}.json", fields)
    device.shot("refused-edit")
    device.tap(device.wait_words("提交修改"))
    menu(device, "Server edit", "编辑", "删除")
    site.expect(f"PUT {path}.json", fields)
    device.tap(device.wait_words("删除"))
    device.wait_words("删除帖子")
    device.tap(device.wait_words("取消"))
    menu(device, "Server edit", "编辑", "删除")
    if site.writes:
        raise FlowError("cancelling deletion wrote to the site")
    reads = site.requests.count(f"GET {path}.json")
    device.tap(device.wait_words("删除"))
    device.wait_words("删除帖子")
    device.tap(device.wait_words("删除"))
    menu(device, "Deleted floor", "恢复")
    site.expect(f"DELETE {path}.json")
    if site.requests.count(f"GET {path}.json") != reads + 1:
        raise FlowError("expected exactly one readback after deletion")
    device.tap(device.wait_words("恢复"))
    menu(device, "Recovered floor", "编辑", "删除")
    site.expect(f"PUT {path}/recover.json")
    device.key("4")
    go_home(device)


def vote(device, site):
    open_topic(device, POLL)
    device.wait_part("Please vote")
    device.wait_part("Thanks - the winner")
    device.wait_part("1. Frontend work")
    device.tap(device.wait_words("Tool A"))
    device.wait_words("Tool A, 72%", seconds=8)
    device.wait_words("Tool B, 28%", seconds=8)
    post = site.floors(POLL)[0]
    site.expect("PUT /polls/vote", {"post_id": [str(post["id"])], "poll_name": ["frontend"],
                                   "options[]": [post["polls"][0]["options"][0]["id"]]})
    device.shot("voted")
    device.tap(device.wait_words("查看投票（18）"))
    device.tap(device.wait_words("加载失败，点击重试", seconds=8))
    device.wait_part("David", seconds=8)
    reads = [r for r in site.requests if r.startswith("GET /polls/voters.json")]
    if len(reads) != 2 or reads[0] != reads[1] or site.writes:
        raise FlowError("retrying a voters read changed the request or voted again")
    device.key("4")
    go_home(device)

    # A successful write with no poll requires a readback, never another vote.
    open_topic(device, READBACK)
    post = site.floors(READBACK)[0]
    device.tap(device.wait_words("Tool B"))
    device.wait_words("未能刷新投票", seconds=10)
    site.expect("PUT /polls/vote", {"post_id": [str(post["id"])], "poll_name": ["frontend"],
                                   "options[]": [post["polls"][0]["options"][1]["id"]]})
    before = site.count(f"GET /t/{READBACK}")
    device.tap(device.wait_words("重新加载"))
    wait_for("topic reload", lambda: site.count(f"GET /t/{READBACK}") > before, 8)
    device.wait_words("Tool B", seconds=8)
    if site.requests.count(f"GET /posts/{post['id']}.json") != 1 or site.writes:
        raise FlowError("reload repeated the readback or the vote")
    go_home(device)


def rank(device, site):
    open_topic(device, RANKED)
    device.wait_part("排序投票")
    device.tap(device.wait_words("甲方案"))
    device.tap(device.wait_words("乙方案，未选"))
    device.tap(device.wait_words("甲方案，未选"))
    device.wait_words("乙方案，第 1", seconds=5)
    device.wait_words("甲方案，第 2", seconds=5)
    if site.writes:
        raise FlowError("ranking before confirmation sent a vote")
    device.tap(device.wait_words("投票"))
    post = site.floors(RANKED)[0]
    fields = {"post_id": [str(post["id"])], "poll_name": ["order"]}
    options = {}
    for i, rank_value in enumerate((2, 1, 0)):
        options[f"options[{i}][digest]"] = [post["polls"][0]["options"][i]["id"]]
        options[f"options[{i}][rank]"] = [str(rank_value)]
    site.expect("PUT /polls/vote", fields | options)
    device.wait_part("① 乙方案", seconds=8)
    device.tap(device.wait_part("② 甲方案", seconds=8))
    device.wait_words("丙方案，未选", seconds=5)
    device.tap(device.wait_words("撤回投票"))
    site.expect("DELETE /polls/vote", fields)
    device.wait_words("乙方案", seconds=8)
    go_home(device)


def report_and_boost(device, site):
    open_topic(device, REPORT)
    menu(device, "Floor 2", "举报")
    device.tap(device.wait_words("举报"))
    device.wait_words("AIGC未截图", seconds=8)
    reasons = [n.get("text") for n in device.screen() if n.get("text") and n.get("text") != "举报"]
    if reasons != ["Off-Topic", "AIGC未截图", "Something Else"]:
        raise FlowError("report reasons differ from the site's allowed set")
    device.tap(device.wait_words("Something Else"))
    if device.wait_words("举报").get("enabled") != "false":
        raise FlowError("this reason requires a message")
    type_into_field(device, "reason")
    fields = {"id": [str(site.floors(REPORT)[1]["id"])], "post_action_type_id": ["7"], "message": ["reason"]}
    device.tap(device.wait_words("举报"))
    device.wait_part("拒绝写入", seconds=8)
    device.wait_words("reason", seconds=5)
    site.expect("POST /post_actions.json", fields)
    device.tap(device.wait_words("举报"))
    menu(device, "Floor 2")
    site.expect("POST /post_actions.json", fields)
    device.key("4")
    menu(device, "Floor 3", "Boost")
    device.tap(device.wait_words("Boost"))
    type_into_field(device, "nice")
    device.tap(device.wait_words("发送"))
    device.wait_words("baba 的 Boost：收藏了", seconds=8)
    site.expect(f"POST /discourse-boosts/posts/{site.floors(REPORT)[2]['id']}/boosts", {"raw": ["nice"]})
    menu(device, "Floor 3", "撤回 Boost")
    device.tap(device.wait_words("撤回 Boost"))
    site.expect("DELETE /discourse-boosts/boosts/32")
    wait_for("boost removed", lambda: device.find_part("收藏了") is None, 5)
    menu(device, "Floor 3", "Boost")
    device.key("4")
    go_home(device)


def react(device, site):
    open_topic(device, REACTION)
    menu(device, "Floor 2", "全部反应")
    device.wait_words("tieba_087", seconds=5)
    device.shot("rail")
    device.tap(device.wait_words("全部反应"))
    device.wait_words(":tieba_087:", seconds=5)
    choices = {n.get("text") for n in device.screen() if n.get("text", "").startswith(":")}
    if choices != {":heart:", ":tieba_087:", ":rocket:"}:
        raise FlowError("picker did not respect valid_reactions")
    device.tap(device.wait_words(":tieba_087:"))
    post = site.floors(REACTION)[1]
    site.expect(f"PUT /discourse-reactions/posts/{post['id']}/custom-reactions/tieba_087/toggle.json")
    device.wait_part("reacted with tieba_087", seconds=8)
    go_home(device)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    if not os.getenv("ANDROID_SERIAL") or not PACKAGE.endswith(".fixture"):
        parser.error("select an isolated fixture device")
    args.output.mkdir(parents=True, exist_ok=True)
    device = Device(args.output)
    site = ActionSite()
    site.start()
    adb("reverse", "--no-rebind", f"tcp:{PORT}", f"tcp:{PORT}")
    try:
        sign_in(device, site)
        pid = device.pid()
        rank(device, site)
        manage(device, site)
        vote(device, site)
        report_and_boost(device, site)
        react(device, site)
        open_topic(device, SHORT_TOPIC)
        actions = message_actions(device, PACKAGE)
        if not actions["menu"]["reply"]:
            raise FlowError("missing reply on a writable post")
        go_home(device)
        selection(device, REACTION + 1, "end")
        if site.writes or not pid or device.pid() != pid:
            raise FlowError("unexpected write or process restart")
        check(observe())
        print("post actions: passed")
    except FlowError:
        device.shot("failed")
        raise
    finally:
        adb("reverse", "--remove", f"tcp:{PORT}", check=False)


if __name__ == "__main__":
    main()
