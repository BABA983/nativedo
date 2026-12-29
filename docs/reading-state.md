# Reading, session and state ownership

## One session, not synchronized copies

`CookieManager` is the single jar for login, the in-app browser and native requests.
A second persisted jar cannot safely mirror a rotating `_t`. Late responses are
fenced against newer tokens; challenge evidence preserves the session rather than
pretending it is logout. `SessionResponseEvidenceTest` and `SharedCookieJarTest` hold
the exact rules.

A page can put another reader's `_t` in that jar before the app hears of the login, so a
write goes out only under a `_t` known to be the signed-in reader's. A rotation answered
to a native request stays theirs; for any other new value the app asks the site who it is
first. `WriteTokenTest` holds the cases.

The app stores no login-form username or password. The login WebView's fields are
filled by Android's Autofill framework and the reader's password manager, not by a
JavaScript bridge or a native credential store; the WebView is marked
`importantForAutofill="yes"` so that path stays available. A previous build's retired
autofill preference file is cleared when the app container is first built. App backup
is disabled (`allowBackup="false"`, with explicit extraction rules excluding every
domain), so the shared cookie jar and WebView storage cannot enter a device backup or
device-to-device transfer.

The browser chooses in-app, Custom Tabs or external opening locally. Domain exceptions
match a host and its `www` alias, not arbitrary subdomains. Turning history off stops
new entries; clearing history and clearing site metadata are separate actions. Neither
clears WebView storage or the shared login. Instant View extracts the current page's
DOM in memory with a local parser. A failed, cancelled or superseded extraction leaves
the page in the browser; there is no remote Telegram reader fallback.

The [composition root](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/core/di/AppContainer.kt)
shares this boundary with repositories and MessageBus. The device authorization
flow produces a separate User API Key; entering the app with it is an explicit
alternative session (header credential, no cookie but `cf_clearance`, no CSRF), and a WebView cookie
login supersedes it again. It is not a cookie session and grants nothing beyond
the scopes the site allowed at approval time.

### User-shared session diagnostics

The active build offers Settings → 诊断 for session recording, export and clear,
including while signed out or expired. Recording defaults off and enabling it asks
for consent. The choice persists across restarts; recording retains at most two
256 KiB event files in private, non-backed-up storage. Export includes only those
files and build/Android-version metadata in one cache ZIP via FileProvider and the
system share chooser, never an automatic upload. Disabling stops new recording but
keeps existing files; clearing deletes both event files and that export. If recording
remains enabled, subsequent events can create new logs. Already shared copies cannot
be revoked by clearing local files.

Crash reports are separate from session recording and always on, because a crash
cannot be asked about afterwards. The app's
[crash record](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/diagnostics/CrashReports.kt)
writes the exception chain's classes and frames, with messages passed through its
redaction rules, keeps at most five reports, and asks once on the next launch whether
to open GitHub's bug template prefilled with the report. 诊断 offers 反馈问题 at any
time, the export carries the reports under `crashes/`, and clearing deletes them.

The [recorder](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/core/session/SessionDiagnostics.kt)
uses fixed session events and response classifications. Native main-site requests and
the connection test also record starts, HTTP status and failed attempts by stage
(DNS, TCP, TLS or HTTP), address family and error category. Resolver events identify
the provider index or number of selected addresses, never IPs or exception text.
The recorder does not collect arbitrary logcat or Telegram's logs. Cookie presence and
rotation are booleans/counters; cookie values, full URLs, account identities, request
and response bodies, databases and drafts are excluded from the archive. File writes
run on a single background queue; storage failures do not change request/session
results. Queued events from an earlier recording interval cannot reappear after
disable or clear. These logs provide classification evidence, not proof that every
login failure has the same cause. The host settings flow exercises a classified
response in the shared ZIP and access after expiry; isolated checks cover persistence,
bounded retention and pending-write isolation. Device sharing remains a separate
acceptance step.

### Cache retention

Upstream's cleanup (`AutoDeleteMediaTask`, `SharedConfig.checkLogsToDelete`) runs
only from `LaunchActivity`, which this app does not host, and its age rule skips the
cache directory most of our media lives in. The
[janitor](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/settings/StorageJanitor.kt)
replaces it: at most once a day when the app comes to the front, and at once after
the reader changes a setting under Settings → 存储使用 › 自动清理. Media in upstream's
cache directories expires after the keep period (default one week), then the oldest
files by modification time go until the total is under the limit (default 1 GB).
Files upstream marks in use and its `drafts` directory are skipped. The app's own
scratch directories (picked uploads, recordings, update packages) lose files older
than a day, and debug builds' logs older than ten days. Session, cookies, drafts,
read positions and the bounded read cache are outside its reach. Cached profiles are
capped at 200 and cleared with the session. Decoded images are dropped from memory
when the system trims a backgrounded app.

### DNS resolution is transport, and DoH stays opt-in

The [routing policy](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/core/network/NetworkRoutes.kt)
shares a connection pool and resolver across API, image and device authorization clients,
without sharing their interceptors. Settings changes evict idle connections; ongoing
requests can finish. The connection check uses a fresh pool and an anonymous HEAD request
so a reused connection cannot masquerade as a new lookup. The screen reports the last
main-site lookup separately from the connected IP and the WebView proxy state.

Native lookups use one delegating `Dns`
([DoHDns](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/core/network/DoHDns.kt)).
With the setting off it is the system resolver, unchanged. With DoH on, lookups go to the
provider the reader picked in Settings → 网络 (DNSPod by default). Known bootstrap IPs
avoid system resolution of the provider itself; endpoints without literals still need it.
The HTTP cache keys answers by provider URL and query. Family preference reorders addresses
without dropping the other family. Clearing the DoH cache cannot clear Android's DNS cache.

For `linux.do`, `ldstatic.com` and their subdomains, the selected resolver looks up
`cloudflare-ech.com` because direct queries can return unrelated addresses even over HTTPS.
The [HTTPS record](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/core/network/SiteService.kt)
can supply both address hints and an Encrypted Client Hello (ECH) configuration in
one round trip. Concurrent lookups share that record per provider for at most its
TTL or five minutes. Clearing the cache drops it. If hints are unavailable, A/AAAA
queries can still supply addresses within the lookup budget. The resolver keeps only addresses in the
[Cloudflare ranges](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/core/network/CfRanges.kt).
An empty, failed or timed-out lookup falls back to system DNS for the original hostname.
For these domains the same range check applies there, with an exception for system proxy
Fake-IP pools (`198.18.0.0/15`, `2001:2::/48`). No usable address means resolution fails.
This assumes the sites remain on Cloudflare. Other hosts use their own names without this filter.

A correct address alone cannot repair a reset during TLS. With an ECH configuration,
[native site connections](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/core/network/SiteTls.kt)
and node probes require ECH through a scoped Conscrypt provider. The unbundled provider
requires an explicit domain encryption policy in addition to the key. Android still
validates the certificate chain, and OkHttp or the probe checks the original hostname.
Without the configuration they use regular platform TLS. WebView controls its own TLS;
the tunnel cannot add ECH. No global provider is installed. A fresh feed and a newly
opened topic with host TUN off are the acceptance check, not the anonymous HEAD status.
The login page is a WebView, so DoH can restore the native feed and still leave login
unreachable. Its action bar opens the network settings on their own, because without a
session no other screen is reachable, and a page that had failed loads again on return.

Edge selection is a separate opt-in under DoH
([EdgeNodeSelector](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/core/network/EdgeNodeSelector.kt)):
candidates are gathered from the reader's custom nodes, from vendor domains resolved
through the selected provider (accepted only when every answer sits inside Cloudflare's
published ranges, the anti-poisoning cut), and by sampling those ranges, then raced with a TLS probe asking `/cdn-cgi/trace` for
`h=linux.do`. The winner is persisted, verified with one probe at the next start, and
pinned for linux.do and its subdomains in both stacks: natively through the DNS delegate,
and in WebViews through a loopback CONNECT tunnel
([WebViewTunnelProxy](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/core/network/WebViewTunnelProxy.kt))
installed while DoH is on, only when WebView supports a site-only override. The tunnel
uses the same resolver even without a pin. A pin skips address lookups, but native TLS
can still refresh the HTTPS record for its ECH configuration.
Both stacks can try up to two other addresses that passed the same race if the first
connection fails. A winning custom pool only uses custom backups. Only the first
address persists across restarts; changing networks discards the entire selection.
The tunnel forwards bytes untouched; there is no
MITM and no certificate of ours in the path. Races retrigger on network change, on repeated
connection failures to the pinned address, and from the settings screen; there is no timer.

## Reading progress is not the viewport

There are three distinct facts:

- **Server progress:** the highest floor accepted through `/topics/timings` and
  accumulated dwell; this determines server unread state.
- **Local read floor:** monotonic progress, retained even if a report fails.
- **Exit viewport:** floor plus pixel offset for restoring this device's visual
  position; it may move backward without marking anything unread.

In the active build, [TopicFragment](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/topic/TopicFragment.java)
opens an explicit floor when supplied; otherwise its reporter resumes at the
greater of server progress and the local read floor. Read state is scoped by site,
account and topic. The viewport store exists but is not wired into this screen:
returning to a previous pixel offset is **not** current active behavior.

The window's own state - where the loaded slice starts and ends in the stream, the pages on
their way, the edges that failed, and the reading mode the rows were read in - lives in
[TopicReadingWindow](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/topic/TopicReadingWindow.kt),
a Kotlin class with no View. The screen asks it before every read and renders what it reports:
a page from a window that was replaced cannot move the new window's cursor, and a failed read
puts the mode the rows on screen were actually read in back. Its races and recovery rules are
covered by [its test](../apps/android/nativedo/src/test/java/io/github/baba983/nativedo/topic/TopicReadingWindowTest.kt);
the screen's own flows stay end to end in the paging and filter tests below.

The topic's floating page-down arrow appears while real stream posts remain below
the viewport, even when they are already read. Its badge counts only real posts
after the reporter's monotonic read mark, not all posts below the screen; scrolling
back cannot make that number grow. Deleted floors are not counted. If the read
floor is outside the loaded window and the server supplied no matching
`last_read_post_id`, the arrow omits the number rather than inventing a stream
position. Its tap still goes to the first unread floor, or the newest post when
everything is read. After a tapped quote it goes back to the reply that held the
quote, once, as ChatActivity's `returnToMessageId` does; scrolling past that reply
drops the way back. A post reached by name (a quote, a notification, a bookmark, a
floor link) is lit where it lands, and resuming a topic lights nothing.
The [page-down flow](../apps/android/nativedo/src/test/java/io/github/baba983/nativedo/topic/TopicPageDownTest.kt)
checks forward/backward reading, the fully-read arrow, deleted floors and jump
loading/retry. Discussion-page counts remain the root's remaining replies, not
the ordinary topic's unread badge.

A reply written while the topic is open joins the end of the stream, through the topic's own
live channel ([TopicRepliesStateHolder](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/core/messagebus/TopicRepliesStateHolder.kt)).
The list never moves by itself: the arrow appears or its number grows, and says "有 N 条新回复"
when those are all that is unread. Only a reader near the end has the new floor loaded for
them. Edits, reactions and deletions of floors already on screen still need a reload. The
[new-reply flow](../apps/android/nativedo/src/test/java/io/github/baba983/nativedo/topic/TopicNewRepliesTest.kt)
covers a window answer older than the reply, ignored people and the poster filter.

A topic keeps at most about 200 floors loaded. When a page lands beyond that, the floors
at the other end and more than three pages from the viewport are let go, and paging back
reads them again; the row being read does not move. Nothing is released while posts are
picked, or while a page at that end is still on its way.

The way back up floats one control above the page-down button. When nothing
remains below the viewport the down arrow plays its own hide, and the up arrow
takes the resting slot it frees - the stack collapses to one button instead of
resting over an empty slot, and the pair rides back apart when the down arrow
returns. The up arrow's resting offset is a function of the down arrow's
visibility factor, so a frame mid-flight never leaves a gap. Its tap reads floor
1 when the loaded window starts mid-stream - row 0 is not floor 1 there - and
only scrolls to the top when the head is already loaded.

### Only the original poster

A long topic can be read as its original poster's floors: the overflow's
**只看楼主** row asks the site for its own author filter (`username_filters`, see
the [endpoint contract](../contracts/discourse/endpoints.md)) and re-reads the
window around the floor at the top of the viewport. The answer's stream is post 1
plus that author's posts, so forward/backward paging and the page-down count walk
the filtered list - a window in the middle of a topic may carry none of the
poster's floors, which is why the filter is not applied to the rows already held.
The capsule's second line names the filter while it is on, and the same row
becomes **显示全部**.

While the filter is on, no floor is credited as read: `topics/timings` may still
carry the reader's dwell, but no `timings[...]` field, and the reporter's mark
does not move. Reporting the poster's floor 40 would advance the site's cursor
past every floor in between, which the reader never saw. The page-down badge
counts the poster's posts below the viewport rather than unread posts, and the
end-of-topic read-on pull is withheld because the topic's real end was not
reached. A filtered window that does not arrive leaves the rows on screen
unchanged, so the row and the capsule go back to the mode those rows were read
in - not to the mode before the last tap, which a second tap can have replaced.
The [filter flow](../apps/android/nativedo/src/test/java/io/github/baba983/nativedo/topic/TopicOnlyOpTest.kt)
drives the overflow row, the filtered request, filtered paging, the suspended
read report and the way back.

The alternative - hiding non-poster rows from the loaded window - was rejected:
it cannot show a window that holds none of the poster's floors, would page the
whole topic, and could not count what is left. A third floating button was
rejected too: the two glass circles are already one stack, and this is a reading
mode that the overflow and the capsule can carry without a control that competes
with navigation.

### A page that did not arrive

A page that fails while rows are already on screen keeps them and says in passing
what the next step is. The hint distinguishes the two causes: a page the session is
what it needs (`401`, or a challenge) offers the login/verification WebView and asks
for that same page once the reader is back, while an outage offers a retry from the
same cursor. The topic list's next-page footer follows the same split - its tap opens
the recovery WebView instead of retrying a request the site will refuse again. A chat
channel's older window that needs the session ends in the screen's own session state,
whose tap opens the login page; an outage there is a retry hint and leaves the rows
standing. The chat hint's retry repeats the read that failed with its own target,
direction and landing: an older page asks for the same older cursor, a refresh
refreshes, and a send's own readback still asks around the accepted id, so the message
just sent can appear. The [topic paging flow](../apps/android/nativedo/src/test/java/io/github/baba983/nativedo/topic/TopicPagingTest.kt)
and the [channel flow](../apps/android/nativedo/src/test/java/io/github/baba983/nativedo/chat/ChatChannelTest.kt)
drive both.

### Reading on from the end of a topic

When the reader has the whole real stream loaded and the list is at its end, one
more upward drag reveals the site's own suggestion for what to read next and
opens it on release. The [suggestion card][pull] keeps Telegram's 110dp threshold
and 0.65→0.45→0.05 damping. It combines Telegram's service background, animated
text and crossfading icons without the dialog lookups in `ChatPullingDownDrawable`.
Under the threshold and on `ACTION_CANCEL`, the pull only rebounds. A tap during
that rebound cannot open the suggestion. Pausing or rebuilding the screen cancels
a pending release, even if the same topic resumes before the animation ends.

The candidate is the first valid entry of the topic read's own ranked
`suggested_topics` that is not the current topic ([endpoint][t-endpoint]); the
client keeps the site's order, never guesses an id and never claims an unread.
A head window of a topic that has another page carries no `suggested_topics`
(Discourse closes that field while a next page follows), so for a long topic the
candidate comes from the slice that reaches the real end of the stream: that one
incremental chunk is fetched with `include_suggested=true`, and its own ranked
list becomes the candidate. Binding it does not reset the floors, the header or
the scroll, and a slice whose window has moved on is dropped rather than arming
the new window's pull.
No candidate means no pull. The gesture is also withheld from the states that
are not an ordinary read: the in-topic search, a discussion page, offline-cached
content, a page or window still loading or a failed edge, a text selection, and
a composer the reader is writing in (a draft or an attachment) or with its
keyboard up. Ordinary scrolling, flinging and the leftward reply drag are
untouched.

The switch uses the existing navigation and replaces the topic screen rather than
stacking one per topic, so continuous reading stays one screen deep and Back
returns to the list the reader came from. The gesture does not mark unseen floors
read; ordinary viewport/dwell reporting still runs when leaving and entering a
topic. The [read-on flow][test] covers the real threshold, the
under-threshold and cancel rebounds, the reverse drag, a page/window still
coming or failed, the search and a draft, no candidate, Back, and a doubled
release. It also covers a long topic whose head window carries no suggestion and
whose final slice does: the pull stays away until that slice lands, then an
over-threshold release opens the site's suggestion and Back returns to the list;
a final slice without a suggestion, and a stale last slice whose window the
reader has already left, both leave the pull away. The card is drawn by the list
itself, not by the screen's frame: a
`ViewGroup`'s own `dispatchDraw` output is recorded in its display list, which a
child's invalidation does not rebuild, so a card drawn in the frame would never
repaint as the pull grows.

[pull]: ../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/topic/NextTopicPullDrawable.java
[t-endpoint]: ../contracts/discourse/endpoints.md
[test]: ../apps/android/nativedo/src/test/java/io/github/baba983/nativedo/topic/NextTopicPullTest.kt


### The topic screen's date rows

The topic screen draws a day as a row of its own above that day's first floor, and
floats the day of the row at the top of the viewport while that day's row is above
the list's top edge. Both are upstream's chat interaction and upstream's own cell
([ChatActivity][chat-date]): one `ChatActionCell` draws the row and the floating
pill, so the plate, the text colour and the floating pill's reduced alpha come from
upstream rather than from a second drawing. The row's date is the day's midnight,
not the floor's hour, so the row and the pill always name the same day; a window
whose slice is prepended keeps one row at the seam when the slice's last date row
is the day the window already opens on. The seam reads that day from the slice's
last date row, not from its last row - the last row is a floor's bubble - and
keeps both rows when the days differ.

The pill is not a scroll-only overlay: it is up exactly while the day's row is
scrolled away, and the row and the pill hand over through the pill's own slide
(`floatingDateViewOffset`) as that row leaves or returns. That is why the pill can
stay standing after a scroll settles, and why it leaves when the row comes back
rather than on a timer of its own. A date row draws no floor of its own: it holds
the index of the floor it introduces, the way the unread divider does, so every
position-to-floor mapping stays aligned. A jump target, the last visible floor and the
floors a read report credits are still read from bubble rows, so the day pill above a
floor is never mistaken for the floor itself.

Non-goals: no tap-to-jump, because the site has no date-jump endpoint, so the pill
stays a label rather than a control. The channel keeps its overlay pill (below): a
channel has no per-day rows to hand over to.

### The topic's own records

A record (closed, pinned, split, invited) is drawn as a chat's service line, by the same
`ChatActionCell` as the date row. It is a floor, though: it has a number, so it is
reported read and is where a jump to that number lands. Words the record carries follow
it as an ordinary bubble. A code this client does not know, such as a plugin's, says only
that the topic was updated.

### The chat channel's floating date

The active chat channel
([ChatChannelFragment](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/chat/ChatChannelFragment.java))
floats the date of the message at the top of the viewport, the way a chat does
([ChatActivity][chat-date]): the reader always knows which day they are reading
without a date separator taking a list row. The capsule is upstream's own
`ChatActionCell` floating date - the same cell and opaque night theme delegate the
topic list's new-topics pill already uses - added as a child of the screen's frame
below the header and above the rows, so it consumes no row, cannot overlap the
composer, and rides nothing but the header's own edge. The date is the chat date
the top visible message itself carries (`messageOwner.date`), not a scroll
position: status, note and header rows are skipped and the first visible adapter
position is read fresh on every scroll, so a history prepend or a live append
cannot leave a stale index behind. `setCustomDate` formats the same chat date a
chat's date separator shows, so crossing midnight changes the label and crossing a
year boundary adds the year. The capsule fades in (one 150 ms alpha set) while the
reader scrolls and fades out once the scroll settles; a screen that is loading,
empty, failed or no longer a session clears it at once instead of leaving the last
date standing.

Non-goals: no in-list date separators and no change to `messageRowOffset`/index
arithmetic - the capsule is an overlay, not a row. A tap jumps to the first loaded
message of the day it names (ChatActivity's `jumpToDate`), paging back with the
ordinary past cursor when the window starts inside that day, then highlights it.
It does not touch read progress, the history viewport, pending arrivals or reply
targeting.

Alternative considered for the channel: hand-draw a lookalike capsule, or add date
separator rows. Both were rejected there - the first is a second drawing of
something upstream already draws, and the second changes the channel's row model for
a label the reader only sees while moving; the topic screen, whose rows the site
itself groups by day, takes the row instead (above).

Verification: the [chat channel flow][chat-test] drives the shipped screen with
messages on different days and real scrolling, and checks that the capsule names
the top message's own date, changes across a day boundary in both directions, keeps
the year before a year boundary, fades once the scroll settles and is cleared when
the session is lost. The host harness renders the visible, changed and faded states;
device/GPU timing of the fade is not claimed.

[chat-date]: ../apps/android/telegram/TMessagesProj/src/main/java/org/telegram/ui/ChatActivity.java
[chat-test]: ../apps/android/nativedo/src/test/java/io/github/baba983/nativedo/chat/ChatChannelTest.kt


### Same-screen topic search

The active build hosts [topic search](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/search/TopicSearch.kt)
inside the existing topic with Telegram's message/list search interaction. It reuses
the upstream search field, message-result cells, search side controls and animated
scrolling; Discourse remains the sole search/window
transport. Calendar and author controls are out of scope rather than dead buttons.
Both modes share query, selected floor and paginated results. Counts are explicitly
partial while the server advertises another page; a failed page retries that page.

Search temporarily suspends ordinary stream paging and read-position reporting.
Closing restores the saved window and pixel anchor without losing the composer
draft. Query changes, closing and destruction fence late search/window responses.
Rich bodies use their actual Telegram text layouts and rounded marked-range paths,
preserving existing HTML marks; plain messages use upstream text highlighting.
The [search flow](../apps/android/nativedo/src/test/java/io/github/baba983/nativedo/search/SearchTest.kt)
covers Chinese rich paragraphs, quotes/code, both modes, previous/next windows,
retry, theme change and restoration with the production-wired host harness. Device/GPU
scroll timing still requires Android evidence; host captures are not device passes.

[TopicReadReporter](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/feature/topic/data/TopicReadReporter.kt)
reports dwell deltas, not lifetime totals. Background time and an idle open screen
are not reading. Transient failures back off; a challenge blocks automatic reports
until explicitly confirmed recovery. Resume, scroll and simply closing a WebView
do not clear that block.

A recovery racing an in-flight report must not be lost or produce duplicate
reports; a later challenge must still block. Scheduling details belong in the
reporter.

### Local reading and composition

Reading mode uses the loaded long first post. Its block and offset are scoped to site,
account, topic and post, independent of the conversation viewport and read receipts.
Media and interactive polls stay in the original conversation. Draft previews use a
text-only rendering of Markdown. A link label comes from its URL, the typed title or
the current topic, without asking a preview service to fetch an unsent link.

The three composers serialize formatting to Discourse Markdown for drafts and sends.
Inline emoji retain the shortcode underneath the image. A selected quote highlights
only an unambiguous match; otherwise the destination floor remains the reference.
The saved reaction preference is a choice, not permission: the topic must still offer
that reaction. Chat has its own candidates. An unavailable choice makes no write.

Floor navigation uses site post numbers rather than adapter positions. The media
index covers only loaded rows. It shares each attachment's transfer and cancellation
with the post, and uses the system file picker to export a completed download.
Removing a bookmark from the list or confirming a site draft deletion opens an undo
window. Undo cancels the pending action without a compensating request. The original
row and session generation must still match when the bulletin closes.

## Offline content is not write authority

[DiscourseReadCache](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/core/storage/DiscourseReadCache.kt)
stores bounded wire payloads, decoded through the same mapping as live reads.
Persistent keys identify site/account and exact route/window; session generation
fences in-flight work rather than fragmenting persistent keys across restarts.
Logout clears the store and stale responses cannot refill it.

Only transport failure may select an exact cached answer. A denial, challenge,
malformed response or session change is not an outage cache hit. Cached topics
stay visibly offline/read-only until a complete live replacement, not merely a
retry start or a live chunk appended to cached content. Scope and limits are in
the [offline-read contract](../contracts/discourse/endpoints.md#native-offline-reads).

## Message center navigation

The second main tab is **消息**, with **通知 / 私信 / 聊天** capsule tabs.
The [center](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/messagecenter/MessageCenterFragment.java)
hosts the existing screens with Telegram's `ViewPagerActivity`, keeping their lifecycle,
session checks and requests rather than building another combined feed. Its
`ScrollSlidingTextTabStrip` uses the profile's capsule and glass configuration.
Horizontal drags switch message categories, while the bottom main tabs remain
reachable by tap. This avoids two pagers competing for the same gesture.

One title bar owns the current page's actions: mark all notifications read or narrow them,
choose the private-message inbox/sent/unread/archive box, or refresh the chat list (the
reader's direct messages above the public channels).
Private-message boxes retain independent lists and scroll positions but do not add
a second row of tabs. Settings' private-message shortcut opens the same center on
私信. Pushed screens cover the main tab bar; hosted lists and the compose button
reserve its space only when the center is itself a main tab.

The capsule's closed inset is part of the strip before it is first measured (the
order upstream builds the profile's capsule with), so its row of tabs, its clipping
path and the tap highlight share that inset and a row whose tabs already fit has no
scroll range to move under them. A page over the main-tab strip reserves that
strip's band under its last row; where no strip hosts it, the compose button's own
clearance is the reservation. The two are alternatives, not a sum: the page's band
and the button's clearance both end near the same place, and adding them leaves an
empty window-coloured band between the last row and the tabs.

The capsule is a fixed surface the pages scroll behind, not a strip they start
below. The center's pager begins at the action bar's bottom, so a page's content
reaches up into the capsule's band, and the band itself is transparent - only the
glass capsule is a surface, and the blur behind it is the page's own content (the
same arrangement as the profile's capsule). Each hosted page takes the strip's
height through `MessageCenterChild.setMessageCenterTopInset` (handed over in
upstream's page factory, and again once the strip is measured); its list adds that
inset to its top padding and keeps `setClipToPadding(false)`. The first row
therefore starts below the capsule, while later rows scroll through the band under
it. The inset is the page's own: dropping it leaves the first row hidden behind the
capsule, and keeping the old pager margin instead puts the list's clipping edge
below the band, where no row can pass the capsule at all. The bottom reservation is
unaffected.

The notification and private-message pages read their newest page again when the
reader comes back to the center (from a topic, another main tab or the background),
when the site's unread count rises, and when the reader pulls down; turning between
the pages reads each at most once per visit. The new page replaces the rows it
overlaps, older rows stay, and the row at the top of the screen does not move. A
failed refresh takes nothing away. Chat keeps its own live updates.

A tap on a notification opens its post at once and marks it read behind it. The row
loses its badge only when the site takes that write, so a refusal shows as a row that
is still unread; the message about it appears only where nothing was opened. A chat
message opens its channel at that message and a person their profile; a badge, a chat
thread and the pages with no native screen open the site's own page.

The page's menu narrows the list to replies and mentions, likes, private messages or
followed topics, the groups the web's menu has. Like the private-message boxes it is a
menu choice, not a second row of tabs. The site does the narrowing, page by page, and
the list names the kind above its rows with the way back to all. "Mark all read" still
means every kind, and only the whole list counts as read for the system's shade.

Private messages remain private topics, with their subject and the site's excerpt
when available. Without an excerpt, the list describes the known author rather
than showing a reply count as a message preview. It does not fetch each topic to
manufacture previews. Public Chat remains a separate protocol and opens the existing
native channel screen; this navigation change does not change chat transport.

The bottom badge still means server-owned unread **notifications**, not a sum of
notifications, private topics and channel messages. Combining those counts would
double-count related events and give busy channels disproportionate weight.
The host flow checks page switches, menu actions and push/back navigation, plus
the scroll-under geometry of all three pages: the pager beginning at the bar's
bottom, a transparent band, each page's list starting at the band's edge with the
capsule's height in its top padding, the first row below the capsule, and rows
drawn through the band after a scroll. Real device blur, animation pacing and
gesture arbitration still require device acceptance.

## Accepted writes and live updates

The site owns permissions and authoritative content/counts. A successful mutation
followed by failed readback remains accepted: offer reload, do not replay a delete
or chat send. Notification counts come from bootstrap/MessageBus, not guessed local
decrements; slow readback must not override newer bus state or another account.

Chat reserves each of its four attachment slots before copying from the picker. A
slow provider cannot reorder the preview or the submitted upload IDs. Each copy
has a unique local path; only the original display name goes on the wire. Telegram
loads the thumbnail from that path, without a second network request. Send waits
for the reader to try again if a copy or upload is still in progress.

Chat and forum composers share Telegram's recording editor. The forum inserts
audio markup into the draft; chat sends an upload ID only on explicit confirmation.
A refused chat write keeps the take and its accepted upload ID for a manual retry.
Trimming or extending the take invalidates that ID. Switching accounts or leaving
the screen discards the take; pausing alone stops playback without deleting it.

While the app is away there is no push gateway, so a periodic system job
([SystemNotifications](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/notifications/SystemNotifications.kt))
reads the newest notifications about every 15 minutes, the platform's shortest period, and
later under battery saving. It shows unread items of the types Discourse itself pushes, plus
chat mentions, invitations and reminders; likes and badges wait in the list. The newest id the
reader or a check has seen bounds what is news; before any list was read, the time the app was
left does. The check sends `Discourse-Present: false`, marks nothing read, and stays outside
the session boundary: with nobody there to act, a refusal or challenge is only a failed read.
Reading the list, turning the setting off or losing the session empties the shade.

MessageBus is a foreground session-owned poller, not OS background push. Use the
site's bootstrap polling base, channel-local positions and cross-origin credentials
as specified in the [endpoint contract](../contracts/discourse/endpoints.md).
Public Discourse Chat is distinct from private-message topics and Telegram channels;
plugin availability, membership and write permission remain server decisions.
The chat list's unread counts are the site's: seeded from `me/channels`, replaced by
each tracking event, and raised locally only by one for each new message from someone
else, the same rule the site's own sidebar applies until its next tracking event.
