# Hosting Telegram UI without Telegram services

## Decision

Use the full upstream subtree for UI behavior and keep Discourse product logic in
`nativedo`. The old partial mirror required maintaining too many reimplemented
views and stubs; the active build translates at the data/host boundary instead
of recreating drawing, gestures and animation. It is still a linux.do client,
not a Telegram account client.

## Host seam

[NativeDoHooks](../apps/android/telegram/TMessagesProj/src/main/java/io/github/baba983/nativedo/hooks/NativeDoHooks.java)
and narrow call sites are the allowed subtree differences. The
[hook guard](../scripts/telegram_hook_guard.py) is the inventory and gate; do not
maintain a second per-call-site ledger here.

- tgnet initialization and Telegram database opening are gated off. The hooks default
  to upstream's behavior, so an upstream code path with no NativeDo host runs as it
  does in Telegram; `NativeDoApplication` closes both gates and marks the process as
  this app at class load. Rendering hooks read that process marker, not the shell in
  front: image and text-layout paths can run in the gap between two shells' create and
  destroy, when no host is registered.
- Browser hosting answers the shell questions upstream normally asks
  `LaunchActivity`: current fragment, tabs, overlay and the per-activity sheet stack.
  Each answer comes from the host bound to the calling context's own activity, not a
  process-wide one: a VIEW link's second instance answers for its own layout, and a
  destroyed instance compare-and-clears only its own registration. Sheet dismissal
  retains its original stack rather than looking up a replacement activity's stack.
  This preserves upstream `ArticleViewer` sheets, minimization and restoration
  without a Telegram activity.
- Editor and mention adapters bind product behavior to an individual component,
  not a global callback that outlives its owning screen.
- The attachment sheet (`ChatAttachAlert`) and the composer's recording gesture are
  hosted the same way. A `DiscourseAttachSheet` subclass answers upstream's
  account-backed questions (tab set, poll pane, article pane, whether the files pane
  needs a storage grant, whether a local gallery still may use upstream's paint and
  filter editors) while rendering stays upstream's; a record touch reaches only
  a delegate that implements the recording seam, so a real Telegram composer keeps its
  own recorder and video note. Forum voice review also uses upstream's actual
  `RecordedAudioPlayerView` and controls. The fragment supplies `ChatActivity`'s
  overlay insets and glass factory; the instance-bound host supplies AAC capture,
  sample-table trim/join and Discourse upload, not Telegram's Opus/account services.
  A hosted paint editor is bound to the alert that opened it: upstream's sticker tab
  is hidden, its stickers view - and with it Telegram's sticker/GIF search and
  account-backed photo picker - is never opened, and its text emoji panel is built
  without the animated-emoji packs. Which stills may show paint and filter is one
  host predicate (hosted sheet, local gallery still, not video, GIF animation, live
  photo or the document browser), not a per-call-site decision; a real Telegram alert
  keeps upstream's full toolbar.
  See [recorded audio](content-composer.md#attachment-sheet-and-recorded-audio).
- Media the composer's own input path hands over - an IME's `commitContent` and an
  image pasted from the clipboard - also belongs to the composer's delegate, not a
  process-wide table. `NativeDoHooks.ComposerMediaInputHost` is claimed only by the
  shared host delegate, so upstream's `SendMessagesHelper`/photo-editor branch still
  runs for a real Telegram composer. The screen copies the URI before releasing the
  keyboard's read grant; the forum composers insert into their existing upload path
  and a chat channel stages the file for its next message. See
  [IME and clipboard media](content-composer.md#ime-and-clipboard-media) and
  [channel attachments](content-composer.md#channel-attachments).
- Other hooks cover concrete host differences such as local media loading and
  in-app-browser preferences. They do not authorize redesigning upstream renderers.

An address of the site that the app has a screen for (a topic, a category, a tag, a chat
channel, a person) opens there, from any screen and as text or preview card alike;
[SiteLinks](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/app/SiteLinks.kt)
is the one place that decides. The manifest claims only those shapes for links tapped in other
apps, without people: a profile's address shares its prefix with pages the app does not have.
Android asks the reader to allow such links in the system's own page, which settings opens.

Text, links and files that another app shares go into a new topic or a private message, the
reader's choice, after whatever draft is already there; nothing is sent by sharing. Any app can
start that entry, so [SharedContent](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/app/SharedContent.kt)
takes only files another app's provider hands over. Upstream's own share entries lead to
Telegram chats and are taken out of the merged manifest.

Ordinary links default to the in-app browser; the reader can disable this in settings.
[LinkOpenSettings](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/settings/LinkOpenSettings.kt)
owns that local choice because Telegram's server-delivered browser settings never
arrive in this host.

The browser overflow opens a locally backed settings sheet using upstream
`UniversalFragment` cells; it does not instantiate Telegram's account/browser
settings. History keeps upstream's local browser-history screen and sharing uses
Android's chooser. Saved Messages bookmark entries are omitted because their
Telegram account storage/send path is unavailable. Clearing browser cookies is
not offered here: those cookies can belong to the client's forum session.

## Startup and lifecycle are part of hosting

[NativeDoApplication](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/app/NativeDoApplication.java)
extends upstream's loader but does not invoke its full account-oriented
`postInitApplication`. It explicitly initializes the configuration, LiteMode,
locale, shared preferences and screen state used by UI code. Relying on early
static initializers can leave a capable device in the low-performance fallback.

[NativeDoActivity](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/app/NativeDoActivity.java)
owns navigation, the browser host, system bars, session gate and foreground
MessageBus lifetime. When cookies may hold a session, it presents the restored
main-tab shell before network verification, with upstream loading rows rather
than a blank window. Feed/category/avatar loading and composition still wait for
a confirmed session; held topic links open once that gate succeeds. Recoverable
failures keep an explicit retry or verification entrance. The shell ignores
callbacks after destruction and releases shared viewers at the final-instance boundary.

Do not treat an upstream view as a drop-in object without its host lifecycle.
Composer pause/resume/destroy, theme delegates, system/IME insets, viewer state
and Back arbitration matter as much as constructor arguments. A predictive Back
probe must not commit a screen change; an open input panel, selection or viewer
gets its own Back handling before page navigation.
A hosted attachment sheet is the same kind of object: the screen that opens it only
dismisses it, so the alert subclass owns its teardown - once upstream has removed the
panes it built, the subclass brings the gallery and the alert's notification observers
down exactly once - and a retained alert that has already been torn down ignores later
pause/resume and permission callbacks instead of driving dead views.
Runtime permission results follow the same upstream ownership: the activity
forwards to its top fragment, and a tab host forwards to its visible page. A
microphone permission answer must release that page's pending request without
restarting the activity or starting a recording automatically.

Upstream's manifest is merged into the app's, and it describes a Telegram client. The app's own
[manifest](../apps/android/nativedo/src/main/AndroidManifest.xml) takes out the permissions, services,
receivers and screens that only a Telegram account uses; some of them run upstream's full account
startup when the system starts them. What must remain is listed in
[MergedManifestTest](../apps/android/nativedo/src/test/java/io/github/baba983/nativedo/app/MergedManifestTest.kt),
so an upstream update that asks for more is noticed. Before hosting an upstream feature, check
whether it needs a component removed there: starting a missing service does nothing and reports
nothing.

## Visual state is upstream state

Reuse upstream Theme and LiteMode rather than a second theme/performance system.
In-place color updates should retain screen state; rebuilding every fragment to
change colors loses scroll positions and reloads data. Glass effects follow the
device's enabled performance path; an opaque low-performance fallback is not
evidence that the blur path works.

Glass positions and captures belong to upstream's `GlassEngine`. `GlassPanelHost`
gives one engine the panel root, a `GlassPositionsMerger` and the
`DownscaleScrollableNoiseSuppressor` whose `setupRenderNodes` it feeds from
`getAllVisibleDrawablesWithDisplayListPositionsMerged()`, the same way `ChatActivity`
and `DialogsActivity` do; a source is a `GlassSource` (`GlassSourceColor`,
`GlassSourceBitmap`, `GlassSourceRenderNode`), not a parallel abstraction. Do not
read panel positions or register display-list listeners by hand.

Full-height fragment content and its action bar must share the intended transform
and inset ownership. Keep the bar in its content host when following that upstream
layout, so PhotoViewer transitions do not scale the body independently of the bar.
Wallpaper fade and content-sampling glass are different sources, not interchangeable.

The two conversation screens share one header shape. A topic and a chat channel both
keep the `ActionBar` out of the fragment container, add the same `ChatAvatarContainer`
in glass mode (avatar, title, subtitle, overflow capsule, back capsule) and hand the
list the bar's measured height as its top padding, so scrolled rows pass behind the
capsules instead of the first row starting under them. The chat channel's floating
date pill and reply strip move down with the bar; a channel has no picture of its own,
so its capsule shows the initials upstream's `AvatarDrawable` gives a chat without a
photo, and its only action (reload) is a row of the overflow rather than an icon
beside the title. Both screens host the composer in the same
`ChatInputViewsContainer` island.

Message-row animations are also a host contract: `ChatMessageCell` paints reply
previews and reactions using its own alpha. `PostListView` invalidates on each
addition-animation update, including completion; asset rebinds reuse the cell
instead of cross-fading two cells attached to the same rich layout. When local
assets arrive, the host marks the retained message and reactions for upstream
refresh; a notification alone does not rebuild an unchanged message's images.
For a retained `RichPhotoBlock`, the host cancels its unfulfilled image request
and reapplies upstream's receiver parameters as preview and original files arrive.
Synthetic photos enter ImageLoader as local filesystem paths, whose cache-only
decode cannot fall back to a datacenter download if a file disappears. Missing
files are withheld; HTTP completion also refreshes the open PhotoViewer's existing
receivers. Rebuilding the whole layout would discard expanded details and other
reading state. Already requested local previews and originals are left alone when
another asset arrives.

Dialogs and menus follow upstream's conventions rather than Android defaults. A
choice with a current value uses `AlertsCreator.createSingleChoiceDialog`, so the
value in force is checked; a longer, searchable list (the home tag filter, a new
topic's category) is `SearchPickerSheet`, built like `CountrySelectBottomSheet`. A
confirmation whose action deletes or signs out paints its positive button
`key_text_RedBold`. The outcome of a finished action is a Bulletin, not a Toast or a
dialog to dismiss. A long press on a list row (topics, private messages, chat
channels, notifications, bookmarks) opens an `ItemOptions` over the row with the actions the
row's own data supports; a row that does not know a state, such as a topic row's
bookmark, offers only the direction it can write.

A topic's first-read failure uses upstream `ChatActionCell` service styling and
localized recovery text, not a full-screen progress label or raw exception message.
Its tap retries the read or opens visible session recovery as appropriate. Paging
failures retain readable posts and use the existing upstream Bulletin instead.
A failed action gives its reason through `TopicLoadFailure.textOf`: the site's own words as
it wrote them, a Chinese sentence for everything else. A library's exception message goes to
the log only.

Inline emoji reserve their upstream `AnimatedEmojiSpan` from the first layout,
including on a cold cache. A document path thumbnail supplies Telegram's SVG
placeholder while NativeDo fetches the picture over HTTP. Completion updates only
the existing `ImageReceiver` with a local file path, without rebuilding the body
or changing line breaks, expanded details or the viewport. Failed downloads keep
the same placeholder; the covered shortcode remains available for copy and accessibility.
A late reply target updates only the first bubble's preview, keeping its body and
pending media callbacks. A capsule title arriving after initial layout requests
measurement again so its marquee layer does not retain the empty title's short bounds.

Profile header transforms are recomputed after child layout, not only when a
scroll changes the header offset. Pinned activity pages follow upstream's nested
scroll ownership: forward only the outer list's remainder into the current page,
and unwind that page on negative deltas before moving the outer profile. An inner
list's own nested request must not be fed back into itself. Async profile updates
wait for both default and custom entry transitions; the loading rows follow the
same fade/slide and begin below the resting header. Missing avatar bytes use
upstream initials rather than leaving an empty header.

The profile's titles follow upstream's own visibility rule from 13.3/13.4: a
media selection fades the name and subtitle only where they sit in
the collapsed header, while the expanded header keeps them and the action row's
buttons never fade. The alpha is recomputed on every header layout, so it follows
a scroll as well as the selection animation. The name and status stay centered
through the collapse. One animated subtitle switches from `@username` to the active
forum tab name when the activity row pins; only the opening capsule flight starts from the previous
header's left-aligned position. A main-tab profile that appears without a
transition settles its header on its first full visibility instead of waiting for
a transition end that will not come.

The collapsed profile header is the simple-glass one: the avatar shrinks and
fades into the camera cutout through upstream's `ProfileGooeyView`, the titles
and status switch to the glass title/grey, and a `createActionBarFadeDrawable`
band blurs the rows as they reach it. The info list is laid out to the screen
top, so its rows and section cards continue under the bar instead of stopping at
its lower edge. When the activity row is attached, its overlay takes over the
same screen-anchored fade, drawing it over the content but below the tab strip.
The blur samples the info list
as well as the tab pager; it is off during the opening flight and while the
expanded photo is out. The actions row uses upstream's
`ProfileButtonsGlass` over the expanded picture, so the labels stay white on the
darkened photo rather than on the day pill. The expanded picture is full-width,
at least square and growing with the pull's header, measures itself from the
width it is given (the expansion can start before the list's final width), and
its bottom follows the list's laid-out first row so the first card begins
directly under it. The picture measures its height from that row rather than a
header-only offset, which would leave the card's section decoration as a grey
band. It opens upstream's `PhotoViewer` with the site's cached avatar file as a
local `MediaController.PhotoEntry`: that is the viewer's local-photo path, so
the provider supplies the display name and username and no Telegram photo or
dialog is involved. An animated avatar is read as its still first frame, like
the expanded picture. Discourse has no photo date, so none is invented.

The settings screen's own header and scroll code did not change between 13.2.1
and 13.4.3: its bar and fade are the shared `SimpleActionBar`/simple-glass path
this subtree upgrade brings. Its avatar scrolls out with the header and its
`ProfileGooeyView` reaches the hidden state, so the collapsed Settings bar
intentionally has no small avatar; it does not have the profile's header blur,
and the port does not invent one.

### The home's other lists

最新 is the only list with the category strip and the tag filter. 热门, 排行, 新话题 and 未读
are the same screen on another route, opened from the overflow or chosen as the default
home. 排行 puts its periods in the same `FilterTabsView`, opening on 今日. A `CustomDialog`
has plain strings for its lines and its only lock is the secret chat's green one, so a
row writes a topic's closed state and tags as words before the excerpt.

### Homepage search

`DialogsActivity`'s homepage field-to-ActionBar transition is distinct from
`ChatActivity`'s in-topic search. These entrances deliberately do not look identical.
[SearchPanel](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/search/SearchPanel.java)
wires each Discourse result page's `RecyclerListView` to its `StickerEmptyView`;
the list owns loading/empty/result visibility. The skeleton uses the same tabs
inset through `FlickerLoadingView.setPaddingTop`, not ordinary View padding.
The result pager fills the screen; scrollable padding places the first row below
the ActionBar and tabs without clipping scrolled rows out of the header. While
searching, the screen's glass host records that result-only pager, so the field,
tabs and header band sample the same live rows without recording their own controls.
Closing restores the feed as the glass source. Header and navigation insets update
the tabs, rows and loading state together; lower-performance devices retain the
upstream solid-color fallback.
New results use `RecyclerItemsEnterAnimator` and upstream text highlighting;
topic/post rows use message-result `DialogCell` binding rather than altering
`CustomDialog`. A changed query clears old generic hits immediately; cached
categories and tags refilter immediately. Request generations fence late answers,
including an A → B → A query, closing and destruction. Telegram transport remains off.

Topics and posts read on, page by page, ten rows ahead of the reader; a failed page
waits in its footer for a tap. People come from the site's people route, because its
search answers topics and posts only. Conditions (category, tag, author, age) are
chips in upstream's own search field and are sent as the site's search syntax; a
condition alone is a search. An empty field lists the site's own last searches.

Discourse categories remain site categories, not Telegram's hint-peer carousel.
Search includes child categories; explicitly choosing one adds its own feed tab
instead of silently opening the parent. Top-level tabs remain the default home
strip. The [search flow](../apps/android/nativedo/src/test/java/io/github/baba983/nativedo/search/SearchTest.kt)
checks query replacement, clear/retry, stale answers, category navigation and Back
through the production-wired host harness. Real IME/GPU/gesture timing still needs
a device pass.

### In-topic search

[TopicSearch](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/search/TopicSearch.kt)
owns the query and result paging inside the existing topic screen. Its input is
the ActionBar's own `ActionBarMenuItem` search field, not a second homepage field
placed over a hidden bar. The reader reaches it from the topic overflow's
`话题内搜索` row; the search item itself is held hidden so the bar's right side
stays the single overflow capsule. The item is hidden again after the field
collapses, because its own `toggleSearch` re-shows it on close. Opening also
drives the bar's search width factor (`ActionBar.setSearchFactor`) with the
capsule's own fade, the way `ChatActivity` drives it from its search animation
(ChatActivity:46603-46608). Without that factor `ActionBar` keeps the center glass
capsule at the avatar container's own width and re-centres it, so the hint is
drawn left of the capsule (the reported `搜索当前话题` overflow); at factor 1 the
capsule spans the bar where the field is laid across the menu
(ActionBar:2244). The overflow is a focusable window of its own, so the field's
own `showKeyboard` is dropped on the first open while that window still has focus;
the field asks the IME again once its window has focus, not on a fixed delay. The
back capsule closes search and restores the reading window and draft; the clear
button drops the query and hits but keeps search open. IME search lands on the
selected hit without pushing another topic screen. An unasked search reports
nothing in the count, never `没有结果`.

List mode uses upstream `DialogCell` rows in `ChatActivitySearchContainer` over
the wallpaper-backed translucent search-list surface. Its top and bottom fades
let rows pass behind the floating controls. The rounded bottom result capsule
uses upstream animated labels, with the toggle's measured width reserved before
laying out the count. List mode names the result count; message mode names the
selected result and uses upstream search-arrow controls. A paged answer reports
the loaded count, never an invented total. Calendar and author buttons are absent
until their filters have product behavior; they are not decorative shortcuts.

## Upstream's words are Chinese by override

Upstream's resources are English, and its other languages come from Telegram's servers,
which stay off here. The app's own
[strings.xml](../apps/android/nativedo/src/main/res/values/strings.xml) therefore redefines
upstream's string names. It has to be that file: `LocaleController` reads a table that
upstream's build makes from files named `strings.xml`, and skips any other resource file.
It covers the hosted screens, not all of Telegram: an uncovered string shows in English,
so hosting another upstream screen means adding its words there. Keep each entry's format
arguments the same as upstream's. Clock times are always 24-hour, because upstream's
12-hour formatter is fixed to English AM and PM. Weekday names still follow the phone's
language.

## Upstream updates

The subtree import is the source pin; it currently carries upstream Telegram 13.4.3
(`ac44f6f2`). Materialize native dependencies from its gitlinks with
`telegram-deps.sh`; do not borrow arbitrary `.so` files from another checkout.

`upstream-canary.yml` runs weekly. It finds the newest upstream release (the newest
`update to <version> (<build>)` commit on upstream's default branch, because upstream
stopped tagging after 11.4.2), test-merges it into a throwaway branch, runs the hook
guard against the pure upstream tree and the compile gate, and reports to the job
summary and to an issue on failure. It never pushes a branch and never merges into
`main`. The pin itself advances deliberately, every one or two minor releases, as a
reviewed `git subtree` change: compare host hooks to the new source and run the hook,
app and device gates appropriate to the change.
