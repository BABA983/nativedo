"""A small Discourse site for the emulator flows, answering from `fixtures/discourse`.

It listens on the machine that drives the emulator; `adb reverse` makes it reachable from the app at
the same address. No request of a flow ever leaves for linux.do.
"""

from __future__ import annotations

import base64
import html
import json
import re
import socket
import threading
import time
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

FIXTURES = Path(__file__).resolve().parents[2] / "fixtures" / "discourse"
PORT = 18607
BASE = f"http://127.0.0.1:{PORT}"
SHORT_TOPIC = 101
LONG_TOPIC = 102
LONG_FLOORS = 300
LONG_READ = 150
FEED_PAGES = 3
FEED_PAGE_SIZE = 30
CHANNEL = 71
# A client gives up on an answer after ten seconds, so a held reply is let go before that.
HOLD_LIMIT_SECONDS = 9.0


def load(name: str):
    return json.loads((FIXTURES / f"{name}.json").read_text(encoding="utf-8"))


def make_post(topic: int, number: int, text: str, mine: bool) -> dict:
    post = load("own-post") if mine else load("topic-posts")["post_stream"]["posts"][0]
    post.update(
        id=topic * 10000 + number,
        post_number=number,
        topic_id=topic,
        username="baba" if mine else "neo",
        yours=mine,
        can_edit=mine,
        reply_to_post_number=None,
        reply_count=0,
        raw=text,
        cooked=f"<p>{html.escape(text)}</p>",
        avatar_template="",
    )
    return post


def make_chat_message(number: int, text: str, mine: bool) -> dict:
    message = load("chat-messages")["messages"][0 if mine else 1]
    message.update(id=number, message=text, cooked=f"<p>{html.escape(text)}</p>",
                   chat_channel_id=CHANNEL)
    return message


class FakeSite:
    def __init__(self) -> None:
        self.requests: list[str] = []
        self.replies: list[str] = []
        self.edits: list[str] = []
        self.chat_messages = [make_chat_message(9000 + n, f"Chat {n}", mine=False)
                              for n in range(1, 31)]
        self.notifications: list[dict] = []
        self.topics: dict[int, list[dict]] = {}
        self.emoji_recovered = False
        # Seconds the login page stays before it hands over to the app.
        self.login_seconds = 0.0
        # While it is down every connection ends without an answer, as on a lost network.
        self.down = False
        # A held reply stays on its way until the flow lets it land.
        self.hold_replies = False
        self.reply_waiting = threading.Event()
        self.let_reply_go = threading.Event()
        self.reply_answered = threading.Event()
        site = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args) -> None:
                pass

            def handle_any(self) -> None:
                length = int(self.headers.get("Content-Length") or 0)
                try:
                    site.answer(self, self.rfile.read(length).decode("utf-8", "replace"))
                except ConnectionError:
                    print("  the app hung up before the answer", flush=True)

            do_GET = do_POST = do_PUT = do_DELETE = do_HEAD = handle_any

        self._server = ThreadingHTTPServer(("127.0.0.1", PORT), Handler)
        self._server.daemon_threads = True

    def start(self) -> None:
        threading.Thread(target=self._server.serve_forever, daemon=True).start()

    def count(self, pattern: str) -> int:
        """How many requests so far match [pattern] from their first letter on."""
        return sum(1 for line in list(self.requests) if re.match(pattern, line))

    def last_topic(self) -> int | None:
        """The topic asked for last, whichever floor of it."""
        for line in reversed(list(self.requests)):
            asked = re.match(r"GET /t/(\d+)", line)
            if asked:
                return int(asked[1])
        return None

    def floors(self, topic: int) -> list[dict]:
        count = LONG_FLOORS if topic == LONG_TOPIC else 6
        return self.topics.setdefault(topic, [
            make_post(topic, n, f"Floor {n}", mine=n == 1) for n in range(1, count + 1)])

    def notify(self, topic: int, number: int, title: str) -> None:
        """Somebody replied to the reader just now."""
        item = load("notifications")["notifications"][0]
        item.update(id=9500 + len(self.notifications), topic_id=topic, post_number=number,
                    fancy_title=title, created_at=datetime.now(timezone.utc).isoformat(
                        timespec="milliseconds").replace("+00:00", "Z"))
        item["data"]["topic_title"] = title
        self.notifications.insert(0, item)

    # ---------------------------------------------------------------- answers

    def answer(self, request: BaseHTTPRequestHandler, body: str) -> None:
        address = urlsplit(request.path)
        path, query = address.path, parse_qs(address.query)
        form = {name: values[0] for name, values in parse_qs(body).items()}
        self.requests.append(f"{request.command} {request.path}" + (" (down)" if self.down else ""))
        print(time.strftime("%H:%M:%S"), self.requests[-1], flush=True)
        if self.down:
            request.close_connection = True
            request.connection.shutdown(socket.SHUT_RDWR)
            return

        def send(payload, code: int = 200, kind: str = "application/json", cookie: str = "") -> None:
            data = payload if isinstance(payload, bytes) else (
                payload.encode() if isinstance(payload, str) else json.dumps(payload).encode())
            request.send_response(code)
            request.send_header("Content-Type", kind)
            request.send_header("Content-Length", str(len(data)))
            if cookie:
                request.send_header("Set-Cookie", cookie)
            request.end_headers()
            if request.command != "HEAD":
                request.wfile.write(data)

        page = "text/html; charset=utf-8"
        signed_in = '<meta name="current-username" content="baba">'
        name = path.strip("/").removesuffix(".json")
        if path == "/login":
            # The app's own login page signs in here, by the cookie a real sign-in would leave.
            send(
                f"<head>{signed_in}</head><script>setTimeout(()=>location.replace('/'),"
                f"{int(self.login_seconds * 1000)})</script>",
                kind=page,
                cookie="_t=emulator; Path=/; Max-Age=86400; HttpOnly",
            )
        elif path == "/":
            home = (FIXTURES / "home-bootstrap.html").read_text(encoding="utf-8")
            send(home.replace("<head>", f"<head>{signed_in}"), kind=page)
        elif path.startswith("/emoji/probe/"):
            # A successful status alone must not make an image a cache hit on the next open.
            if not self.emoji_recovered and path.endswith("/bad.png"):
                send(b"not a PNG", kind="image/png")
            elif path.endswith("/bad.png"):
                # A separate pink square so a duplicated healthy image cannot pass for recovery.
                send(base64.b64decode(
                    "iVBORw0KGgoAAAANSUhEUgAAACgAAAAoCAIAAAADnC86AAAAMklEQVRYw+3NAQ0AMAgAoPtC"
                    "JradQYzh5qAA0Vlvw19ZxWKxWCwWi8VisVgsFovFR+MB7Y0CAKRJBaoAAAAASUVORK5CYII="), kind="image/png")
            else:
                # 40x40 opaque teal, easy to distinguish from the loading placeholder.
                send(base64.b64decode(
                    "iVBORw0KGgoAAAANSUhEUgAAACgAAAAoCAIAAAADnC86AAAAMElEQVRYw+3NAQ0AAAQAMPQP"
                    "JIZIYtjsL/CM6bhQJ6tYLBaLxWKxWCwWi8VisfhpvPhxAdipFzejAAAAAElFTkSuQmCC"), kind="image/png")
        elif path.startswith("/message-bus/"):
            time.sleep(4)
            send([])
        elif path == "/topics/timings":
            send({"success": True})
        elif path.startswith("/session/current"):
            send({"current_user": {"id": 7, "username": "baba", "name": "Baba", "trust_level": 3,
                                   "avatar_template": ""}})
        elif path.startswith("/session/csrf"):
            send(load("csrf"))
        elif path == "/presence/get":
            send({channel: None for channel in query.get("channels[]", [])})
        elif path == "/posts.json" and request.command == "POST":
            self.take_reply(form, send)
        elif re.match(r"/posts/\d+\.json$", path):
            self.one_post(int(re.findall(r"\d+", path)[0]), request.command, form, send)
        elif re.match(r"/t/\d+", path):
            send(self.topic(path, query))
        elif name == "latest" or name.endswith("/l/latest"):
            send(self.feed(int(query.get("page", ["0"])[0])))
        elif path.startswith("/chat/"):
            self.chat(path, request.command, form, query, send)
        elif name == "notifications":
            known = load("notifications")
            known["notifications"] = self.notifications
            send(known)
        elif path.startswith("/topics/private-messages"):
            send(load("private-messages"))
        elif re.match(r"/u/[^/]+/summary", path):
            send(load("user-summary"))
        elif re.match(r"/u/[^/]+\.json$", path):
            known = load("user-profile-full")
            known["user"].update(username="baba", name="Baba", id=7, avatar_template="")
            send(known)
        elif name == "user_actions":
            send(load("user-actions"))
        elif name in ("categories", "site", "tags"):
            send(load(name))
        else:
            print("  no answer set up for it", flush=True)
            send({"errors": [f"no fixture for {path}"]}, code=404)

    def feed(self, page: int) -> dict:
        """Topics numbered in the order they are listed, so a row's place names its topic."""
        feed = load("latest-topics")
        listed = feed["topic_list"]
        example = listed["topics"][1]
        first = SHORT_TOPIC + page * FEED_PAGE_SIZE
        listed["topics"] = [
            dict(example, id=topic, title=f"Topic {topic}", slug=f"topic-{topic}")
            for topic in range(first, first + FEED_PAGE_SIZE)] if page < FEED_PAGES else []
        if page + 1 < FEED_PAGES:
            listed["more_topics_url"] = f"/latest.json?page={page + 1}"
        else:
            listed.pop("more_topics_url", None)
        return feed

    def topic(self, path: str, query: dict) -> dict:
        numbers = [int(value) for value in re.findall(r"/(\d+)", path)]
        number = numbers[0]
        floors = self.floors(number)
        if path.endswith("/posts.json"):
            wanted = {int(value) for value in query.get("post_ids[]", [])}
            return {"post_stream": {"posts": [p for p in floors if p["id"] in wanted]}}
        start = max(0, numbers[1] - 6) if len(numbers) > 1 else 0
        read = LONG_READ if number == LONG_TOPIC else 1
        topic = load("topic-detail")
        topic.update(
            id=number,
            title=f"Topic {number}",
            posts_count=len(floors),
            highest_post_number=len(floors),
            last_read_post_number=read,
            last_read_post_id=floors[read - 1]["id"],
            post_stream={"stream": [p["id"] for p in floors], "posts": floors[start:start + 20]},
        )
        return topic

    def one_post(self, identity: int, method: str, form: dict, send) -> None:
        topic, number = divmod(identity, 10000)
        post = self.floors(topic)[number - 1]
        if method == "PUT":
            raw = form.get("post[raw]", "")
            self.edits.append(raw)
            post.update(raw=raw, cooked=f"<p>{html.escape(raw)}</p>", version=post["version"] + 1)
            send({"post": post})
        else:
            send(post)

    def take_reply(self, form: dict, send) -> None:
        raw = form.get("raw", "")
        topic = int(form.get("topic_id", SHORT_TOPIC))
        self.replies.append(raw)
        self.reply_waiting.set()
        if self.hold_replies:
            self.let_reply_go.wait(HOLD_LIMIT_SECONDS)
        floors = self.floors(topic)
        post = make_post(topic, len(floors) + 1, raw, mine=True)
        floors.append(post)
        send(post)
        self.reply_answered.set()

    def chat(self, path: str, method: str, form: dict, query: dict, send) -> None:
        if path == f"/chat/{CHANNEL}.json" and method == "POST":
            number = self.chat_messages[-1]["id"] + 1
            self.chat_messages.append(make_chat_message(number, form.get("message", ""), mine=True))
            send({"success": "OK", "message_id": number})
        elif path.endswith("/messages.json"):
            window = load("chat-messages")
            window["messages"] = self.chat_messages
            window["meta"]["target_message_id"] = int(
                query.get("target_message_id", [self.chat_messages[-1]["id"]])[0])
            send(window)
        elif path.endswith("/read.json"):
            send({"success": "OK"})
        elif path == "/chat/api/me/channels.json":
            send(load("chat-my-channels"))
        elif path == "/chat/api/channels.json":
            send(load("chat-channels"))
        elif path == f"/chat/api/channels/{CHANNEL}.json":
            send(load("chat-channel"))
        else:
            print("  no answer set up for it", flush=True)
            send({"errors": [f"no fixture for {path}"]}, code=404)
