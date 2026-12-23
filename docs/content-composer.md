# Content rendering and composition

## Two representations, one server authority

Discourse stores editable Markdown as `raw` and renders it as `cooked` HTML.
Read `cooked`; edit the server's `raw`; write Markdown and render the returned
cooked result. Reconstructing raw from rendered HTML loses information, and
writing HTML as raw breaks web-composer compatibility. Wire details remain in
the [endpoint](../contracts/discourse/endpoints.md) and [model](../contracts/discourse/models.md) contracts.

```diagram
┌─────────────────┐    ┌──────────────────┐    ┌──────────────────────┐
│ Discourse cooked│───▶│ HTML/model bridge│───▶│ Upstream message UI  │
└─────────────────┘    └──────────────────┘    └──────────────────────┘
┌─────────────────┐    ┌──────────────────┐    ┌──────────────────────┐
│ Discourse raw   │◀──▶│ Markdown bridge  │◀──▶│ Composer / RichEditor│
└─────────────────┘    └──────────────────┘    └──────────────────────┘
```

## Reading uses upstream models

[DiscourseCookedHtml](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/topic/DiscourseCookedHtml.java)
normalizes HTML for upstream `RichHtml` / `TL_iv`. Presentational wrappers must
not hide their children from the parser; semantic containers must not be flattened
indiscriminately. [DiscoursePostBody](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/topic/DiscoursePostBody.kt)
splits polls and handles Discourse-specific markup. Link previews (oneboxes) stay
inside the post's rich bubble, between its surrounding paragraphs, as one quote
container in Telegram's link-preview order: bold linked site name and title, the
description, then a large landscape thumbnail. Upstream has no web-page block in a
rich body; its quote container gives the same accent bar and tint. A small or
portrait thumbnail is a logo or face and is dropped rather than stretched across
the bubble. Only the matching bare-link placeholder
is removed; ordinary links and other previews remain in authored order. A preview
is not a second Discourse post. Polls still need separate bubbles because upstream
cannot draw a poll as a rich-text block. [DiscourseRows](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/topic/DiscourseRows.java)
then adapts posts into the presentation objects upstream `ChatMessageCell` draws.
In a chat channel the reader's own messages are outgoing bubbles (right side,
outgoing colours, one "sent" check, since channels have no read receipts); topic
floors are never outgoing. A channel opened with unread messages from others lands
on upstream's `ChatUnreadCell` bar above the first one, decided once per entry from
the membership's `last_read_message_id`; landing there credits nothing as read
until the reader reaches the newest.

Topic and channel screens share a [cell delegate](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/topic/RichCellDelegate.kt).
It copies the tapped code block or inline span, and offers open and copy on a long-pressed
link. Opening uses the same screen-specific route as a tap. Attachment options export the
cached file through Android's document picker. The screen retains the selected file across
row recycling, without requesting broad storage permissions or Telegram file transfers.

The topic selection toolbar inserts a Discourse quote at the draft cursor and
targets the original floor. It is unavailable while editing or recording. Copy
uses Telegram's text and HTML selection exports, including code indentation.
For a split poll or closed details the whole post needs the original cooked text,
since the cell exposes only the visible text in one bubble. PhotoViewer reads
the selected media block's authored figure caption, not its file name.

A post's own `user_title` is drawn where a chat draws a sender's tag: the title goes
into the message's `from_rank`, and the stock cell lays it out at the end of the name
line - the slot a group's admin rank uses, so the bubble's metrics stay upstream's. A title
longer than the tag's 100 dp is ellipsized to one line before it is written, so a long
site title cannot wrap over the body or take the whole name width; the author's name
keeps upstream's own ellipsis for whatever is left. The wire carries only the text;
linux.do's theme, not the answer, decides which titles are special. Its holographic rule names `种子用户`, `破界者` and `premium`, and those are
painted with the same animated gradient; every other title keeps the plain muted tag.
The gradient travels in one direction and its ends share a colour, so the cycle wraps
without a seam; it is a `CharacterStyle` span on the tag that reads a shared phase on
every draw, so the cell's layout is built once; a frame loop in the topic screen advances the
phase only while a row with such a title is visible, and stops when it scrolls away.
A title the site adds to that rule later still needs its name added here - the payload
has no class to follow. The [title test](../apps/android/nativedo/src/test/java/io/github/baba983/nativedo/topic/PostUserTitleTest.kt)
drives a holographic and a plain title, the drawn tag text, the shader and the moving
phase.

Discourse quote asides retain their author and quoted blocks, including lists and
media; they are not converted to decorative pull-quotes. An existing attribution
link is preserved. When it is absent, positive `data-topic` / `data-post` values
make the attribution a link to that topic and floor (not a post ID). `<details>`
uses upstream's expandable details block and remeasures the retained message when
toggled. These are separate semantics: `data-full` identifies a whole-post quote,
not a collapsed one. A single paragraph longer than three rendered lines uses
Telegram's tappable quote fold. A compound quote with more than three child blocks
uses a details row around the intact quote, so lists and media keep their own
interactions. Expansion reveals the text in `cooked`; the
attribution opens the original floor when the site supplied only an excerpt.

Standalone audio uses Telegram's `RichAudioBlock` for layout without supplying a
Telegram document. `PostMediaCell` places `PlayPauseDrawable` and `SeekBarView`
there and uses the same controls on video. Audio written among paragraph text is
split into its own paragraph so it gets the same row; audio inside a list, quote
or table keeps the seekable dialog. Long press still offers the original address.
Channel voice rows use the same player with a session-downloaded file. Telegram’s
FFmpeg loader supplies real peaks to `SeekBarWaveform`; until decoded, the
regular seek bar remains usable. Leaving the screen drops audio still being fetched.

Audio that has started belongs to the app, not to its row or screen:
[SiteAudio](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/topic/SiteAudio.kt)
owns the one player and rows only show it. It stands where upstream's `MediaController`
does (`NativeDoHooks.mediaController`), presenting the track as a voice message, so
Telegram's `FragmentContextView` shows and drives it unchanged in topics, channels, the
home list and the message center (`AudioBar`). A tap on that strip opens the post or
message the audio came from. Another track replaces it; a video or a recording pauses it;
an account change stops it. It pauses when the app leaves the foreground, because there is
no playback service to keep it alive there. The seekable dialog has its own player and
still ends with its screen.

Direct video embeds use
the video block; web embeds keep a link instead of running third-party HTML.
Table cells only hold rich text. Media becomes a short labeled link (🖼 alt text or
▶ 视频) at its authored position, opening photos
in PhotoViewer and videos fullscreen on demand, outside the post's gallery.
A linked file is never fetched with its post or message: the block shows the size the
site wrote beside the link and waits for a tap. While it downloads, the button shows
the HTTP transfer's progress and known size; tap to cancel or retry through NativeDo. The upstream block opens the
file only after the atomic write completes.

Media bridges supply the local paths and stable identities upstream loaders expect,
with Discourse-aware downloads. Photos, document blocks and PhotoViewer use those
paths, not fake Telegram downloads. A site's smaller photo preview can appear while
its original downloads; the original replaces it in the retained bubble and open
PhotoViewer. With Settings → 存储使用 › 移动网络 › 只加载预览图 on (off by default), a metered
connection stops after the preview, and the original is fetched when the reader opens the
picture or taps the block's own download button; a picture without a preview is still fetched. The HTTP transfer drives upstream progress, cancel and tap-to-retry
controls. Failed, cancelled or non-image responses never become a completed photo
cache entry; duplicate consumers share the transfer and its outcome. Fetching video
bytes remains a separate action from rendering its cover. Never retain recycled
view/block instances as a data cache.

Topics and channels share the attachment cache and upstream's PhotoViewer. A tap on a
clip opens it there and streams it from the site, so controls, picture-in-picture and
gestures are Telegram's own; a clip in a table cell opens the same way from its link.
Upstream offers playback speed and looping only for a chat's message, so a hook shows
that menu for a post's clip too. Casting is hidden: a receiver has no site session. A video block's document names the site's address, and `NativeDoHooks` hands the
viewer that address and hands upstream's `VideoPlayer` NativeDo's signed-in media client
for HTTP reads. Streaming keeps no persistent copy and has no file-size cap.

Only after a playback error may the reader choose the older download path. It stores
up to 25 MiB for PhotoViewer and otherwise hands the URL to the system player while
the originating screen is visible. That player receives no app cookies, so it cannot
guarantee playback of authenticated uploads. Codec support requires device checks.

PhotoViewer groups the media of one rich message into upstream's thumbnail strip;
single-media messages have no strip, and neighbouring posts are not combined.
Thumbnail receivers use downloaded local previews or originals, never synthetic
Telegram datacenter locations. Preview completion is published under the preview's
own file identity. Newly available files rebind the strip's existing receivers
without clearing its current picture or gesture state. Upstream still owns the
image backdrop, progress overlay, zoom, swiping and transitions.

GIF post images use upstream's animated-file loader in the bubble and PhotoViewer;
a static optimized preview stays static while the GIF original downloads. Avatars
prefer the site's `animated_avatar` asset over its sized still template, and a GIF
template is animated too. Static assets keep the ordinary bitmap path. Both kinds
are downloaded by the session-aware client; upstream ImageReceiver owns playback
and detach/recycling, not a second player or Telegram download service.

Polls and reactions are site resources despite their Telegram-shaped controls.
Respect server permissions, topic `valid_reactions`, hidden results and incomplete
voter/user lists. Topic posts and comment replies resolve reaction IDs through the
same site emoji catalog even when the replies endpoint omits individual icon URLs.
A drawn upstream affordance is not proof its Telegram-account
action is supported by this host. A ranked poll cannot be voted with one tap, so a tap
opens a dialog that takes the options in order; what is left out is sent as rank 0, the
site's abstention. The bubble marks the reader's order with ①② and names the leader or
winner the site computed, because the first-choice counts it draws do not decide the poll.

Dates (`discourse-local-date`) are rewritten to the reader's own clock before parsing, by
the web's rules; a date this client cannot read keeps the text the site cooked. Formulas
use upstream's own math spans and blocks, and one its parser rejects stays as its source.
Boosts (discourse-boosts) end the post's bubble as wrapping pills, an avatar and the
note, in the reaction chips' colours with the reader's own drawn as chosen. They are a
block of this client's own (`PostBoosts`) added after upstream's, not body text, so
copying or selecting a post never includes them. As on the site a pill names no one: its
avatar opens the booster's profile, its menu names them and takes back the reader's own.
More than twelve fold behind a count, and a boosted post that can take another ends with
an add button. The
message menu offers Boost only while the post's `can_boost` is true and offers to
take back the reader's own boost otherwise; the input checks the plugin's 16-character
and 5-emoji limits before sending, and the post shows the site's answer, not the
typed text. Boost text has no editor of its own: a change is a take-back and a new one.

A poll's answers are not capped by the site the way Telegram caps its own (12): the
cell sizes its answer controls from that cap and then indexes them per answer, so
the site's own count has to reach the cell before it is built - a poll with more
options than the cap otherwise throws while the row attaches.

## Writing owns text and account identity

Reply, new-topic and private-message composition share upstream
`ChatActivityEnterView` and the rich editor. [DiscourseRichText](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/topic/DiscourseRichText.kt)
bridges raw to editor blocks and back; upload handles remain literal Discourse
Markdown, not Telegram media IDs. Unsupported Telegram-only controls must not
silently discard text or create unusable content.

`composer` is the host's name for this writing area, not a replacement component:
the field is Telegram's `ChatActivityEnterView`. Its send lifecycle hides the top
reply/edit panel before calling the host. Unlike Telegram's failed-message retry
row, a rejected Discourse write retains the text in the field, so the host also
restores the target/edit panel and its cancel action. Cancel-edit and cancel-reply
have distinct accessibility labels. Offline-suppressed edits follow the same rule.

Public Discourse Chat sends text, reply targets, recorded-audio uploads and picked
files. Its upload/message path is distinct from forum attachment insertion;
sharing the upstream input component does not grant Chat the forum's rich editor or
poll form.
Channel/session permissions gate the whole input host, not its mic/send children:
upstream owns their visibility transitions, including while a channel is loading.
Channel bubbles share the topic HTML normalization and Telegram text selection.
Long press and TalkBack's message action open the same message menu a topic post
uses (ChatActivity's scrim popup): rich copy, text selection, the site permalink
(copy/share), message selection and, in writable channels, the same reply panel as
a swipe. When the reader has joined and is not silenced, upstream's reaction rail
rides above the rows with the message's existing reactions followed by the site's
common ones; a channel accepts any emoji, so this list is a shortcut, not a limit.
Selection uses ChatActivity's action mode and cell checkboxes; copy and share join
the picked messages in channel order. Long-pressing an avatar offers profile and,
where the composer is writable, an @mention at the caret. In topics a double tap
toggles the topic's first allowed reaction on another author's post.

A post's reaction is drawn when it is tapped and corrected by the site's answer; a refusal
takes it back and shows the site's reason, with how long a limit lasts. The site's route
toggles, so one post's writes never overlap: a tap made meanwhile is sent after the answer.

Channel messages carry the site's reaction groups (`reactions`, with the reader's
`reacted`) as Telegram reaction chips; a chip press or a double tap on another
author's message adds or removes through `PUT /chat/{channel}/react/{message}`.
Edit (`PUT /chat/api/channels/{c}/messages/{m}`) is offered on the reader's own
messages while the composer is writable; it borrows the composer and reply panel
like ChatActivity's edit mode and restores the draft when it ends. Delete
(`DELETE` on the same path) appears only when the channel's `meta.can_delete_self`
or `can_delete_others` allows it. Every write is re-read from the site. The draft
stores the Discourse message id.

Tapping a reply follows ChatActivity's `scrollToMessageId`: a loaded original
scrolls into view and flashes; one outside the window is read around
(`target_message_id`, no direction), replacing the window and landing on it. The
page-down button, shown whenever the newest message is not in front of the reader,
then returns to the reply first, and to the newest after that.
While the window's end is not the live tail (`can_load_more_future`), scrolling
down pages forward (`direction=future`), live arrivals are counted on that button
rather than appended after a gap, and nothing is marked read. Each page sets only
its own direction's flag, because the site leaves the other one unset.

Topic checklist boxes use upstream's own rich-message checkbox and tap. A box is
toggleable when the site's `can_edit` allows it and it is neither permanent nor inside
an attributed quote. The cooked-body normalization records each box the way the
checklist plugin's web client counts it (rendered index, total, `data-chk-src`), and
the floor's drawn items are paired with those records in document order; a bubble
whose items do not line up pairs none. A tick reads the post for its `raw` and
`updated_at`, writes `PUT /checklist/toggle`, and redraws the floor from the post read
back. A refusal, such as the `409` for a post that changed, puts the box back.
Upstream gates the tap on Telegram's `rich_message_posting` app config;
`DiscourseChecklist` sets it to `enabled` in memory only. NativeDo's composer pane
already bypasses the other readers of that config.

[DiscourseComposerTools](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/topic/DiscourseComposerTools.kt)
owns mention/emoji lifecycle. Mentions merge local authors and server-ranked site
candidates, replacing only the caret token. `#` offers boards, tags and channels in the
same panel and inserts the site's reference, not the name shown; Chinese after the caret
is the reader's sentence, so a pick never replaces it. Emoji inserts site shortcodes rather
than Telegram packs. Category tabs show each site's group-first emoji image, the
[Discourse picker rule](https://github.com/discourse/discourse/blob/main/frontend/discourse/app/components/emoji-picker/content.gjs),
including custom groups; category names remain available to screen readers.
The panel retains the upstream tab strip's selection and uses the same image cache
as its tiles, rather than Telegram's account-backed `EmojiView` catalog.
Pause/destroy prevents late results from reopening a panel.
System keyboard, emoji panel and composer height share inset ownership. In a chat channel the
messages move with the composer, as upstream's bottom-anchored list does: the message above it
stays above it when the keyboard opens and returns to its place when it closes.

### Site emoji panel

The panel gives the site's own catalog the pinned `EmojiView`'s shape, not
Telegram's account-backed one: compact group-first icon tabs over one continuous
grid, where every category is a full-width header above its tiles. Columns
adapt to the panel's width by dividing it by 45dp (60dp on a tablet), the
pinned view's own span formula. Tapping a tab smooth-scrolls to its section;
scrolling the grid instead selects the tab of the section at the viewport, and
clearing the search restores the selected category. The emoji used last on this
device come first, as 最近使用, from the next time the panel opens. The bottom bar holds search
and backspace: backspace removes a whole `:name:` shortcode at the caret before
deleting a single character, and holding it repeats. The panel rides the
existing inset lifecycle rather than standing up a second keyboard host, and it
offers no sticker, premium or skin-tone controls the site catalog does not have.
Its `GIF` control opens the sibling site GIF panel rather than a Telegram
sticker/GIF tab. Host tests cover scrolling, search restoration, shortcode
deletion/repeat and the inset requests; real IME, GPU and gesture pacing still
needs a device.

### Site GIF picker

The emoji panel's `GIF` control switches the same in-app keyboard bubble to
[DiscourseGifPicker](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/topic/DiscourseGifPicker.kt),
not to a fifth emoji tab or to Telegram's sticker sets. The panel is built from
upstream input components (a `RecyclerListView` with a `GridLayoutManager`, a
`SearchField` and an `EmptyTextProgressView`), but its data is the site's own GIF
proxy. Opening reads `GET /gifs/categories.json`; a category tile is a search term
with the provider's banner, not an insertable GIF, so tapping one starts that
search. A query of two characters or more reads `GET /gifs/search.json?q=&pos=`
after a short debounce, and scrolling to the end asks the provider's `next`
cursor for the following page. A result's format follows the site's own choice:
webp first, then gif, then any format that carries a URL. Selecting a result
inserts `![title|WxH](url)` at the caret - replacing the selection, escaping the
title for the Markdown label and dropping the size when the provider gave no
usable dimensions - then closes the panel and returns focus to the field. It
never sends the post and never writes HTML. The panel rides the same in-app
keyboard inset life cycle as the emoji panel and expands for its search field
while the IME is up.

Capability belongs to the site, not to the panel: GIFs switched off or the
feature absent is the site's own `404`, which the panel names instead of drawing a
pretend empty wall; a `403` (no provider key, or a permission) and a rate limit
stay retryable, and a session answer goes to the existing verification or login
states. Provider thumbnails are fetched through a client that carries the image
headers but no cookie interceptor, so a CDN request cannot forward the reader's
session; the provider key stays on the server and no Telegram sticker or GIF RPC
is involved. Category and result reads are fenced by session and panel
generation, so a late answer cannot paint a closed panel or another reader's grid,
and a tile's decoded bitmap is cached per result and released with the panel.

### New topic tags

The site alone decides which tags a topic may carry: that depends on its category, the
reader and the tags already chosen. The new-topic form therefore asks it again on every
query and choice, as the web composer does, and does not filter the public tag list
itself. A tag the site marks disabled is not offered. A category's demand for tags is
said in the sheet but does not block sending: the site's refusal carries its own reason,
and so does its limit on how many. The draft keeps the chosen tags.

### Changing a topic

A topic the site lets the reader edit offers its title, category and tags in the
new-topic form without a body; the first post is edited in the topic, like any other.
Only what changed is sent, next to what the reader started from, so a change somebody
else made meanwhile is refused rather than overwritten. Back asks before it drops a
change, and nothing is kept as a draft.

A post's edit history shows one edit at a time, as the site compares it, in markdown:
a changed link or picture address is then visible. Removed words are struck out as well
as colored.

### Drafts

Drafts outlive screens but not their identity: topic/thread/channel and site/account
keys keep unrelated compositions separate. The composer empties its field before the
site answers, so the stored draft also holds text that is still on its way: leaving the
screen or losing the process mid-send keeps it. An accepted write, including one the
site holds for review, removes only what was sent; a refused one returns ahead of
anything typed since, and if its screen is gone the screen in front says so. Nothing is
sent again automatically, because a lost answer does not say whether the site took the
write. An unsent edit of a post is kept too, per post and apart from the reply draft,
with the markdown it was written over: the next edit of that post resumes it, its strip
says so, and closing the strip drops it. A private-message draft belongs to the person
the form was opened for. An account switch must not transfer an open field to the new
reader. The [reading/state design](reading-state.md) owns session fences, recovery and accepted-write readback rules.

The home menu's draft list holds what the reader left unsent on the web. A topic or
message opens in its form under a key of its own, apart from the phone's own draft; a
reply or an edit is handed to its topic's stored draft. Where the phone already has other
text for the same thing the reader chooses, and neither is dropped unasked. A form left
changed puts the change back on the site; the phone's copy stays until the site has taken
it. Posting removes the site's draft. Text begun on the phone is not uploaded: the web
would then offer a half-written copy of something the app may be about to send.

A plain chat message is not a draft once sent: it moves to the channel's outbox, stored
per site, account and channel. A failed one keeps its place in the channel with
upstream's error mark, through reloads and restarts, until the reader resends or deletes
it from its menu; one the process died with counts as failed. When the answer was lost
but the site's copy shows up (the reader's own message, same text, newer than anything
loaded at the send), the marked copy goes. A chat message with files still returns to
the composer when refused.

### Reporting

Posts and other readers' chat messages can be reported from their menu. The reasons are
the site's own and only the ones it opens to this reader for that item; the client adds
none. Every report is confirmed on a second step that says what the reason means, and a
refused one returns with the site's words and the text that was typed.

### IME and clipboard media

Upstream's composer hands the app media the reader's keyboard commits
(`InputConnection.commitContent`, the path a keyboard uses to insert a GIF or
sticker) and an image pasted from the clipboard. On Telegram those become a
Telegram document or photo; here they reach the screen through the composer's own
delegate: `NativeDoHooks.ComposerMediaInputHost`, implemented by the shared
`DiscourseComposerDelegate`. A real Telegram composer's delegate does not
implement it and keeps upstream's branch; the base `DiscourseComposerDelegate`
answers by releasing the keyboard's read grant without attaching anything, so a
hosted screen with no upload path can neither leak the grant nor reach Telegram's
send or photo-edit path.

The receiving screen copies the URI into its own cache before returning the
grant, and the copy is what the upload reads. Reply, new-topic and private-message
composers insert it through their existing attachment upload path - the same
`upload_type=composer` Markdown insertion a gallery pick uses, not a Telegram
media object. The forum composers delete the copy once its upload succeeds or
fails; a retry picks the file again. Copies a crash left behind are swept with the
cache (see [Cache retention](reading-state.md#cache-retention)). A chat channel stages it for its next message (below). The grant is
released exactly once: after the copy exists, after the copy fails, or when the
screen can no longer take the file.

### Channel attachments

A chat channel takes files, not an article or a poll, so its paperclip opens the
forum's attachment sheet with only the gallery and files tabs. A picked still can be
cropped, painted or filtered in upstream's editor there, and the edited file is what is
staged; the files tab's system entry opens Android's document picker. The sheet's answer,
the picker's and keyboard/paste media go through one staging step in
[ChatLoader](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/chat/ChatLoader.kt):
the URI is copied once into the app's private cache, the temporary read grant is
released, and the copy is the only file the upload reads. At most four files are
staged for one message; a fifth is refused with an explanation. Staging is fenced
to the session generation and owner that started the copy, so a copy that lands
after an account switch is deleted rather than attached.

Staging is not sending. Each staged file is uploaded on its own as
`upload_type=chat-composer` so the message write can reference it, but no message
exists until the composer's own Send. Send uploads whatever the site has not
accepted yet, waits for each id, then writes the text, the reply target and
`upload_ids[]`; a message may be empty when files are its content, which is also
why the field offers its Send button for a staged file. A refused message write
keeps the text and the staged files, and an id the site already accepted is reused
instead of uploading the same bytes twice; an accepted write spends every copy
before the readback, so a failed readback cannot leave them staged for a second
send. The band above the field
([ComposerAttachmentStrip](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/chat/ComposerAttachmentStrip.kt))
is a host preview - one chip per file with its name, its size or upload
progress/failure and its remove action.

A staged file is screen state, never a persisted draft: removing a chip deletes
its copy, an account change or screen destroy discards the whole staging, and an
upload id alone sends nothing. A take and a staged file are different writes, so
the composer refuses to start or send either one while the other is pending.

### Typing presence

[TypingPresenceController](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/core/presence/TypingPresenceController.kt)
binds one screen, presence channel and reader to Discourse's core presence backend,
not to a chat endpoint. Reading others is `GET /presence/get?channels[]={name}`,
seeded into the `/presence{name}` message-bus channel; announcing is
`POST /presence/update` with a random per-binding client id. A skipped bus message
id, or a payload it cannot decode, re-reads the snapshot instead of guessing who
entered or left; a `null` channel state (the site will not show it to this reader)
draws nothing; and the visible list excludes the reader by bound username, by the
session's own username and by user id, because the site's own list includes them.
Timings follow the site: a present client re-announces inside the server's 60 s
presence expiry, updates are throttled, a failed update backs off, and a failed
leave is retried a few times before that expiry is the backstop.

Announcing is deliberately conservative. It happens only while the composer holds
non-whitespace text and the channel still accepts posts, only after
`current_user.user_option.hide_presence` read `false`, and only while the bound
message-bus client is the running one. An
unanswered or failed privacy read, a `true` value, a different signed-in account
and a session/bus change all mean "read but do not announce"; none of them may
inherit a previous announcement. Typing stops being announced after the last
input even if the text stays in the box - which leaves the draft itself
untouched - and leaving the screen sends a leave. Neither request carries the
composer's text, and nothing here broadcasts the reader globally through
`/chat/online`.

Two screens share the controller, each naming the site's own channel. A chat
channel binds `/chat-reply/{channelId}` (the chat plugin's name) and shows the
other typers in its header capsule's status line, with Telegram's own
`TypingDotsDrawable` before the line: `正在输入：name`, or
`正在输入：name 等 N 人`, five seconds after the last input. The status verb leads
so a long name is what the capsule's edge ellipsizes, not the verb. The topic
screen binds `/discourse-presence/reply/{topicId}` (the discourse-presence
plugin's name) and shows them in the same capsule line as `正在回复：name` or
`正在回复：name 等 N 人`, restoring the topic's category/count line when the last
replier leaves; its composer keeps the reader announced for the plugin's own 10 s
`KEEP_ALIVE`. A post being edited is never announced as a reply - the plugin has a
separate edit channel, and this client does not claim one yet.

### Attachment sheet and recorded audio

The forum's paperclip opens upstream's own `ChatAttachAlert`, not a lookalike: the
real bottom-sheet drag, glass tab capsule, tab `RecyclerListView`, pane transitions,
gallery grid, document browser and rich article pane, hosted by a
`DiscourseAttachSheet` subclass that only changes what the tabs mean. Its four tabs
are the device gallery, the device files browser, the article editor and the site's
poll form. The gallery and files panes are upstream's own inline panes, not a handoff
to a system picker: the gallery Done hands the selected device images to the screen's
own URI upload path, and the files pane lists the device's files so any file type is
selectable (upstream's images-only rule covers a caption-less Telegram attach, which
this sheet is not). Only the files pane's own system-file row leaves for Android's SAF
picker, whose result the screen already uploads; because neither that pane nor SAF
needs a media grant, the hosted sheet answers upstream's storage-permission question
with "not needed". A selection becomes site Markdown through the normal upload path -
never a Telegram media object, and never a Telegram draft or message. The article tab
is upstream's own rich editor pane, seeded from the composer's Markdown and writing it
back through the [DiscourseRichText](../apps/android/nativedo/src/main/java/io/github/baba983/nativedo/topic/DiscourseRichText.kt)
bridge on Apply; Telegram's article send, send preview and premium lock never run. The
poll tab keeps its question, options and multiple-choice setting inline in the same
sheet. Its question is a leading Markdown heading inside `[poll]`, as the Discourse poll
plugin parses it. The form requires two options and caps at the plugin's default of 20;
the server's configurable limit remains authoritative. The sheet's own chrome is three
separate things. The top handle is the bottom sheet's grabber at its rounded top;
it fades as the ActionBar appears, rather than remaining a universal full-screen
header. The sheet container owns dragging, not a separate handle component. The
bottom tab capsule is the alert's glass Gallery/File/Article/Poll strip along the
sheet's foot. The ActionBar is the alert's own top bar - a pane's title and its back
arrow - and each pane claims it with `needsActionBar()`. The gallery, files and site
poll panes all use upstream's attachment-pane geometry: opening padding gives the pane
a partial-height start with the ActionBar out of the way and the tab capsule still
showing, and scrolling the pane's own list up raises the sheet under its ActionBar
while the capsule gives way to it (`shouldHideBottomButtons()`). The gallery is the
default pane and opens at that half height. The upstream layout manager fills the
trailing row while excluding the opening spacer, so even the short poll form can scroll
to that expanded position; field focus and keyboard insets still belong to the same
sheet. None of these panes opens another full-screen page. Back on the gallery, files
or poll pane closes the whole sheet to the composer - the field's draft is left exactly
as it was, and an unpicked gallery selection is never uploaded - rather than returning
to another tab. The files pane walks up one directory first: back inside a folder
returns to the parent listing, named by the pane's own title, and only at the root does
back close the sheet. A poll question or option entered but not created requires
discard confirmation; cancelling that confirmation keeps the form, and switching tabs
retains it without closing the sheet. Create inserts Markdown, never posts a poll.
Reply, new-topic and PM forms
share the sheet without sharing draft identity. Cancelling gallery/files/poll leaves
the field unchanged; leaving the article pane writes supported content back into
the draft, while unsupported blocks keep the pane open with an explanation. Unlike
the three ActionBar panes, the article uses upstream's own floating rich-editor
toolbar. NativeDo shows its existing round back control and routes it through the
same draft-preserving sheet-back path; pure Telegram attachment instances retain
their hidden back control. The hosted article reserves space for these top controls
without inserting an extra Markdown block. When article content hides the attachment
tabs, their settled visibility is reapplied on entry so they cannot cover the format
toolbar. The article retains upstream's content-dependent scroll range and keyboard
geometry: a short article need not have enough content to expand by scrolling alone.
It is not forced into a second ActionBar or a new full-screen page. Like Telegram's
chat host, the owning screen keeps the sheet through pause/resume. A
visible article saves before the screen persists its draft; a hidden article cannot
overwrite later edits. Apply is labelled as completion, not as sending a post.

Completed gallery/files handoffs close without asking to discard the selection that
was just handed to the uploader. Screen destruction also closes the sheet without a
confirmation dialog. The multipart filename preserves the picker's display name rather
than the cache copy's timestamp prefix; the site's returned filename still owns markup.
Edited stills use the editor's output filename because the URI does not carry the
original name alongside it.

The local gallery's upstream mode supports still-image crop/rotate/mirror and, in
the hosted sheet only, upstream's own paint and filter editors; every edit uploads
the resulting `PhotoEntry.imagePath`, leaving the source file intact. The two
tools are shown only for the hosted sheet's local gallery still: videos, GIF
animations, live photos and the document browser keep upstream's hidden state, and
a real Telegram alert is untouched. A hosted paint editor is bound to the alert
that opened it, so Telegram's sticker tab, its sticker/GIF search and its
account-backed photo widget stay out of reach, and its text emoji panel is built
without the animated-emoji packs; draw, text and the local editor itself are
unchanged. Post images remain read-only. Video edits are still not transcoded by
this host: a selection containing a trimmed, cropped, painted, filtered or muted
video is refused before any file is uploaded, with an explanation and the
selection/draft intact. Unedited videos upload as their original bytes. A
quality-only compression preference does not trigger conversion; original encoding
is retained.
Host tests exercise file handoff and refusal, not real crop or paint encoding,
editor export, gallery grants, hardware video playback or live-site upload acceptance.

Not advertised because the site has no path for them: Telegram's location, contact,
audio, sticker, emoji, quick-reply and to-do panes (so the tab set is only the four
above), Telegram's article send/preview and premium locks, and any Telegram RPC or
draft write.

Hold-to-record is implemented on the reply, new-topic and private-message screens
through the shared `ComposerVoiceController` behind `DiscourseComposerTools`.
The microphone gesture, live recording controls, timer, waveform/trim editor,
playback, delete action and transitions are upstream's `ChatActivityEnterView`
and `RecordedAudioPlayerView`, not a second review band. The fragment supplies the
same overlay inset/layout and glass factory that `ChatActivity` normally supplies;
page navigation stays out of the recording controls' way.

Recorder operations, permission requests, local editing and Send cross the
instance-bound `ChatActivityEnterViewDelegate` seam. A real Telegram composer's
delegate keeps its own recorder. NativeDo captures private AAC `.m4a` segments
with Android's recorder and samples its peak amplitude for the waveform. Release
opens review rather than sending; sliding left cancels. Locked recording can pause
into review and resume into another segment. The selected region is applied before
resume or upload, and a later pause joins the retained audio and continuation.

Telegram's Opus-only recording/editing natives cannot edit these AAC files, so
`VoiceRecordingEditor` uses the subtree's mp4parser to copy whole AAC samples
inside the selection and concatenate compatible segments without re-encoding.
Durations come from the file's sample tables. File edits run off the UI thread;
failed edits preserve the inputs and offer retry rather than silently sending an
unedited or partial take. Cancel and stale async results delete their private output.
Ownership is captured when recording starts, never reacquired on resume; a take
from an old session/account cannot be inserted or uploaded for a new one.

Send uploads the selected audio on the normal site path (`upload_type=composer`)
and inserts the site's `![name|audio](upload://...)` Markdown into the field,
never a posted topic or Telegram voice RPC. A refused upload keeps the take and
offers retry above the recording overlay without covering its controls; cancel or
an accepted upload deletes it. Takes are screen-local,
not durable Telegram voice drafts. Backgrounding stops active capture and playback;
destroying the screen removes its private take.

Chat retains its separate review/upload flow; it is not migrated to this editor.
Chat uses `upload_type=chat-composer` then `upload_ids[]` on its message create,
for a take and for a staged file alike.
An explicit retry after a message-write failure reuses the accepted upload ID;
accepted messages are read back, never silently resent. Missing cooked media is
filled from uploads by URL, preserving separate audio, image, video and file targets.
Telegram video-note mode remains off.

Production-screen host checks drive the shipped flow on the real fragments - the
sheet's own tab list and its gallery/files/article action paths (and their upload
wire round-trips), the poll form's raw, panel expansion, insertion, and record
cancellation/permission/error paths. Real AAC fixtures verify sample ordering and
crop boundaries; the voice host drives pause/resume and inspects the uploaded
selected clip. Rendered states and accessibility bounds check the editor and IME
inset hosting, not actual keyboard motion. Host-side coverage is scoped to the
IME/paste intake seam, a chat file staged, uploaded and sent as `upload_ids[]`
(including a refused write that keeps its accepted id), the staging discarded on
an account change, the typing controller against a fake site and the real bus, the
chat header's typing line and its dots, the topic screen's replier line and its own
announce/leave writes, and the GIF panel's category, search, paging and insert
paths.
Device-only, not provable by the host renderer: actual microphone encoding and
playback, a real keyboard's `commitContent` and clipboard handoff, drag feel, IME
transitions and the on-device gallery grid; animated
attachment/delete icons need native Lottie, whose methods the renderer stubs.
Site audio extensions and permissions can still reject a recording; the site's
GIF setting and provider key decide whether the panel can answer; presence is only
as visible as the site allows. linux.do acceptance is not established by a
fake-site run. No live uploads or posts are part of host checks.
