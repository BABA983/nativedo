#!/usr/bin/env python3
"""nativedo-lint: the NativeDo rules a compiler cannot see, as checks instead of prose.

The Telegram subtree has its own gate (`telegram-hook-guard.sh`); this one covers our module,
the Discourse contracts and the Markdown around them. Every message says what to do instead.

Usage:
  scripts/nativedo_lint.py                 # the working tree
  scripts/nativedo_lint.py --root <dir>    # a specific checkout (tests)
"""
from __future__ import annotations

import argparse
import re
from pathlib import Path
from typing import Iterator, List

MODULE = "apps/android/nativedo"
MAIN = MODULE + "/src/main/java"
PRODUCT = MAIN + "/io/github/baba983/nativedo"
COOKIE_JAR = PRODUCT + "/core/session/SharedCookieJar.kt"
API_SERVICE = PRODUCT + "/core/network/DiscourseApiService.kt"
ENDPOINTS = "contracts/discourse/endpoints.md"
SPDX = "SPDX-License-Identifier: GPL-2.0-or-later"

# Our own trees; the subtree's Markdown is upstream's.
MARKDOWN_ROOTS = ("docs", "contracts", ".github", MODULE, "apps/ios")

_COMMENT_RE = re.compile(r"/\*.*?\*/|(?<![:\"'\w])//[^\n]*", re.S)
_PORT_RE = re.compile(
    r"\b(?:adapted|ported)\s+(?:\*\s*)?from\s+(?:\*\s*)?(?:upstream|telegram)|Nikolai Kudashov",
    re.I,
)
_SERVICE_RE = re.compile(
    r"\bConnectionsManager\s*\.\s*(?:getInstance|native_\w+)\s*\(|\bMessagesStorage\s*\.\s*getInstance\s*\("
)
_ROUTE_RE = re.compile(r"@(GET|POST|PUT|PATCH|DELETE)\(\s*\"([^\"]+)\"|@HTTP\(([^)]*)\)")
_LINK_RE = re.compile(r"\]\(([^)\s]+)\)|^\[[^\]]+\]:\s*(\S+)", re.M)
# RFC 5737's documentation ranges and example.com are the only addresses a synthetic payload holds.
_REAL_ADDRESS_RE = re.compile(
    r"(?<![\d./])(?!192\.0\.2\.|198\.51\.100\.|203\.0\.113\.)(?:\d{1,3}\.){3}\d{1,3}(?![\d.])"
    r"|[\w.+-]+@(?!example\.com\b)[\w-]+(?:\.[\w-]+)+"
)
_FIXTURE_RE = re.compile(r"fixtures/discourse/([\w.-]+\.(?:json|html))")


def _code(text: str) -> str:
    """`text` with comments blanked and line numbers kept."""
    return _COMMENT_RE.sub(lambda m: re.sub(r"[^\n]", " ", m.group()), text)


def _line(text: str, offset: int) -> int:
    return text.count("\n", 0, offset) + 1


def _sources(root: Path) -> Iterator[Path]:
    for path in sorted((root / MAIN).rglob("*")):
        if path.suffix in (".java", ".kt"):
            yield path


def check_sources(root: Path) -> List[str]:
    problems: List[str] = []
    for path in _sources(root):
        rel = path.relative_to(root).as_posix()
        text = path.read_text(encoding="utf-8")
        code = _code(text)

        def report(pattern: str, message: str) -> None:
            for match in re.finditer(pattern, code):
                problems.append(f"{rel}:{_line(code, match.start())}: {message}")

        if not rel.startswith(PRODUCT + "/"):
            problems.append(f"{rel}: product code belongs under {PRODUCT}")
        if rel.startswith((PRODUCT + "/core/", PRODUCT + "/feature/")):
            report(
                r"\borg\.telegram\.",
                "core/ and feature/ hold Discourse transport and state; translate to Telegram "
                "types in the screen's adapter instead",
            )
        report(
            _SERVICE_RE.pattern,
            "Telegram's network stack and database stay off; use the Discourse repositories",
        )
        if rel != COOKIE_JAR:
            report(
                r"\.\s*(?:setCookie|removeAllCookies|removeSessionCookies)\s*\(",
                "only SharedCookieJar writes cookies; a second writer logs the reader out",
            )
        report(r"\bToast\s*\.\s*makeText\s*\(", "report a finished action with a Bulletin, not a Toast")
        if _PORT_RE.search(text) and SPDX not in text:
            problems.append(f"{rel}:1: ported Telegram code needs `// {SPDX}`")
    return problems


def _documented(verb: str, route: str, contract: str) -> bool:
    """True when the contract names the verb and route, whatever it calls the path parameters.

    `.json` only picks Rails' response format, so either side may leave it out.
    """
    path = route.split("?", 1)[0].strip("/").removesuffix(".json")
    parts = [re.escape(part) for part in re.split(r"\{[^}]*\}", path)]
    return re.search(rf"\b{verb} /?" + r"\{[^}]*\}".join(parts) + r"(?:\.json)?(?![\w/.-])", contract) is not None


def check_contracts(root: Path) -> List[str]:
    contract = (root / ENDPOINTS).read_text(encoding="utf-8")
    code = _code((root / API_SERVICE).read_text(encoding="utf-8"))
    problems: List[str] = []
    matches = list(_ROUTE_RE.finditer(code))
    for index, match in enumerate(matches):
        verb, route, options = match.groups()
        if options:
            named = dict(re.findall(r"(method|path)\s*=\s*\"([^\"]+)\"", options))
            verb, route = named["method"], named["path"]
        if not _documented(verb, route, contract):
            problems.append(
                f"{API_SERVICE}:{_line(code, match.start())}: {verb} {route} is not in {ENDPOINTS}; "
                "take the route from Discourse's config/routes.rb and add it there, do not guess it"
            )
        end = matches[index + 1].start() if index + 1 < len(matches) else len(code)
        if verb != "GET" and '@Header("X-CSRF-Token")' not in code[match.start():end]:
            problems.append(
                f"{API_SERVICE}:{_line(code, match.start())}: {verb} {route} takes no X-CSRF-Token; "
                "the site refuses a write without one"
            )
    return problems


def check_fixtures(root: Path) -> List[str]:
    problems: List[str] = []
    for path in sorted((root / "fixtures").rglob("*")):
        if path.suffix not in (".json", ".html"):
            continue
        text = path.read_text(encoding="utf-8")
        for match in _REAL_ADDRESS_RE.finditer(text):
            problems.append(
                f"{path.relative_to(root).as_posix()}:{_line(text, match.start())}: fixtures are synthetic; "
                "use an example.com address or an RFC 5737 IP such as 192.0.2.1"
            )
    return problems


def _slug(heading: str) -> str:
    text = re.sub(r"\[([^\]]*)\]\([^)]*\)", r"\1", heading.strip().lower())
    return re.sub(r"[^\w\- ]", "", text).replace(" ", "-")


def _markdown(root: Path) -> Iterator[Path]:
    yield from sorted(root.glob("*.md"))
    for folder in MARKDOWN_ROOTS:
        for path in sorted((root / folder).rglob("*.md")):
            if "build" not in path.relative_to(root).parts:
                yield path


def _without_code(text: str) -> str:
    return re.sub(
        r"^```.*?^```|`[^`\n]*`", lambda m: re.sub(r"[^\n]", " ", m.group()), text, flags=re.S | re.M
    )


def check_markdown(root: Path) -> List[str]:
    problems: List[str] = []
    for path in _markdown(root):
        rel = path.relative_to(root).as_posix()
        text = path.read_text(encoding="utf-8")
        prose = _without_code(text)
        for match in _LINK_RE.finditer(prose):
            target = match.group(1) or match.group(2)
            if re.match(r"[a-z][a-z0-9+.-]*:", target, re.I):
                continue
            name, _, anchor = target.partition("#")
            where = f"{rel}:{_line(prose, match.start())}"
            linked = path.parent / name if name else path
            if not linked.exists():
                problems.append(f"{where}: broken link {target}")
            elif anchor and linked.suffix == ".md":
                headings = re.findall(r"^#+\s+(.*)$", linked.read_text(encoding="utf-8"), re.M)
                if anchor not in {_slug(heading) for heading in headings}:
                    problems.append(f"{where}: no heading for {target}")
        for match in _FIXTURE_RE.finditer(text):
            if not (root / "fixtures/discourse" / match.group(1)).exists():
                problems.append(f"{rel}:{_line(text, match.start())}: no such {match.group()}")
    return problems


def check(root: Path) -> List[str]:
    return check_sources(root) + check_contracts(root) + check_fixtures(root) + check_markdown(root)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    problems = check(parser.parse_args().root.resolve())
    for problem in problems:
        print(f"ERROR {problem}")
    print(f"=== nativedo-lint: {f'{len(problems)} problem(s)' if problems else 'OK'} ===")
    return 1 if problems else 0


if __name__ == "__main__":
    raise SystemExit(main())
