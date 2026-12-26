# Privacy notice

NativeDo is an unofficial Android client for [linux.do](https://linux.do/). This
notice describes what the app stores and sends. It is about the app, not about the
linux.do service; the forum's own privacy policy governs the data your account has
on the server.

_Last updated: 2026-12-26._

## What stays on your device

- **Session cookies.** Login is performed in a WebView. The resulting cookies,
  including `_t`, `_forum_session` and `cf_clearance`, live in Android's WebView
  cookie store inside the app's private data directory. NativeDo reads them for its
  own requests to the forum and does not copy them anywhere else.
- **App preferences and caches.** SharedPreferences hold the signed-in user's
  username, display name and avatar template, the reader's Discourse preferences,
  theme, link-opening and notification choices, drafts, topic read positions,
  recently used emoji, and caches for
  categories, emoji, SVG sprites and read content.
- **In-app browser history.** Browser settings let you stop saving visits and
  address-bar searches, or clear both without removing login cookies.
- **Diagnostics.** The optional session diagnostics and the app's log lines are
  local. Session diagnostics include fixed events, status codes, resolver choice,
  address family and connection failure categories, never IP addresses, exception
  messages, URLs, request or response bodies, identities or cookie values. Nothing is uploaded automatically;
  exporting a diagnostics archive is a manual action.
- **Crash reports.** When the app crashes it writes a local report: app and Android
  version, the exception classes and their stack frames (code locations only), and
  the exception messages with URLs, forum usernames, mentions, email addresses, IP
  addresses, cookie and token values and long opaque strings replaced by
  placeholders. At most five reports are kept in non-backed-up storage. The next
  launch asks once whether to report the crash; reporting opens GitHub's issue form
  in your browser, prefilled with the report, or copies it, and you decide whether to
  submit. Reports are also included in an exported diagnostics archive, and clearing
  diagnostics deletes them.
- **Device authorization.** If you use the forum's device-authorization flow, the
  app keeps a per-install client id and a key pair in app-private storage so the
  grant can be recognized later.

NativeDo does not capture, store or inject the forum login form's username or
password. The login WebView leaves filling to Android's Autofill framework and your
password manager; data those keep is governed by those apps and their own terms,
not by NativeDo. A preference file written by an earlier build's autofill feature is
cleared the first time the app starts after upgrading.

Clearing the app's data or uninstalling it removes this local state. NativeDo sets
`android:allowBackup="false"` and explicit data-extraction rules, so app-private data
(cookies, WebView storage, preferences and caches) is not included in an Android
device backup or a device-to-device transfer.

## What the app sends

- Requests to the forum's own hosts (`linux.do` and `www.linux.do`) for the API,
  session, CSRF token and message bus.
- While you are signed in and system notifications are on, the app asks the forum for
  your newest notifications about every 15 minutes while it is in the background. The
  request goes only to the forum, not through a push service. You can turn it off in
  the app's settings or in Android's.
- Requests for images, avatars and other media to the hosts named in forum content
  (for example `cdn3.ldstatic.com`). These are ordinary content requests to the
  third party that hosts the file; NativeDo does not add analytics or tracking
  parameters.
- If you open an external link, the browser or the in-app browser loads that site.
- The in-app browser sends submitted searches to your selected search engine.
  If you enable search suggestions (off by default), the engine also receives
  address-bar text as you type, independently of whether you save history.
- If you enable encrypted DNS, the provider you select receives DNS queries. For
  `linux.do`, `ldstatic.com` and their subdomains, NativeDo asks for the shared
  `cloudflare-ech.com` HTTPS record and, when needed, its addresses. If resolution
  fails, the system resolver can receive the original name. Native requests and
  edge probes use Encrypted Client Hello when that record provides a configuration.
  Otherwise the site name can be visible during TLS. WebView handles its own TLS.
- Optional edge selection also looks up candidate domains and tests connections to
  Cloudflare addresses using the forum's public trace endpoint, without account cookies.

NativeDo has no telemetry, analytics, advertising or crash-reporting SDK. It does
not send your account data, reading history or diagnostics to the project
maintainers. It also does not initialize Telegram's network stack or database and
does not contact Telegram's servers; the Telegram code in the tree provides UI
components only.

## Your choices

- Use the forum's own logout to end the server session; NativeDo also clears its
  local session when you log out or when the server proves the session is gone.
- Clear the app's data to remove local cookies, preferences and caches.
- Use Android's autofill settings or your password manager to manage saved login
  credentials; NativeDo does not keep a copy.

## Contact

For a privacy question that is not a security vulnerability, open a regular issue.
For a security or session-handling problem, follow [SECURITY.md](SECURITY.md) and
report it privately.
