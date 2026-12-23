"""A small Discourse site for the emulator flows, answering from `fixtures/discourse`.

It listens on the machine that drives the emulator; `adb reverse` makes it reachable from the app at
the same address. No request of a flow ever leaves for linux.do.
"""

from __future__ import annotations

import html
import json
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

FIXTURES = Path(__file__).resolve().parents[2] / "fixtures" / "discourse"
PORT = 18607
BASE = f"http://127.0.0.1:{PORT}"
TOPIC_ID = 101
FLOORS = 6
# A client gives up on an answer after ten seconds, so a held reply is let go before that.
HOLD_LIMIT_SECONDS = 9.0


def load(name: str):
    return json.loads((FIXTURES / f"{name}.json").read_text(encoding="utf-8"))


def make_post(number: int, text: str, mine: bool) -> dict:
    post = load("own-post") if mine else load("topic-posts")["post_stream"]["posts"][0]
    post.update(
        id=TOPIC_ID * 10000 + number,
        post_number=number,
        topic_id=TOPIC_ID,
        username="baba" if mine else "neo",
        yours=mine,
        reply_to_post_number=None,
        reply_count=0,
        raw=text,
        cooked=f"<p>{html.escape(text)}</p>",
        avatar_template="",
    )
    return post


class FakeSite:
    def __init__(self) -> None:
        self.requests: list[str] = []
        self.replies: list[str] = []
        self.posts = [make_post(n, f"Floor {n}", mine=n == 1) for n in range(1, FLOORS + 1)]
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

    def saw(self, prefix: str) -> bool:
        return any(line.startswith(prefix) for line in list(self.requests))

    def answer(self, request: BaseHTTPRequestHandler, body: str) -> None:
        path = urlsplit(request.path).path
        self.requests.append(f"{request.command} {request.path}")
        print(time.strftime("%H:%M:%S"), request.command, request.path, flush=True)

        def send(payload, code: int = 200, kind: str = "application/json", cookie: str = "") -> None:
            data = payload.encode() if isinstance(payload, str) else json.dumps(payload).encode()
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
        if path == "/login":
            # The app's own login page signs in here, by the cookie a real sign-in would leave.
            # Later than a person could: an app signed in right after its login page opened can stay
            # on an empty screen, which is a failure of its own and not this flow's subject.
            send(
                f"<head>{signed_in}</head><script>setTimeout(()=>location.replace('/'),6000)</script>",
                kind=page,
                cookie="_t=emulator; Path=/; Max-Age=86400; HttpOnly",
            )
        elif path == "/":
            home = (FIXTURES / "home-bootstrap.html").read_text(encoding="utf-8")
            send(home.replace("<head>", f"<head>{signed_in}"), kind=page)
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
        elif path == "/posts.json" and request.command == "POST":
            self.hold_reply(body, send)
        elif path.startswith(f"/t/{TOPIC_ID}"):
            send(self.topic(path, parse_qs(urlsplit(request.path).query)))
        elif path == "/latest.json":
            feed = load("latest-topics")
            feed["topic_list"].pop("more_topics_url", None)
            send(feed)
        elif path.strip("/").removesuffix(".json") in ("categories", "site", "tags", "notifications"):
            send(load(path.strip("/").removesuffix(".json")))
        else:
            print("  no answer set up for it", flush=True)
            send({"errors": [f"no fixture for {path}"]}, code=404)

    def topic(self, path: str, query: dict) -> dict:
        if path.endswith("/posts.json"):
            wanted = {int(value) for value in query.get("post_ids[]", [])}
            return {"post_stream": {"posts": [p for p in self.posts if p["id"] in wanted]}}
        topic = load("topic-detail")
        topic.update(
            id=TOPIC_ID,
            title="Emulator topic",
            posts_count=len(self.posts),
            highest_post_number=len(self.posts),
            last_read_post_number=1,
            last_read_post_id=self.posts[0]["id"],
            post_stream={"stream": [p["id"] for p in self.posts], "posts": self.posts},
        )
        return topic

    def hold_reply(self, body: str, send) -> None:
        """Keeps the reply on its way until the flow lets it land."""
        raw = parse_qs(body).get("raw", [""])[0]
        self.replies.append(raw)
        self.reply_waiting.set()
        self.let_reply_go.wait(HOLD_LIMIT_SECONDS)
        post = make_post(len(self.posts) + 1, raw, mine=True)
        self.posts.append(post)
        send(post)
        self.reply_answered.set()
