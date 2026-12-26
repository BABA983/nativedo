from __future__ import annotations

import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import nativedo_lint as lint  # noqa: E402


class NativeDoLintTest(unittest.TestCase):
    """Each rule against the mistake it exists for, beside the nearest legitimate code."""

    def setUp(self) -> None:
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.write(lint.ENDPOINTS, "- `GET /t/{id}/{postNumber}.json` - a window\n")
        self.write(lint.API_SERVICE, '@GET("t/{topicId}/{floor}.json")\n')

    def write(self, rel: str, text: str) -> None:
        path = self.root / rel
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")

    def product(self, rel: str, text: str) -> None:
        self.write(f"{lint.PRODUCT}/{rel}", text)

    def assert_problem(self, fragment: str) -> None:
        problems = lint.check(self.root)
        self.assertEqual(1, len(problems), problems)
        self.assertIn(fragment, problems[0])

    def assert_clean(self) -> None:
        self.assertEqual([], lint.check(self.root))

    def test_telegram_types_stay_out_of_transport(self) -> None:
        self.product("topic/Rows.kt", "import org.telegram.tgnet.TLRPC\n")
        self.product("core/model/Post.kt", "/* like org.telegram.X */ val a = 1 // org.telegram.Y\n")
        self.assert_clean()
        self.product("feature/topic/data/Repo.kt", "package x\nval m: org.telegram.tgnet.TLRPC.Message\n")
        self.assert_problem("data/Repo.kt:2: core/ and feature/")

    def test_a_url_does_not_hide_the_code_after_it(self) -> None:
        self.product("core/A.kt", 'val u = "https://linux.do"; val t = org.telegram.ui.X()\n')
        self.assert_problem("core/A.kt:1")

    def test_product_code_outside_our_package(self) -> None:
        self.write(f"{lint.MAIN}/org/telegram/ui/Shim.java", "package org.telegram.ui;\n")
        self.assert_problem("product code belongs under")

    def test_telegram_services_stay_off(self) -> None:
        self.product("topic/A.java", "import org.telegram.tgnet.ConnectionsManager;\n")
        self.assert_clean()
        self.product("topic/B.java", "ConnectionsManager.getInstance(0).sendRequest(r, null);\n")
        self.assert_problem("Telegram's network stack")

    def test_only_the_shared_jar_writes_cookies(self) -> None:
        self.product("core/session/SharedCookieJar.kt", "manager.setCookie(url, value)\n")
        self.product("auth/Reader.kt", "CookieManager.getInstance().getCookie(url)\n")
        self.assert_clean()
        self.product("auth/Writer.kt", "CookieManager.getInstance().setCookie(url, value)\n")
        self.assert_problem("only SharedCookieJar writes cookies")

    def test_toast(self) -> None:
        self.product("topic/A.java", "Toast.makeText(context, text, 0).show();\n")
        self.assert_problem("Bulletin")

    def test_ported_code_carries_its_licence(self) -> None:
        self.product("topic/Ours.java", "/** Uses upstream's cell. */\n")
        self.product("topic/Ported.java", f"// {lint.SPDX}\n/** Ported from upstream's {{@code X}}. */\n")
        self.assert_clean()
        self.product("topic/Bare.java", "/** The row, ported from upstream's {@code X}. */\n")
        self.assert_problem("Bare.java:1: ported Telegram code")

    def test_an_undocumented_route(self) -> None:
        self.assert_clean()
        self.write(lint.API_SERVICE, '@GET("t/{topicId}/{floor}")\n')
        self.assert_clean()
        # A prefix of a documented route is still a different route.
        self.write(lint.API_SERVICE, '@GET("t/{topicId}")\n')
        self.assert_problem("t/{topicId} is not in")

    def test_a_documented_route_with_another_verb(self) -> None:
        self.write(lint.API_SERVICE, '@PUT("t/{topicId}/{floor}.json") fun a(@Header("X-CSRF-Token") t: String)\n')
        self.assert_problem("PUT t/{topicId}/{floor}.json is not in")

    def test_an_undocumented_delete_with_a_body(self) -> None:
        self.write(
            lint.API_SERVICE,
            '@HTTP(method = "DELETE", path = "polls/vote", hasBody = true) fun a(@Header("X-CSRF-Token") t: String)\n',
        )
        self.assert_problem("polls/vote is not in")

    def test_a_write_without_the_token(self) -> None:
        self.write(lint.ENDPOINTS, "- `POST /a` `DELETE /b` `GET /c`\n")
        post, delete, get = '@POST("a")\nfun a(%s)\n', '@HTTP(method = "DELETE", path = "b")\nfun b(%s)\n', '@GET("c")\nfun c()\n'
        token = '@Header("X-CSRF-Token") t: String'
        self.write(lint.API_SERVICE, post % token + get + delete % token)
        self.assert_clean()
        # The next route's token is not this one's.
        self.write(lint.API_SERVICE, post % "" + delete % token)
        self.assert_problem("POST a takes no X-CSRF-Token")
        self.write(lint.API_SERVICE, post % token + delete % "")
        self.assert_problem("DELETE b takes no X-CSRF-Token")

    def test_fixtures_hold_no_real_address(self) -> None:
        self.write("fixtures/discourse/a.json", '{"ip": "203.0.113.9", "email": "user@example.com", "ua": "Chrome/126.0.0.0"}')
        self.assert_clean()
        self.write("fixtures/discourse/a.json", '{"ip": "8.8.4.4"}')
        self.assert_problem("a.json:1: fixtures are synthetic")
        self.write("fixtures/discourse/a.json", '{"email": "reader@linux.do"}')
        self.assert_problem("a.json:1: fixtures are synthetic")

    def test_markdown_links_anchors_and_fixtures(self) -> None:
        self.write("fixtures/discourse/a.json", "{}")
        self.write("docs/b.md", "# Where evidence goes\n")
        self.write("docs/a.md", "[b](b.md#where-evidence-goes) `[t](url)` fixtures/discourse/a.json\n")
        self.assert_clean()
        self.write("docs/a.md", "[b](gone.md)\n[b](b.md#gone)\nfixtures/discourse/gone.json\n")
        self.assertEqual(
            ["docs/a.md:1: broken link", "docs/a.md:2: no heading", "docs/a.md:3: no such"],
            [" ".join(p.split(" ")[:3]) for p in lint.check(self.root)],
        )


if __name__ == "__main__":
    unittest.main()
