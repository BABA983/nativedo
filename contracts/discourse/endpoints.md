# Discourse Endpoints

Android v1 uses standard Discourse JSON endpoints and homepage bootstrap HTML.

- `GET /latest.json?page={page}` - latest topic feed with optional `topic_list.more_topics_url`. Each topic carries the caller's own read state for it: `unread_posts` (and `unseen` for a topic that was never opened) is what the reader has left to read, and it follows `last_read_post_number` - a topic whose position `/topics/timings` has advanced comes back with a smaller count, and a topic that is fully read with `unread_posts: 0`. The count is only carried for a topic the reader is notified about (`notification_level` 2 or higher); a topic without it has none to draw.
- `GET /new.json?page={page}` - new topic feed with optional `topic_list.more_topics_url`
- `GET /unread.json?page={page}` - the reader's own unread feed: the same `topic_list` envelope restricted to topics with unread posts. It is the reader's own list, so it needs a session; the home's 未读 entrance opens it. Fixture at `fixtures/discourse/unread-topics.json`.
- `GET /top.json?period={all|yearly|quarterly|monthly|weekly|daily}&page={page}` - top topic feed with optional `topic_list.more_topics_url`. Without `period` the site picks one itself from the reader's last visit, so every page names it.
- `GET /hot.json?page={page}` - the site's hot feed, in the same envelope
- `PUT /topics/reset-new` - dismiss the reader's new topics, with `X-CSRF-Token`. Unfiltered, as the client sends it, it also moves the reader's `new_since`, so topics that were never loaded go too. `dismiss_topics=true` is always sent: a reader with the unified new list gets nothing dismissed without it, and for everyone else it changes nothing. Unread replies stay (`dismiss_posts` is what would clear them).
- `GET /site.json` - site metadata including category definitions for category badge rendering
- `POST /category/{id}/notifications.json` - the reader's own level for a category, form field `notification_level` (`0` mute, `1` regular, `2` tracking, `3` watching, `4` watching the first post) and `X-CSRF-Token`; answers `{success, indirectly_muted_category_ids}`. The present level is `notification_level` on each entry of `/categories.json`, null for an anonymous reader. `GET /tag/{id}/notifications.json` answers `{tag_notification: {id, name, notification_level}}` and `PUT /tag/{id}/notifications.json` takes `tag_notification[notification_level]`; no tag list carries the level, and the `PUT` answers the reader's whole tag lists rather than the level. Source: `categories_controller.rb#set_notifications`, `tags_controller.rb#update_notifications`.
- `GET /hashtags/search.json?term={term}&order[]=category&order[]=tag&order[]=channel` - what a `#` in a composer offers, login required, best first in the given order of kinds; a blank term answers useful defaults. `results[]` carries `type`, `text`, `slug`, `ref`, `relative_url`, `secondary_text` and icon fields. A composer writes `#` + **`ref`**, not `slug`: a child category's ref is `parent:child` and a tag that shares a category's slug is `slug::tag`. The site's own order is in `site.json` `hashtag_configurations`. Fixture at `fixtures/discourse/hashtags-search.json`.
- `GET /categories.json` - the site's category list behind a topic-list filter: `category_list.categories[]`, the same entries `site.json` embeds (plus `can_create_topic`, `topic_count`, `position`, `description_text`). Each entry carries `id`, `name`, `slug`, `color` and `text_color` (hex without `#`, e.g. `32C3C3`), and a child category appears inside its parent's `subcategory_list` with `parent_category_id` set. The filter strip is built from entries with no `parent_category_id`; `fixtures/discourse/categories.json` records linux.do's own names and colors as the bootstrap carries them. Rows are ordered as the site orders them (`position`). The home screen's search lists the same entries on its 分类 page, narrowed to the query client-side because the site has no category search route.
- `GET /c/{slug}/{id}/l/latest.json?page={page}` - one category's latest feed: the `latest.json` envelope (`topic_list.topics[]`, `users[]`, `topic_list.more_topics_url`) restricted to that category. The route needs both the slug and the id (`/c/develop/4/l/latest.json`); paging re-requests the same route with a higher `page`.
- `GET /tags.json` - the site's tags, for filtering a topic list: `{"tags":[{"id","text","name","slug","description","count","pm_only"}]}` (a site that lists tags by group also answers `extras.tag_groups[].tags`, and a client that only reads `tags` loses nothing because the ungrouped list is always there). `slug` is the URL form of the name - the site substitutes `<id>-tag` for a tag that has none - and each entry carries its id as well, because the canonical tag route takes both. `count` is how many topics carry the tag. Fixture at `fixtures/discourse/tags.json`. The home screen's search lists the same entries on its 标签 page, narrowed to the query client-side, and a chosen tag filters the list through the tag routes below.
- `GET /tags/filter/search.json?q={query}&categoryId={id}&selected_tag_ids[]={id}&filterForInput=true` - the tags this reader may put on a topic of that category beside the ones already chosen, as the web composer's tag field asks it. `results[]` holds tag entries; one that matches but may not be used here is `disabled` and is not offered. `required_tag_group` (`name`, `min_count`) appears while the category still wants tags from a group. Fixture at `fixtures/discourse/tag-search.json`, written from the Discourse source (`Tags::Search`), not captured from linux.do.
- `GET /tag/{slug}/{id}/l/latest.json?page={page}` - one tag's latest feed: the `latest.json` envelope restricted to topics that carry the tag. The older `GET /tag/{name}/l/latest.json` looks its segment up as the tag's **name**, so a slug there (`1461-tag` for `纯水`) finds nothing; only an address that carries no id is asked that way.
- `GET /tags/c/{category_slug}/{category_id}/{tag_slug}/{tag_id}/l/latest.json?page={page}` - the same feed restricted to one **category and** one tag. This is the canonical combined route (note the `tags/c/` prefix and that the tag's id is part of the path); the two filters combine, so a client that offers both asks this one when both are set. Fixture at `fixtures/discourse/tag-latest.json`.
- `GET /t/{id}.json` - topic detail with `posts_count`, `post_stream.stream`, and optional server-ranked `details.participants` used for immediate composer mention candidates. The topic's own `category_id` and the reader's own topic-level bookmark (`bookmarked`, `details.created_by` naming the original poster with `username`/`name`/`avatar_template`) are read for the header's center capsule; the category's name comes from the cached `/categories.json` list. Authenticated responses also carry `highest_post_number`, `last_read_post_number`, and `last_read_post_id` (the caller's Discourse read position; absent/0 when anonymous). `details.notification_level` is the reader's own level for the topic (`0` mute, `1` regular, `2` tracking, `3` watching; the site omits it for an untracked topic), which the topic overflow's checked choices are read from. A topic view also carries the site's own ranked `suggested_topics` (Discourse's `SuggestedTopicsMixin` → a `SuggestedTopicSerializer` array, the same topic-list shape a feed's `topic_list.topics[]` uses; the key is absent when the site has none). The read-on pull at the end of a topic reads the first entry that is a real topic other than the current one, in the site's own order, and never guesses an id or claims an unread.
- `GET /t/{id}/{postNumber}.json` - the same topic detail envelope with the initial `post_stream.posts` window centered around the requested floor. Normal authenticated opens first read `/t/{id}.json` to discover `last_read_post_number`, then keep the skeleton visible while this endpoint loads that window; the UI never renders floor 1 and jumps afterward. Explicit post-number navigation uses this endpoint directly.
- Each post in a topic window carries the author's own `user_title` and `flair_name`/`flair_url`/`flair_bg_color`/`flair_color` (plain strings; absent or null when the account has none). The class names the web theme draws titles with (`user-title--种子用户`) are **not** in the payload: the theme maps the title text onto them. linux.do's theme paints `种子用户`, `破界者` and `premium` with an animated gradient, so that list is theme knowledge a client can only copy, not read from the wire.
- Both routes accept `?username_filters={usernames}` - Discourse's own author filter (`TopicView#setup_filtered_posts`, `topics_controller` permits it on `show` and `posts`). The site keeps post 1 plus the posts written by those usernames (comma-separated, matched case-insensitively on `username_lower`) and answers with that **filtered** stream and window; `posts_count`/`highest_post_number` stay the topic's own. Paging over the filtered list is what `post_stream.stream` names, and `/t/{id}/posts.json?post_ids[]=` reads those ids like any other chunk. A filtered read is not evidence about the reader's position - `last_read_post_number` is still the topic's - so a client must not credit the poster's floors as read. linux.do's web client exposes the same filter as "only this user's posts".
- A post in a topic can be a **record** rather than something written: `action_code` (`closed.enabled`, `split_topic`, `invited_user`, or a plugin's own) says what happened and `action_code_who` whom it is about. Its `cooked` is usually empty, but a split or a moderator's note carries words. It has a `post_number` like any post and counts as read like one.
- A post the community flagged arrives with `cooked_hidden: true` and a sentence of the site's in `cooked`. `can_see_hidden_post` says whether this reader may ask for the real body, which is `GET /posts/{id}/cooked.json` -> `{"cooked": "..."}`. By default that is the author and the site's trusted groups; the site refuses everyone else.
- `POST /topics/timings` - report read progress: form fields `topic_id`, `topic_time` (dwell ms since the last report), and `timings[<post_number>]=<ms>` per floor the reader was on (also ms since the last report; numbers below 1 and above `highest_post_number` are dropped). The server **adds** what it is sent to the per-floor row, so the values are deltas, and it advances the reader's `last_read_post_number` to the highest floor the report names (what a topic list's unread counts are made of). It clamps each floor and `topic_time` to 60 000 in one request. Requires the `X-CSRF-Token` session header. Time is the reader's real reading time, counted the way Discourse's own screen-track counts it: only while the app is in front, the floor is in the viewport, and the reader has scrolled within the last three minutes; a client keeps counting only up to six minutes per floor per visit.
- `GET /t/{id}/posts.json?post_ids[]={id}` - incremental topic post chunk fetch (`post_stream.posts`). The topic view omits `suggested_topics` while `@topic_view.next_page` is present. The incremental endpoint accepts `include_suggested=true` to include top-level ranked suggestions alongside `post_stream`, using the same `SuggestedTopicSerializer` shape as a topic view. NativeDo requests this only on the final forward slice, so the read-on candidate arrives without another full topic read. Requests omitting this flag do not request suggestions; an absent or empty array means no candidate was returned.
- `GET /posts/{postId}/replies?after={postNumber}` - direct replies to one post, returned as a JSON post array. The topic-detail reply sheet starts with `after=1`, then advances using the greatest returned `post_number`; the source post's `reply_count` is the authoritative total. Fixture at `fixtures/discourse/post-replies.json`.
- `GET /search.json?q={query}&page={page}&type_filter={topic|posts}` - topic and post search. `topics[]` carries the same topic fields a feed does and `posts[]` each hit with `topic_id`, `post_number`, `topic_title`, `blurb` and the poster's `username`/`avatar_template` - what a post hit needs to open its topic at that floor. `page` counts from 1 and stops at 10; the site answers 0 with the first page too. `grouped_search_result` reports `more_topics`, `more_posts` and `more_full_page_results`, which is how a client knows there is a next page. This route always searches topics, so its `users[]`, `categories[]` and `tags[]` are empty (`Search#execute`); people come from the route below. Conditions are words of `q`: `category:{id}`, `tags:{name}`, `@{username}`, `after:{days}`. The site's `tags:` pattern reads letters, digits, `-` and `_` only, so a tag name with a dot is searched as plain words. Fixture at `fixtures/discourse/search.json`.
- `GET /u/search/users?term={prefix}&include_groups=true&limit=6` (`&topic_id={topicId}` only inside a topic) - composer-aware `@mention` autocomplete. Unlike generic search, this endpoint accepts a blank term, ranks candidates in topic context, and returns both users and mentionable groups. `topic_id` is optional outside a topic (a new topic): it is omitted rather than sent as `0`. Fixture at `fixtures/discourse/mention-users.json`. `name`, `full_name` and `flair_url` may be null. The home screen's search reads its people tab here with `include_groups=false&limit=20`.
- `GET /u/recent-searches.json` - the reader's last five searches, `{"success":"OK","recent_searches":[...]}`; `DELETE /u/recent-searches.json` clears them. Both need a session, and a site with its search log off refuses the read, which the client shows as no history. Read from the Discourse source; not captured from linux.do.
- `GET /u/{username}.json` - public profile payload; beyond the core user fields, the profile screen also reads linux.do/Discourse plugin fields `gamification_score`, `cakedate`, `total_followers`, `total_following`, `accepted_answers`, `primary_group_name`, and `last_posted_at`. The action row under the header is built from what this answer says the reader may do to the viewed user: `can_send_private_message_to_user` (私信), the discourse-follow plugin's `can_follow`/`is_followed` (关注/取消关注), `can_mute_user` with its current `muted` state (静音/取消静音), and `can_ignore_user`/`ignored` (not offered - the client has no ignore confirmation flow of its own yet). A field the site does not send leaves that action off rather than drawing a button that would fail; `location`, `website` and `website_name` are optional and become rows only when non-empty. Fixtures at `fixtures/discourse/user-profile.json` (the small shape) and `fixtures/discourse/user-profile-full.json` (a synthetic capture with the same shape, whose `can_*` fields are the ones above).
- The same route, read for the reader themselves, additionally carries `user.user_option` - the per-account preferences behind `/u/{username}/preferences/*`: `like_notification_frequency` (0 always, 1 first time and daily, 2 first time, 3 never), `notify_on_linked_posts`, `notification_level_when_replying` (Discourse's `NotificationLevels`: 1 regular, 2 tracking, 3 watching), `auto_track_topics_after_msecs` (-1 never, otherwise a duration; the site's own choices are 0, 30 s, 1/2/3/4/5/10 min), `new_topic_duration_minutes` (-1 not viewed yet, -2 since the last visit, otherwise minutes), `allow_private_messages`, `hide_profile` and `hide_presence` (with `hide_profile_and_presence`, the combined value a model callback derives from them), and the mail options `email_level` and `email_messages_level` (`UserOption.email_level_types`: 0 always, 1 only when away, 2 never), `email_digests` and `digest_after_minutes` (`DigestEmailSiteSetting`: 30, 60, 1440, 10080, 43200 or 259200 minutes; the site's single "never" choice is `email_digests` false with the frequency left alone). The settings screens read this object; the public profile of another user does not carry it. Fixture at `fixtures/discourse/user-preferences.json` (trimmed from the synthetic `user-profile-full.json` fixture).
- `PUT /u/{username}.json` - the reader updating their own preferences, the way Discourse's `users#update`/`UserUpdater` take them: every option is a **top-level form field** (not nested under `user_option`), a boolean is the string `"true"`/`"false"`, an enum its own number, and the write carries `X-CSRF-Token`. `UserUpdater::OPTION_ATTR` is the authoritative field list; the client writes `like_notification_frequency`, `notify_on_linked_posts`, `notification_level_when_replying`, `auto_track_topics_after_msecs`, `new_topic_duration_minutes`, `allow_private_messages`, `hide_profile`, `email_level`, `email_messages_level`, `email_digests` and `digest_after_minutes`; the summary row writes `email_digests` and `digest_after_minutes` in one request. The boolean columns are saved as `attributes[attribute].to_s == "true"`, so a wrong encoding silently stores `false`. A field **not** in `OPTION_ATTR` is filtered out of the permitted attributes before the updater runs - the request still answers `{"success":"OK",...}` while nothing is stored, and `hide_profile_and_presence` is such a field (the device pass caught exactly that: the write was accepted and the next read still said `false`), so the client writes `hide_profile`, the field the site's own profile switch writes, and the combined column follows. The answer is `{"success":"OK","user":{...}}`; a refused write is the usual 4xx with `{"errors":[...]}`, and the message in it is what the screen shows. Source: `app/controllers/users_controller.rb#update`, `app/services/user_updater.rb`, and the preferences controllers of the web client.
- `GET /u/{username}/summary.json` - the profile's stats block, what a Discourse profile page shows where `/u/{username}.json` carries only read time and the badge count: `user_summary.likes_given`, `likes_received`, `topics_entered`, `posts_read_count`, `days_visited`, `topic_count`, `post_count`, `time_read`, `recent_time_read`, `bookmark_count` (the last only for the reader themselves), plus `can_see_summary_stats`/`can_see_user_actions` gates and the same `badges`/`badge_types` definition arrays the badge route returns. A profile that hides its stats (a 403) is not an error state: the screen draws the fields the profile endpoint did carry. Fixture at `fixtures/discourse/user-summary.json` (trimmed from a linux.do capture of `u/momo199412/summary.json`, 2026-10-05).
- `GET /user-badges/{username}.json` - the badges granted to the reader, used by the profile's 徽章 tab: `user_badges[]` carries the grants (`id`, `badge_id`, `granted_at`, `count`) and `badges[]` the definitions (`id`, `name`, `description`, `icon`, `image_url`); the client joins them by `badge_id` and drops a grant whose definition is missing rather than drawing a nameless row. `description` is cooked HTML (a trust-level badge links the Discourse blog) and is read as text before it reaches a cell. Fixture at `fixtures/discourse/user-badges.json`.
- `GET /user_actions.json?username={username}&filter={1|4|5}&offset={offset}&limit=20` - authenticated/public user activity feed used by the profile's tabs. Filter `4` returns topics created (话题), `5` returns replies/posts (回复), `1` returns the posts the reader liked (点赞); `filter` accepts a comma-separated list, which the client does not need because each tab asks for its own. Each action may include `post_number`, `post_id`, or an action `id`; the client preserves these as floor navigation and stable row identity so same-topic replies do not collapse even when `post_number` is absent. Pagination advances from the raw server page count, not the filtered display-row count, and ends only on a raw short page; `limit` is clamped by the site at 100.
- `PUT /follow/{username}` / `DELETE /follow/{username}` - the discourse-follow plugin's follow/unfollow pair (its `config/routes.rb` draws them on the engine mounted at `/follow`, requests default to JSON, both require login and are CSRF-protected), with `X-CSRF-Token`. The answer is the plugin's `success_json`; the profile's own `is_followed` is the state, so the client flips the button and lets a later profile read win. linux.do has the plugin: `/u/{username}.json` carries `can_follow`, `is_followed` and the follower counts.
- `POST /u/{username}/preferences/revoke-auth-token` - sign one of the reader's sessions out, with form field `token_id` and `X-CSRF-Token`; answers `{"success":"OK"}`. The ids come from `user_auth_tokens[]` on the reader's own `GET /u/{username}.json` (`id`, `browser`, `os`, `device`, `location`, `seen_at`, `is_active`, plus `client_ip`, which the client never reads or shows). **Without `token_id` the same route signs out every session**, this client's included (`revoke_family_sessions!`), so the client always sends one. Revoking the session the request itself uses (`is_active: true`) raises `InvalidParameters`, so that row offers no sign-out. Source: `app/controllers/users_controller.rb#revoke_auth_token`, `app/serializers/user_auth_token_serializer.rb`.
- `PUT /u/{username}/notification_level.json` - mute or unmute a user, with form field `notification_level` (`mute` to mute, `normal` to hand them back) and `X-CSRF-Token`. The core route is `put "u/:username/notification_level" => "users#notification_level"`; `ignore` additionally requires `expiring_at` (any time `Time.zone.parse` reads; without it the site raises `InvalidParameters`), and the site's own dialog offers fixed lengths whose "forever" is a date a thousand years out. A user sits in at most one list: muting deletes an ignore, ignoring deletes a mute, and `normal` deletes both. A refusal (staff target, self, trust level) is a 4xx with the site's `notification_level.*_error` message. The profile row offers mute and reads the profile's `muted`; the privacy screen lists the reader's own `muted_usernames` and `ignored_usernames` (top-level on the reader's `GET /u/{username}.json`, beside `user_option`, with `can_ignore_users`) and mutes, ignores and lifts through this route. Source: `app/controllers/users_controller.rb#notification_level`, `app/models/ignored_user.rb`.
- `GET /topics/private-messages/{username}.json?page={page}` - the reader's private-message **inbox**, answered in the standard topic-list envelope (`topic_list.topics[]`, `users[]`, `topic_list.more_topics_url`), exactly like `latest.json`. `GET /topics/private-messages-sent/{username}.json?page={page}` is the box the reader sent, and `GET /topics/private-messages-unread/{username}.json?page={page}` only the unread ones; all three take the same zero-based `page` a feed does, and a private message in any of them carries the site's own `unread_posts`/`notification_level` like a public topic. The site answers these only for the reader themselves (an admin may read another's), so the username in the path is the session's own and is never looked up. A private message **is a topic**, so its row opens with the ordinary `GET /t/{id}.json` and a reply goes through the ordinary `POST /posts.json` with `topic_id`. Fixtures at `fixtures/discourse/private-messages.json` (inbox), `private-messages-sent.json` and `private-messages-unread.json`.
- `GET /topics/private-messages-archive/{username}.json?page={page}` - the messages the reader put away, same envelope; the site leaves them out of the inbox and sent lists until a new reply moves them back. `PUT /t/{id}/archive-message.json` puts one away and `PUT /t/{id}/move-to-inbox.json` brings it back, both with `X-CSRF-Token` and no form fields; the answer is an empty body, or `{group_name}` for a group's message. Source: `topics_controller.rb#toggle_archive_message`, `lib/topic_query/private_message_lists.rb`.
- `POST /posts.json` with `archetype=private_message`, `target_recipients`, `title` and `raw` - starts a **private message**. It is the same route a new topic takes, with the `archetype` field naming a private message and `target_recipients` (a comma-separated list of usernames) standing in for the category, which a private message does not have; the field is `target_recipients`, **not** `target_usernames`. Requires `X-CSRF-Token`. The site owns the permission check - whether the reader may message those recipients, and whether the title passes - and refuses the rest with the usual `{"errors":[...]}` 4xx (the same shape `fixtures/discourse/error-422-post.json` records), whose message is what the composer shows. The answer is the created post plus its `topic_id`, `topic_slug` and `topic_title` (`fixtures/discourse/private-message-post.json`); a client that only has a profile or an inbox to return to opens the created topic by that `topic_id`.
- `GET /new-message?username={username}` - the site's own rendered private-message composer page. The native client does **not** use it: 私信 is written on `POST /posts.json` above, so the browser is not involved and the page's session-cookie sharing is not needed. The route remains documented as what the site itself serves.
- `GET /notifications.json?username={username}&limit={limit}` - the reader's own in-app notification history, newest first. Paging is by cursor, not offset: the site rejects an `offset` parameter with a 400, and answers each page with `load_more_notifications`, a URL carrying the next boundary as `before_created_at` + `before_id` (plus `username` and `limit`); the next page is asked with exactly that pair, plus `username`, and the list ends when a page carries no `load_more_notifications` or brought no rows. The first page carries neither cursor parameter. There is no `total_rows_notifications` in the answer. Each item carries `notification_type`, `read`, `created_at`, `topic_id`, `post_number`, `slug`, `fancy_title`, a `data` object, and - for the types that have an actor - `acting_user_name` and `acting_user_avatar_template` (a `{size}` template). `user_id` is the *recipient*, never the actor: the actor is `data.display_username`, falling back to `data.original_username` and `data.username`, and the topic's title is `fancy_title`, falling back to `data.topic_title`. A notification about a post is opened at its own `post_number`; the types with no topic carry none and are opened from `data` instead, as the web's `notification-types` classes link them: chat types by `chat_channel_id` + `chat_message_id` (with `chat_thread_id` inside a thread, `chat_channel_title` absent in a direct message, and the actor in `mentioned_by_username` or `invited_by_username`), `granted_badge` by `badge_id`/`badge_slug`, `invitee_accepted` and discourse-follow's `following` (800, someone followed the reader) by the actor's profile, the consolidated likes and links by the reader's own `/u/{username}/notifications/...` page, a reminder on something other than a post by `bookmarkable_url`. In `granted_badge` and `bookmark_reminder` the username is the reader's own. `count` is people for likes and reactions but posts for the consolidated types. `data.title` is a bookmark's name in a reminder and a translation key elsewhere; a `custom` notification says what happened in `data.message` (`solved.accepted_notification`). `filter_by_types={name,name}` narrows the list to those types; the site refuses a name it does not know with a 400 and repeats the filter in `load_more_notifications`. `fixtures/discourse/notifications.json`.
- `PUT /notifications/mark-read.json` - mark the reader's own notifications read, with form field `id` (the one notification to mark, omitted to mark every one of them) and `X-CSRF-Token`. The route is Discourse's `notifications#mark_read` (its `id` parameter is optional, exactly the "all" case when absent), and it answers `{"success":"OK"}`. A refused write is the usual 4xx with `{"errors":[...]}`. The reader's unread count is the site's, so the client does not move the badge itself: it re-reads the bootstrap page's counts (guarded against a newer `/notification/{userId}` message and an account change) instead.
- `POST /message-bus/{clientId}/poll` - Discourse's live channel endpoint (the `message_bus` gem); it is the only push-like source, and the site's own web client long-polls it. The body is a form (`application/x-www-form-urlencoded`) whose field names are channel names and whose values are the channel-local id of the last message this client received there (`/latest=41&/new=7&__seq=2`), plus `__seq`, an integer that increments on every request (the server abandons a request with the same client id and a lower sequence). An id of `-1` means "no backlog, only messages published from now on" (and is also what the server stores for an id the channel never reached); `0` asks for the whole backlog, `-2` for the last message plus what follows. The client id is opaque and per-session - the web client generates 32 random hex characters - and changing it abandons the old subscriptions. The answer is a JSON array of message objects `{"global_id": <int>, "message_id": <int>, "channel": "...", "data": <channel payload>}`; `message_id` is the id a client keeps per channel and sends back next time (never `global_id`, which is the bus-wide id and is not what the poll accepts). Long polling holds the request open until a message arrives or the server's interval lapses (25 s by default), so the read timeout must exceed that; `POST .../poll?dlp=t` disables long polling and answers at once (a diagnostic probe). Headers the reference client sends: `X-SILENCE-LOGGER: true`, and `Dont-Chunk: true` when it wants one whole JSON array instead of a stream. Without `Dont-Chunk`, and when the server has chunked encoding enabled, the body is a series of JSON arrays separated by `\r\n|\r\n` (the gem escapes a literal separator inside a frame as `\r\n||\r\n`); a proxy may re-cut the HTTP chunks, so a client must split on that separator, never on transport chunks. A `429` carries `Retry-After` in seconds; the reference client waits out the greater of `Retry-After` and 15 s, and on transport/5xx failures waits a linearly growing multiple of its interval capped at 180 s. The route is Rack middleware: no CSRF token is needed, and the same cookies as the rest of the session must ride the request (`_t`/`_forum_session` decide which user-targeted messages are visible). A challenge, a logout or an outage here is only a failed poll - the poller backs off and must not start a login flow itself. Sources: `discourse/message_bus` README + `lib/message_bus/rack/middleware.rb` + `lib/message_bus/client.rb` (body formats, `dlp`, `Dont-Chunk`, separator, sequence, `/__status`), and `discourse/discourse` `frontend/discourse/app/models/topic-tracking-state.js` + `frontend/discourse/app/instance-initializers/subscribe-user-notifications.js` + `app/models/topic_tracking_state.rb` + `app/models/user.rb` for channels, ids and payloads. Device-observed on linux.do (2026-10-05, emulator + a physical phone): the site's own origin answers this route with a Cloudflare 404 (`server: cloudflare`, a 10-byte plain-text `Not Found.`) - Cloudflare fronts linux.do and does not pass `/message-bus/*` through - while `meta[name=shared_session_key]` and the preloaded `siteSettings.long_polling_base_url` name where the web client actually polls. Polling that base (a different origin) with `X-Shared-Session-Key` answers `200` with one JSON array per request (`Dont-Chunk: true` set; no `Content-Length` or `Transfer-Encoding` header observed on the responses), and the cadence is delivery-driven: while linux.do was busy, completed polls were 0.2-9 s apart, each carrying `/latest` bump messages, with the client's 100 ms floor between deliveries and no 403/429 in the run. The first configuration attempt polled the wrong base and every poll 404'd; the poller backed off 3 s, 6 s, 9 s (no storm) until the base was fixed. On this site the rendered page is a JSON `script#data-preloaded` (not a div attribute) and `topicTrackingStateMeta` named 7 channels; the preloaded `currentUser` carried `id`, `notification_channel_position`, `unread_notifications`, `unread_high_priority_notifications` and `all_unread_notifications_count` (all zero for this reader at the time), so the badge seeds from the page and then follows the channel.
- The message-bus `/__status` message is the poll's id-correction mechanism: `{"global_id": -1, "message_id": -1, "channel": "/__status", "data": {"/latest": 41, "/new": 7}}`. The server sends it immediately for every channel subscribed at `-1`, and whenever a message could not be delivered to this client (it was filtered to other users, or the client's id is ahead of the bus, in which case the client's stored id is reset and the status carries the real one). A client must adopt the values in `data` for the channels it subscribes to, even when that means moving an id backwards; otherwise it keeps asking for a position the channel never had and never receives the next messages.
- Message-bus channels this client uses: `/latest` carries `message_type: "latest"` (`topic_id` plus a `payload` of `bumped_at`, `category_id`, `archetype`, and `tags` when the site reports them) when a topic is bumped, and `muted`/`unmuted` state messages for user-targeted clients; `/new` carries `message_type: "new_topic"` when a topic is created; `/notification/{userId}` carries the reader's unread counts (`unread_notifications`, `unread_high_priority_notifications`, `all_unread_notifications_count`, plus `last_notification`, `recent`, `seen_notification_id`); `/notification-alert/{userId}` carries one per-post alert (`notification_type`, `post_number`, `topic_title`, `topic_id`, `post_id`, `excerpt`, `username`, `post_url`, `group_name`) for system notifications; `/unread/{userId}` carries the user-targeted `unread`/`read`/`dismiss_new`/`dismiss_new_posts` state messages. Channels are user/group targeted at publish time, so a subscribed client only receives what its session may see; the local linux.do client subscribes `/latest`, `/new` and `/notification/{userId}` (alert/unread channels are documented for later).
- The ids a subscription starts from are the site's own, not the client's guess: a rendered Discourse page preloads `topicTrackingStateMeta` (the site's `MessageBus.last_ids` for `/latest`, `/recover`, `/delete`, `/destroy`, `/new`, `/unread`, `/unread/{userId}`) and the `currentUser` object, whose `notification_channel_position` is `MessageBus.last_id("/notification/{userId}")`, synced just before the page is rendered. A client that has them subscribes with them and replays what arrived since the page was built; a client without them starts every channel at `-1` and takes the first `/__status` as its starting point. Only the homepage bootstrap (or a session payload that mirrors it) carries these positions - the topic/journal endpoints do not. linux.do renders the preload as a JSON `script#data-preloaded` element whose text is the object (each value a JSON string containing the object), not the older `<div id="data-preloaded" data-preloaded="...">`; a parser that only knows the div silently gets no ids, no user and no counts, which is why both shapes are read (`fixtures/discourse/home-bootstrap.html` mirrors the script shape linux.do ships). Sources: `lib/application_layout_preloader.rb`, `app/serializers/topic_tracking_state_serializer.rb`, `app/models/user.rb#sync_notification_channel_position` in `discourse/discourse`; `fixtures/discourse/message-bus-poll.json` holds the delivered-message shapes.
- `GET /session/current.json` - preferred current-user identity lookup during session restore; also the read the device-flow probe makes with a `User-Api-Key` header (status + username only)
- `GET /session/csrf` - preferred CSRF token refresh for authenticated writes; bootstrap HTML still provides a fallback hint during session restore
- `POST /user-api-key/device.json`, `POST /user-api-key/device/poll.json`, `POST /user-api-key/revoke` - User API Key device authorization (linux.do: `/login/device`); creates a device grant, polls it, and revokes the resulting key. The grant is approved in a signed-in browser and yields an encrypted User API Key, not a `_t` session. Shapes in `fixtures/discourse/user-api-key-device.json`.
- `POST /posts.json` - authenticated topic reply/create post with form fields `topic_id`, `raw`, optional `reply_to_post_number`, and `X-CSRF-Token`. With `title` and `category` (a category id) instead of `topic_id` the same route starts a **new topic**: the site creates it with the post as its first floor, and answers with that post (`id`, `post_number` 1, plus the site's own `topic_id`, `topic_slug` and `topic_title`, which a client that only refreshes its list does not need). Tags travel by id as repeated `tags[][id]`; plain names are deprecated. A title, a category and a non-empty `raw` are all required, and some categories want tags; the site refuses a missing or rejected one with 422 and the same `errors` array the rest of the API answers a refused write with (`{"errors":["标题过短（最少 15 个字符）"],"error_type":"invalid_parameters"}`, fixture at `fixtures/discourse/error-422-post.json`), and the message in it is what the composer shows the reader - a status line is not something a reader can act on. A write the site takes but holds for review (its approval queue, for a reply, a new topic or a private message alike) is a **200** with `{"action":"enqueued","success":true,"pending_post":{...}}` and no post fields: it is an accepted write, never a failure to send again. Source: `app/serializers/new_post_result_serializer.rb`; fixture at `fixtures/discourse/post-enqueued.json`.
- `GET /posts/{id}.json` - one post on its own, the reader's own post read. Discourse's `posts#show` renders it through `render_post_json` (a bare `PostSerializer`, `add_raw: true`), so the answer is a **bare** post object - the same shape `posts/by_number` answers - and, unlike a topic window, it carries the site's `raw` markdown. That raw is the only thing an edit may open on; the cooked body is never turned back into markdown by a client. The same payload carries the site's own authorship and permissions: `yours` (`scope.user == object.user`), `can_edit` (`Guardian#can_edit?`), `can_delete` (`Guardian#can_delete?`), `can_recover` (`Guardian#can_recover_post?`) and `deleted_at`. A deleted post is visible to staff (and, for the topic, a category group moderator) and, for the deletion window, to its own author; another reader gets a 404. That is the failure a readback after a delete can hit, and the client treats it as an unrefreshed row (it offers a reload) rather than a refusal. Fixture at `fixtures/discourse/own-post.json`.
- `GET /posts/by_number/{topicId}/{postNumber}.json` - one post addressed by its floor instead of its id; the same bare post object as `GET /posts/{id}.json`.
- `GET /emojis.json` - the site's emoji catalog, custom groups included: an object whose keys are group names and whose values are arrays of `{name, url, group}`.
- `PUT /posts/{id}.json` - edits the reader's own post. `posts#update` **requires** a `post` parameter and reads `post[raw]` (the new markdown) and optional `post[edit_reason]` and `post[original_text]`; with the latter the site compares it to the post's current markdown and refuses with 409 when somebody changed the post meanwhile, so the client always sends the markdown the edit was written over. It carries `X-CSRF-Token` like every other write. The answer is `{"post": {...}}` - **wrapped**, unlike `show` - and that post is the site's new cooked body and refreshed permissions, which is what the row is rebuilt from (a client must not derive cooked from raw itself). A refused edit is the usual 4xx with `{"errors":[...]}`. Fixture at `fixtures/discourse/post-update-response.json`.
- `DELETE /posts/{id}.json` - deletes the reader's own post, with `X-CSRF-Token`. Discourse's `posts#destroy` calls `render body: nil`, so a successful delete is **204 with no body**; there are no permissions in it, so the client does not guess them. It re-reads `GET /posts/{id}.json` and draws the post the server actually keeps (a soft-deleted post is readable by its own author during the deletion window - the same window the web client offers them a restore). If that readback fails, the delete still landed: the client keeps the row it has and offers a full reload rather than reporting a refusal or replaying the delete. A refused delete (the site will not delete it) is `403`/`429` with the usual `errors` array.
- `PUT /posts/{id}/recover.json` - undeletes a post the reader may recover (`Guardian#can_recover_post?`), with `X-CSRF-Token`. `posts#recover` answers through `render_post_json`, so the recovered post is a **bare** post object like `show`. Fixture at `fixtures/discourse/post-recover-response.json`.
- `POST /uploads.json` - authenticated media upload as the web composer sends it: `multipart/form-data` with the file part named `file`, `upload_type=composer`, `synchronous=true` (so the answer carries the id and URL instead of the asynchronous upload's empty acknowledgement), and `X-CSRF-Token`. The answer's `url` is what a post embeds (absolute, or a path to resolve against the base URL) plus `original_filename`, `width`, `height`, `extension`, `short_url` and `human_filesize`; fixture at `fixtures/discourse/upload-response.json`. `width` and `height` are **null** for anything that is not an image or a video (a `.zip`, a `.pdf`), so a client that reads them must treat them as optional - a non-nullable number there fails the decode of a good 200 response. What the client inserts for the upload is the site's own markdown, chosen by the *file's* kind the way the server chooses it (`FileHelper.is_supported_image?`) and pointed at the answer's `short_url`, which is what the site's own composer inserts: an image or video becomes `![name|WxH](upload://xxx.png)` (`|WxH` from the answer's `width` and `height`, and dropped when either is missing or zero, which is what the site does for a file whose dimensions it could not read), anything else becomes `[name|attachment](upload://xxx.zip) (12.3 KB)`. The lowercase `|attachment` marker is what makes the cook emit `<a class="attachment" href="...">name</a>` (the marker is read from the link's label, and the size text is cosmetic, supplied from `human_filesize`), and the cook resolves `upload://` to the upload's own URL on the server. A site that answers without a `short_url` falls back to the answer's `url`, resolved against the base URL, which cooks to the same link; fixtures at `fixtures/discourse/upload-response.json` (image) and `fixtures/discourse/upload-response-attachment.json` (a file the site will not render inline).
- `POST /bookmarks.json` - authenticated post bookmark create with form fields `bookmarkable_id` (the post's id), `bookmarkable_type=Post`, `auto_delete_preference`, and `X-CSRF-Token`. The answer is the site's own acknowledgement - `{"success":"OK","id":<bookmark id>}` and nothing else: the bookmark's fields are not in it, so a client that needs them reads them off the post (below) or re-lists.
- `DELETE /posts/{id}/bookmark` - authenticated post bookmark removal with `X-CSRF-Token`; the answer is `{"success":"OK","topic_bookmarked":false}`.
- `PUT /t/{id}/bookmark.json` - authenticated topic bookmark create (Discourse's `topics#bookmark`), `X-CSRF-Token` only, no body. A topic's bookmark has no single id the client keeps: the topic payload's own `bookmarked` is the state, and the undo is the route below.
- `PUT /t/{id}/remove_bookmarks.json` - authenticated topic bookmark removal (Discourse's `topics#remove_bookmarks`), `X-CSRF-Token` only, no body; drops the reader's bookmarks on the topic.
- `DELETE /bookmarks/{id}.json` - authenticated removal of one bookmark by the bookmark's own id (Discourse's `bookmarks#destroy`), `X-CSRF-Token` only; the answer is `{"success":"OK","topic_bookmarked":...}`. The bookmark list removes every row this way, because a row may be a whole topic or a chat message and its `bookmarkable_id` is then no post's.
- `PUT /bookmarks/{id}.json` - sets a bookmark's `name` and `reminder_at` (an ISO 8601 instant) with form fields and `X-CSRF-Token`; the answer is `{"success":"OK"}`. Both are written whatever the request holds, so a field left out is **cleared**: a client that changes only the reminder sends the `name` it read back, and clears a reminder by leaving `reminder_at` out. Without `auto_delete_preference` the site applies the reader's own preference. A time in the past or more than ten years ahead is a 400 with `errors`.
- `PUT /t/{id}.json` - changes a topic the reader may edit (`details.can_edit` on the topic read), as a **JSON** body with `X-CSRF-Token`: `title`, `category_id`, `tags: [{id, name}]`, and `original_title` / `original_tags` as the reader saw them, which the site refuses with 409 when they no longer match. JSON is required because the ids in `original_tags` are compared as numbers and a form carries strings. What is left out stays; `tags: []` removes them all. The answer is `{"basic_topic": {"title", ...}, "tags": [...]}`, and the title may have been cleaned up. A private message has a null `category_id`.
- `GET /posts/{id}/revisions/latest.json`, `GET /posts/{id}/revisions/{number}.json` - one edit of a post, for a reader whose post says `can_view_edit_history`; numbers start at 2. Page with `previous_revision` / `next_revision` (null at either end) and show `current_version` of `version_count`, which count only what this reader may see. `body_changes.inline_markdown` is HTML: a `span` per unchanged line, `del` and `ins` for changed ones, and a `span` inside those around the words that differ. `title_changes.inline` comes with every edit of a first post, changed or not. `tags_changes` and `category_id_changes` hold `previous` and `current`. A hidden edit, or one too large to compare, comes without changes. Fixture at `fixtures/discourse/post-revision.json`.
- `GET /drafts.json?offset={offset}&limit={limit}` - the reader's unsent text on the site, last changed first, at most 50 at once. `data` is the web composer's own JSON **as a string** (`reply`, `action`, `title`, `categoryId`, `tags`, `recipients`, `postId`, `original_text`, and fields a client must keep as they are). `draft_key` starts with `new_topic` or `new_private_message` (the web appends a timestamp) or is `topic_{id}`; `title` is the topic's, so it is null for the first two. Fixture at `fixtures/discourse/drafts.json`.
- `POST /drafts.json` - saves one with form fields `draft_key`, `sequence`, `data` and `X-CSRF-Token`; a `sequence` older than the site's is a 409 and saves nothing.
- `DELETE /drafts/{draft_key}.json?sequence={sequence}` - removes one, with `X-CSRF-Token`. It answers success even when the sequence is stale and nothing was removed. Creating a post through a session removes the draft of its topic (`topic_{id}`), but not a `new_topic...` one unless its key was sent along.
- `POST /t/{id}/notifications.json` - set the reader's own notification level for one topic: form field `notification_level` (`0` mute, `1` regular, `2` tracking, `3` watching) and `X-CSRF-Token`. Discourse's `topics#notifications` route is a `POST` (its `topic_set_user_notification_level` helper POSTs `/t/{id}/notifications`), and it answers `{"success":"OK"}`; the level the reader currently has is `details.notification_level` on the topic read. A refused write is the usual 4xx with `{"errors":[...]}`, and the client keeps the level it had.
- `GET /u/{username}/bookmarks.json?page={page}&limit={limit}` - the reader's own bookmarks, newest first (pinned ones first), `page` from 0 and `limit` at most 20. The site answers it for the reader themselves only (`can_see_bookmarks?` is "is me", admins excepted). A page with rows arrives as `user_bookmark_list.bookmarks[]` plus `more_bookmarks_url` when there are more; a page the filtered list has nothing for is a bare `{"bookmarks":[]}` with **no wrapper at all** - and an empty answer carries no `more_bookmarks_url`, so it is the end of the list. Pages are offsets: removing rows moves every later one up, so a client that removed some re-reads the page they moved to. A post bookmark carries `id`, `created_at`, `bookmarkable_id` (the post's id), `bookmarkable_type`, `topic_id`, `linked_post_number` (the post's floor in the topic), `title`/`fancy_title`, `excerpt`, `slug`, `highest_post_number` and an embedded `user` (`username`, `name`, `avatar_template`); `deleted`/`hidden` mark rows whose post or topic is gone. Fixture at `fixtures/discourse/user-bookmarks.json`.
- A post's own payload carries the reader's bookmark state: `bookmarked` always, and `bookmark_id`/`bookmark_name`/`bookmark_reminder_at`/`bookmark_auto_delete_preference` when it is true. `bookmarked` is the viewer's own state, so a post the reader has bookmarked says so on the next read of the topic.
- `PUT /polls/vote` - authenticated poll vote with form fields `post_id`, `poll_name`, `options[]`, and `X-CSRF-Token`; the discourse-poll engine registers this route as `PUT` (not `POST`). `options[]` carries the option **digest** (`polls[].options[].id`), not the option's position or its HTML; a `ranked_choice` poll sends `options[0][digest]=<digest>` with `options[0][rank]=<n>` for every option of the poll, `0` for one the reader left out (fixtures `post-poll-ranked.json`, `poll-vote-ranked-response.json`). Response body is `{ "poll": {...}, "vote": ["<option_id>", ...] }` with the updated poll and the current user's normalized selection (`{digest, rank}` objects for `ranked_choice`). The `vote` array is where a `regular` poll's answer carries the reader's own selection, so a client that keeps its poll data up to date from this response does not have to re-read the topic to know what it voted for; `multiple` polls also merge a per-option `chosen` (the same selection again) and `ranked_choice` merges the per-option `rank`, but the option serializer itself only emits `{id, html, votes}`. Fixture at `fixtures/discourse/poll-vote-response.json`.
- `DELETE /polls/vote` - authenticated poll vote retraction with form fields `post_id`, `poll_name`, and `X-CSRF-Token`; allowed when the poll is open, the topic/post is still active, the user can post in the topic, and (if configured) the user belongs to the poll’s allowed groups. Discourse web UI also retracts on single-choice re-tap of the selected option. Its response body is `{ "poll": {...} }` with no `vote` key (the reader's selection is gone by definition).
- `PUT /checklist/toggle` - the checklist plugin's `checkboxes#toggle`, a **JSON** body with `X-CSRF-Token`: `post_id`, `toggles: [{checkbox_index, checkbox_source?, checkbox_count?, checked}]`, `expected_raw`, `expected_updated_at` and a `mutation_id` (up to 100 chars). `checkbox_index` counts every `span.chcklst-box` in the cooked body in document order, except those inside an attributed `aside.quote` (`data-username`/`data-post`/`data-topic`); inline and permanent boxes are counted. `checkbox_source` is the box's `data-chk-src` (`line:column`); without it `checkbox_count` (that total) is required. The site checks `can_edit` (403), then compares `expected_raw` and `expected_updated_at` (millisecond precision) with the stored post; a mismatch is `409` with `{errors, raw, updated_at, retryable}`. A permanent box is `422`, and the plugin is rate-limited to 60 toggles a minute. Success answers `{cooked, raw, revised, updated_at, version, last_editor_id}`. The client reads `GET /posts/{id}.json` for the baseline and re-reads it after the write. Source: discourse `plugins/checklist` (`checkboxes_controller.rb`, `toggle_checkbox.rb`, `checklist.js`).
- `GET /polls/voters.json?post_id={id}&poll_name={name}&option_id={option}&page={page}&limit={limit}` - public poll voter list. `option_id` is optional; pagination is independently partitioned per option, `page` starts at 1, and `limit` is clamped to 1..50. The response has no total/has-more field and omits an option key on an exhausted page, so the client uses the poll option's own vote count and page size to determine completion. Regular/multiple/ranked polls return an option map; number polls return a flat array and require a separate DTO path before native voter-list support. Fixture at `fixtures/discourse/poll-voters.json`.
- `GET /discourse-reactions/posts/{id}/reactions-users.json` - public reaction-user groups. Optional `reaction_value={id}` limits the response to one reaction. The current discourse-reactions controller does not support `offset`, `limit`, or a cursor and caps each returned group to its most recent 27 users while preserving the group-wide `count`; fixture at `fixtures/discourse/reaction-users.json`. Clients must not present the returned `users` array as a complete list when `count > users.size`.
- `GET /site.json` `post_action_types[]` - the site's reasons for reporting, custom ones included: `id`, `name_key`, `name` (may hold `%{username}`), HTML `description`, `is_flag`, `enabled`, `require_message`, `position`. Fixture at `fixtures/discourse/site-report-reasons.json`.
- `POST /post_actions.json` - reports a post: form fields `id` (the post's), `post_action_type_id`, `message` (at most 500 characters, for a reason with `require_message`) and `X-CSRF-Token`. What this reader may report a post for is its own `actions_summary[]` entries with `can_act` (id `2` is the like). The answer is the bare post; its `actions_summary` is what is still open.
- `POST /chat/api/channels/{channel}/messages/{message}/flags` - reports a chat message: `flag_type_id`, `message` and `X-CSRF-Token`; four a minute. The channel's `meta.can_flag` says whether reporting is possible there, and a message's `available_flags[]` lists the `name_key`s this reader may use. A MessageBus message is serialized for nobody and carries none, so the client reads the message again before offering reasons.
- discourse-boosts (short notes on a post, linux.do runs it): a topic's posts carry `boosts[]` (`id`, `cooked`, `can_delete`, `can_flag`, `user` with `username`/`name`/`avatar_template`), oldest first, and `can_boost`, which is false once the reader has boosted the post or it holds 50; both are absent on a site without the plugin. `POST /discourse-boosts/posts/{post_id}/boosts` with form field `raw` and `X-CSRF-Token` creates the reader's boost and answers the bare boost object (no root key); the plugin refuses more than 16 visible characters (each `:shortcode:` or grapheme is one) or more than 5 emoji with a 400, a second boost by the same reader with a 422, and allows 5 creates a minute. `DELETE /discourse-boosts/boosts/{id}` with `X-CSRF-Token` answers 204 with no body. A boost notification is type `43` with `data.display_username`, `display_name`, `boost_raw` and `topic_title`.
- `GET /` - homepage HTML used for bootstrap parsing and WebView fallback

## Native topic navigation and scoped search

Topic search uses `GET /search.json` with `q=<words> topic:<topicId>`, `type_filter=posts` and
`page` from 1. The client keeps only results for that topic with positive `post_number`,
deduplicates floors across pages and honours `grouped_search_result.more_posts`. An empty query
does not request a search, and an entered `topic:` override is refused rather than widening the scope.

Share/copy links use `/t/<topicId>/<post_number>` for a floor, not the post's global `id`.
Accepted topic paths are `/t/<id>`, `/t/<id>/<floor>`, `/t/<slug>/<id>` and
`/t/<slug>/<id>/<floor>`. Ids and floors must be positive and fit their types. Scheme, host and
port must match the configured origin; userinfo and extra path components are rejected. A VIEW
intent received while anonymous or signed out stays pending until login completes, preserving its floor.

A rate limit answers `429` with `Retry-After` in seconds. Discourse's own limits also send
`{errors: ["…请等待 3 小时后再试。"], error_type: "rate_limit", extras: {wait_seconds, time_left}}`, whose
message already names the wait; a limit from the web server is plain text, so only the header does.

Reaction toggles use `PUT /discourse-reactions/posts/{postId}/custom-reactions/{reactionId}/toggle.json`
with `X-CSRF-Token`. The picker offers only the topic's `valid_reactions`. The answer is the bare post
with its new `reactions`, `reaction_users_count` and `current_user_reaction`, serialized without its
topic view, so it lacks fields such as `bookmarked`: the client takes only the reactions from it and
redraws that floor. A failed toggle remains an error. Reading the users of a chip requests the groups
from `reactions-users.json`, selects that reaction's group locally and never issues a toggle. The
group's `count` is the total, not the returned array length, and a smaller array is labelled as a subset.

## Native offline reads

The active `:nativedo` client is network-first. Successful authenticated reads of latest/category/tag,
new/unread topic lists, topic windows and incremental post chunks are persisted as wire DTO JSON.
Keys include the configured site, authenticated username and exact route/page/window/chunk - and,
for a chunk, whether it asked for the site's suggestion (`include_suggested`), so a suggestion-bearing
answer is never served for, or written over by, the same slice read without it. Session
generation is an in-flight fence, not a persisted key, so the same reader can reuse the cache after
process recreation. Anonymous or expired sessions cannot fill or use it. Explicit logout and
server-proven logout clear the store, and an old response cannot repopulate it afterward.

Only a transport IOException may fall back to the exact cached read. HTTP refusals, Cloudflare
challenges, session changes and malformed successful responses never become cache hits. Cache
misses retain the original failure. The store retains at most 40 payloads and 1,000,000 UTF-8 payload
bytes; it is a recent-reading cache, not an offline download of every topic or media file.

Cached screens keep an offline subtitle and a retry action. Cached topic content cannot authorize
reply, bookmark, reaction, vote, edit, delete, recover or notification-level writes; draft text is
retained. A live replacement window clears that restriction, not merely starting a retry or
appending a live chunk to older cached rows. Existing read-position reporting remains separate from
content mutations. Private-message lists and notification lists are not cached by this feature.

MessageBus remains foreground long-polling. This client does not claim OS-level background push
delivery: no native subscription bridge or push gateway is configured. While the app is away a
periodic job reads the first page of `GET /notifications.json` with `Discourse-Present: false`.
Discourse moves the reader's last-seen time on an XHR request only when that header is `true`, so
the check does not make the reader look online.

## Discourse Chat

NativeDo's `:nativedo` client reads the discourse-chat plugin's public (category) channels, the
reader's direct messages, and their conversations. A **public channel** is a `Category` chatable; a
**direct message** is a `DirectMessage` chatable, listed only by `me/channels` and opened by
`direct-message-channels`. Once open, a direct message is read, written, uploaded to and marked
read through exactly the same channel routes as a public one. The plugin is optional: when it is absent, or the
reader may not see a channel, the routes answer the ordinary 403/404 and the screen says so. All of
these require a session; there is no anonymous chat read here.

Source (pinned to discourse main at the time of writing):

- `plugins/chat/config/routes.rb`
  <https://github.com/discourse/discourse/blob/main/plugins/chat/config/routes.rb>
- `plugins/chat/app/controllers/chat/api/channels_controller.rb`
  <https://github.com/discourse/discourse/blob/main/plugins/chat/app/controllers/chat/api/channels_controller.rb>
- `plugins/chat/app/controllers/chat/api/channel_messages_controller.rb`
  <https://github.com/discourse/discourse/blob/main/plugins/chat/app/controllers/chat/api/channel_messages_controller.rb>
- `plugins/chat/app/controllers/chat/api/channels_current_user_membership_controller.rb`
  <https://github.com/discourse/discourse/blob/main/plugins/chat/app/controllers/chat/api/channels_current_user_membership_controller.rb>
- `plugins/chat/app/controllers/chat/api/channels_read_controller.rb`
  <https://github.com/discourse/discourse/blob/main/plugins/chat/app/controllers/chat/api/channels_read_controller.rb>
- `plugins/chat/app/controllers/chat/api/current_user_channels_controller.rb`
  <https://github.com/discourse/discourse/blob/main/plugins/chat/app/controllers/chat/api/current_user_channels_controller.rb>
- `plugins/chat/app/controllers/chat/api/direct_messages_controller.rb`
  <https://github.com/discourse/discourse/blob/main/plugins/chat/app/controllers/chat/api/direct_messages_controller.rb>
- `plugins/chat/app/serializers/chat/structured_channel_serializer.rb`
  <https://github.com/discourse/discourse/blob/main/plugins/chat/app/serializers/chat/structured_channel_serializer.rb>
- `plugins/chat/app/serializers/chat/direct_message_serializer.rb`
  <https://github.com/discourse/discourse/blob/main/plugins/chat/app/serializers/chat/direct_message_serializer.rb>
- `plugins/chat/app/services/chat/create_direct_message_channel.rb`
  <https://github.com/discourse/discourse/blob/main/plugins/chat/app/services/chat/create_direct_message_channel.rb>
- `plugins/chat/plugin.rb` (`can_chat_user` on the user card and profile)
  <https://github.com/discourse/discourse/blob/main/plugins/chat/plugin.rb>
- `plugins/chat/app/serializers/chat/channel_serializer.rb`
  <https://github.com/discourse/discourse/blob/main/plugins/chat/app/serializers/chat/channel_serializer.rb>
- `plugins/chat/app/serializers/chat/messages_serializer.rb`
  <https://github.com/discourse/discourse/blob/main/plugins/chat/app/serializers/chat/messages_serializer.rb>
- `plugins/chat/app/serializers/chat/message_serializer.rb`
  <https://github.com/discourse/discourse/blob/main/plugins/chat/app/serializers/chat/message_serializer.rb>
- `plugins/chat/app/services/chat/list_channel_messages.rb`
  <https://github.com/discourse/discourse/blob/main/plugins/chat/app/services/chat/list_channel_messages.rb>
- `plugins/chat/app/services/chat/create_message.rb`
  <https://github.com/discourse/discourse/blob/main/plugins/chat/app/services/chat/create_message.rb>
- `plugins/chat/app/services/chat/publisher.rb`
  <https://github.com/discourse/discourse/blob/main/plugins/chat/app/services/chat/publisher.rb>

- `GET /chat/api/channels.json?limit=25&offset=N` - the public channels the reader can see, in the
  site's own order (`LOWER(chat_channels.name)`), one page at a time. The envelope is
  `{channels:[...], meta:{load_more_url}}`; the site appends `load_more_url` with `offset` advanced
  by `limit` on **every** page, so its presence is not an end-of-list signal - the end is a page
  that carries no channel the client has not drawn. Each channel
  carries `id`, `title`, `slug`, optional `description`, `status` (`open` / `read_only` / `closed`
  / `archived`), `memberships_count` (the site's own `user_count`), the last message under
  `last_message` (its `id`, `message`, `cooked`, `created_at` and `user`, from
  `Chat::LastMessageSerializer`), the reader's `current_user_membership` (present only when they are
  a member; `following` and `last_read_message_id`), and `meta` with `can_join_chat_channel` and
  `message_bus_last_ids` (`channel_message_bus_last_id` always, `new_messages` when the reader is
  not anonymous). Direct-message channels are excluded by the fetcher
  (`Chat::ChannelFetcher.secured_public_channels`, `include_archives: true`). Fixture at
  `fixtures/discourse/chat-channels.json`.

  Failure semantics for this route (what `Chat::Api::ChannelsController#index` and
  `Chat::BaseController` answer, and what the client shows):

  - anonymous, or a session the site does not accept - `403`
    with `error_type: "not_logged_in"`;
    the client treats it as the session layer's own answer, not as chat's;
  - the route is absent (chat plugin off, public-channel API not mounted) - `404`; the client names
    this "站点没有提供聊天频道" and reads again on tap, without opening the login WebView;
  - the reader may not see chat - `403` with an `invalid_access`/permission body; the client shows
    its refusal state with a retry, and the session stays;
  - an answer that is not the envelope above (an HTML page from a proxy, a different JSON shape) -
    the client names the malformed answer rather than a network outage;
  - a challenge page, a 429 and a transport failure stay the session/transport states they already
    were (verification, rate limit, retry). The session boundary recognizes a challenge through
    `cf-mitigated: challenge` or the challenge HTML on a 403/429/503; a challenge page served with
    `200` is not detected there today and reads as the malformed-answer state, not as a logout.

- `GET /chat/api/me/channels.json` (`current_user_channels#index`, `Chat::StructuredChannelSerializer`)
  - the reader's own channels: `{public_channels:[...], direct_message_channels:[...],
  tracking:{channel_tracking:{"<id>":{unread_count, mention_count, watched_threads_unread_count}},
  thread_tracking}, meta, unread_thread_overview, has_threads}`. `public_channels` are only the
  channels the reader follows; the full public list stays `channels.json`. Each entry is the channel
  serializer above plus `chatable_type` and `chatable`. A direct message's `chatable` is
  `{group, users:[...]}` (`Chat::DirectMessageSerializer`): the other members as
  `ChatableUserSerializer` entries (`id`, `username`, `name`, `avatar_template`), with the reader
  left out unless they are alone in it; its `title` is the site's own label (the usernames) and its
  `slug` is null. The reader is always a member, so `current_user_membership` is present. A
  link-only last message's `cooked` is a whole onebox block; its `excerpt` is the plain text a list
  row shows. Unread counts live only in `tracking`, keyed by the channel id as a string; the
  channel objects carry none. The client lists direct messages newest first (`last_message.created_at`)
  above the public channels and applies the tracked unread count to every row; a failure of this
  route leaves the public list working. `global_presence_channel_state` may also be present and is
  not read. Fixture at `fixtures/discourse/chat-my-channels.json`.
- `POST /chat/api/direct-message-channels.json` (`direct_messages#create`) - form fields
  `target_usernames[]` (or `target_groups[]`), optional `name`, and `upsert`; requires
  `X-CSRF-Token`. With `upsert=true` an existing direct message with exactly those members is
  answered instead of a new one, which is what the profile's 聊天 action sends. The answer is
  `{channel:{...}}` in the channel serializer's shape. Refusals carry the site's own reason:
  `400` for too many members or `chat.errors.invalid_direct_message`, and a `json_error` body when
  the reader's or a recipient's settings refuse direct messages; an unknown user is `404`. Whether
  to offer the action at all is the profile's `can_chat_user` (both sides have chat enabled, the
  reader may direct-message, and the recipient allows it); the site still decides on the write.
  Fixture at `fixtures/discourse/chat-direct-message-channel.json`.
- `GET /chat/api/channels/{id}.json` - one channel, the same serializer, answered as `{channel:{...}}`
  with the reader's own `current_user_membership` and `meta`; `channels#show` first runs
  `guardian.ensure_can_join_chat_channel!`, so a channel the reader may not see is a 403/404 rather
  than an empty channel. Fixtures at `fixtures/discourse/chat-channel.json` (joined) and
  `fixtures/discourse/chat-channel-unjoined.json` (visible but not a member).
- `GET /chat/api/channels/{id}/messages.json?page_size=50[&target_message_id=...][&direction=past|future][&fetch_from_last_read=true]`
  - one window of a channel's messages, answered as
  `{messages:[...], tracking:{...}, meta:{target_message_id, can_load_more_past, can_load_more_future}}`.
  With no `target_message_id` and no `fetch_from_last_read`, the site answers the newest window;
  with a target and `direction=past` it answers
  before it, `direction=future` after it. **`fetch_from_last_read=true` overrides
  `target_message_id`** with the membership's `last_read_message_id`, so a client that wants a
  specific anchor must not send it. `page_size` is clamped to 50
  (`Chat::Api::ChannelMessagesController::MAX_PAGE_SIZE`). Each message carries `id`, `message`
  (the raw markdown), `cooked` (the site's rendered HTML - the client never cooks `message`
  itself), `created_at`, `chat_channel_id`, the author under `user` (`id`, `username`, `name`,
  `avatar_template`), and `in_reply_to` (the target's `id`, `cooked`, `excerpt` and `user`) when the
  message answers another. Fixtures at `fixtures/discourse/chat-messages.json` and
  `fixtures/discourse/chat-messages-sent.json` (a window anchored at a just-sent message). The
  client starts at the newest window, keeps the site's chronological order and follows
  `can_load_more_past` for older history with overlap deduped by message id. A target without
  `direction` includes the target (up to 25 messages each side, each flag true when its side
  filled); `past` and `future` exclude it. A paginated read sets **only its own direction's flag**
  (`Chat::MessagesQuery.query_paginated_messages` leaves the other `nil`), so the client updates
  only that one. A window read around a reply's original with `can_load_more_future` is not the
  live tail: the client pages forward with `direction=future` from its last message.
- `POST /chat/api/channels/{id}/memberships/me.json` - joins the channel; `channels_current_user_membership#create`
  takes no body, runs `guardian.ensure_can_join_chat_channel!`, and answers
  `{membership:{following,last_read_message_id}}`. Requires `X-CSRF-Token`. A site that will not let
  this reader join answers the usual 403/4xx. Fixture at `fixtures/discourse/chat-membership.json`.
- `POST /chat/{id}.json` - sends one message. This is the **chat controller route, not
  `chat/api/...`** (`post "/:chat_channel_id" => "api/channel_messages#create"`); the form fields are
  `message` (required unless uploads), optional `upload_ids[]`, `in_reply_to_id` and `staged_id`, and it requires
  `X-CSRF-Token`. The answer is an acknowledgement only - `{success:"OK", message_id:<id>}` - **not
  the cooked message**. The client draws a plain text message at once as a sending bubble under a
  local id, swaps in the accepted id on success, and takes the cooked body from the channel's live
  `/chat/{id}` push; without a live channel (or for uploads) it reads the accepted id back with the
  messages route. A readback that fails keeps the accepted id rather than replaying the write, and a
  refused write withdraws the bubble and restores the text. Fixture at `fixtures/discourse/chat-message-sent.json`.
- Chat uploads - a recording or a picked file - first use the same `POST /uploads.json` multipart
  route as forum uploads, but with `upload_type=chat-composer`, `synchronous=true` and no
  `channel_id`. The `file` part carries the reader's own display name, not the cache copy's name.
  The resulting upload ID is referenced by `upload_ids[]` above; an upload alone sends nothing, and
  the site checks ownership again on the message write. The server enforces upload ownership,
  extensions and `chat_allow_uploads`; a successful local upload or recording does not prove the
  site will accept it.
  A received message carries `uploads[]` metadata alongside its cooked `<audio>`; fixture at
  `fixtures/discourse/chat-messages-audio.json`. Forum audio instead inserts
  `![name|audio](upload://...)` into post raw, using `upload_type=composer`; `.m4a` is audio,
  while `.mp4` is video under the site's extension-based classification.
- `PUT /chat/api/channels/{id}/read.json` - advances the reader's own last-read position; the form
  field is `message_id` and it answers `{success:"OK"}`. Requires `X-CSRF-Token`. Fixture at
  `fixtures/discourse/chat-read.json`.
- `PUT /chat/api/channels/{id}/notifications-settings/me.json`
  (`channels_current_user_notifications_settings#update`) - the reader's own settings for one
  channel; form `notifications_settings[muted]`. Without `muted_until` a mute lasts until it is
  undone. Answers `{membership:{...}}` with `muted`, which `me/channels` also carries on each
  channel's `current_user_membership`. Requires `X-CSRF-Token`.
- Message writes beyond sending (plugin `config/routes.rb`, `chat_controller#react`,
  `api/channel_messages#update/destroy`), each with `X-CSRF-Token`:
  `PUT /chat/{channel}/react/{message}.json` with form `emoji` and `react_action` `add`/`remove`;
  `PUT /chat/api/channels/{channel}/messages/{message}.json` with form `message`;
  `DELETE /chat/api/channels/{channel}/messages/{message}.json`. Messages carry
  `reactions[]` (`emoji`, `count`, `reacted`) and `edited`; the channel's `meta` carries
  `can_delete_self`, `can_delete_others` and `user_silenced`. Editing is the author's own
  (or an admin's); the site re-checks every write.
- Typing presence is Discourse's core presence backend, not a chat route: `GET /presence/get` and
  `POST /presence/update` (`config/routes.rb`, `app/controllers/presence_controller.rb`,
  `lib/presence_channel.rb`). `GET /presence/get?channels[]=/chat-reply/{id}` takes a required
  array of full channel names (at most 50) and answers an object keyed by each name: either a
  `PresenceChannelStateSerializer` state - `count`, `last_message_id` (the message-bus position a
  subscriber starts from) and `users` (`BasicUserSerializer` entries) - or `null`, which is the
  site's answer both for a channel this reader may not view and for a name it does not know. A
  `count_only` channel omits `users` entirely, so its count is not a list.
  `POST /presence/update` is the write: `client_id` (an opaque per-client random id, the web
  client's are 32 hex characters), `present_channels[]`, `leave_channels[]` and `X-CSRF-Token`; it
  requires a session, answers `{name: true|false}` for the present channels it looked at (`false` =
  this reader may not enter that channel, and an absent name is not a verdict) and `{}` for a
  leave, and limits one reader to 20 requests per 10 s. Presence expires after
  `PresenceChannel::DEFAULT_TIMEOUT` (60 s), so a client that stays present must re-announce
  (the web client's interval is 30 s, throttled to one update per second); a leave only ever
  removes presence, so it is safe even when the session moved on.
  Presence deltas ride the message bus at `/presence/chat-reply/{id}` (the chat plugin registers
  the `chat-reply` prefix; its `Chat::PRESENCE_REGEXP` also accepts a `/chat-reply/{id}/thread/{id}`
  form this client does not use): `{entering_users:[...], leaving_user_ids:[...]}`, or
  `{count_delta:n}` for a `count_only` channel. Message ids on a channel are contiguous; a skipped
  id means the client cannot know who entered or left in between, so the site's own client re-reads
  `/presence/get` instead of guessing. The reader's own visibility switch is
  `current_user.user_option.hide_presence` in `GET /session/current.json` (the session's own
  `user_option` object, not a profile read); the site's chat composer announces only when it is
  explicitly `false`, and a missing option is not permission. Neither request carries the
  composer's text, and these routes are separate from the chat plugin's `/chat/online` presence
  channel.
- A topic's own repliers are the same backend, under the `discourse-presence` plugin's channels
  (`plugins/discourse-presence/plugin.rb`; `presence_enabled`, default on). The reply channel is
  `/discourse-presence/reply/{topicId}`: the web client subscribes to it at the topic footer (avatars
  and "正在回复...") and enters it from the reply composer. Its permission is the topic's own: a
  private message allows the topic's users and groups plus staff, a secure category its secure
  groups plus admins, and a public topic trust level 0. The plugin also registers
  `/discourse-presence/whisper/{topicId}` (whisper-allowed groups intersected with the topic's) and
  `/discourse-presence/edit/{postId}` and `/discourse-presence/translate/{postId}` (staff, the
  post's author, wiki/edit-all groups, category moderators). Its composer presence manager keeps a
  reader announced for 10 s after the last input (`KEEP_ALIVE`) and never enters while
  `hide_presence` is true; the reply channel's deltas ride `/presence/discourse-presence/reply/{topicId}`
  with the same `{entering_users, leaving_user_ids}` shape.

Foreground live updates ride the app's existing message-bus poller, subscribed at
`/chat/{id}` and `/chat/{id}/new-messages`, seeded from the channel's own
`channel_message_bus_last_id` and `new_messages`. Typing presence is the separate
`/presence/chat-reply/{id}` subscription above. The plugin publishes on `/chat/{id}` a
`{type:"sent"|"edit"|"processed"|"refresh"|"delete"..., chat_message:{...}}` event (a deletion carries
`deleted_id`), and on `/chat/{id}/new-messages` a `{type:"channel", message:{...}}` event. This is
foreground long-polling only, exactly like the rest of the message bus: no OS-level push is claimed,
and a readback or explicit refresh remains the fallback.

An open topic follows `/topic/{id}`, seeded from the topic answer's `message_bus_last_id`. A post
event is `{id, post_number, type, user_id, updated_at, version}` with `username` only when `type` is
`created`; this client acts on `created`, `deleted` and `destroyed`. The event never carries the
post, so a new floor is read through `GET /t/{id}/posts.json`. The same channel also carries
`{type:"stats"}`, whose `id` is the topic's, and reload or notification-level messages; those are
ignored. The site filters ignored authors out of topic answers but not out of this channel, so the
client drops them by `currentUser.ignored_users` from the bootstrap, as the web client does.

The chat list follows the channels the site's own sidebar follows (`chat-subscriptions-manager.js`),
seeded from `me/channels`: each listed channel's `/chat/{id}/new-messages` from its
`meta.message_bus_last_ids.new_messages`; `/chat/new-channel` from the envelope's
`meta.message_bus_last_ids.new_channel`, which publishes `{channel:{...}}` to each member when a
conversation is created (a direct message someone else started arrives here with
`following:false`, which the sidebar counts as one unread); and the reader's
`/chat/user-tracking-state/{userId}` and `/chat/bulk-user-tracking-state/{userId}` from
`meta.message_bus_last_ids.user_tracking_state`. A tracking event is `{channel_id,
last_read_message_id, thread_id, unread_count, mention_count, ...}` (the bulk one is a map keyed by
channel id) and replaces the row's counts. Only `type:"channel"` new-message events move a row; a
message from the reader or with an id at or below the row's last message changes no count.

## Site GIFs (composer)

Discourse core's GIF picker is a **server-side proxy** to Klipy: the provider key is the site
setting `klipy_api_key`, both routes run `requires_login`, and neither request nor response hands
the key to the client (`app/controllers/gifs_controller.rb`, `config/routes.rb` - `get
"gifs/categories" => "gifs"`, `get "gifs/search" => "gifs"`). A `.json` suffix is the format the
client asks for.

- `GET /gifs/categories.json` - the provider's featured categories, proxied verbatim:
  `{tags:[{name, searchterm, image}]}`. A category is a search term plus a banner image, not an
  insertable GIF, and `image` is a site path/URL to resolve against the base URL. Fixture at
  `fixtures/discourse/gif-categories.json`.
- `GET /gifs/search.json?q={query}&pos={cursor}` - one page of provider results. `pos` defaults to
  `"0"` (the first page), `q` is required and capped at 100 characters, and the site asks the
  provider for 24 results with its own country, locale, content-filter and file-detail settings.
  The body is the provider's own shape, not a Discourse serializer:
  `{results:[{title, media_formats:{webp:{url,dims:[w,h]}, gif:{...}, ...}}], next}`. `dims` is
  the pair the site's own insertion puts in the Markdown label; a result with no usable format is
  skipped rather than drawn blank, and `next` is read defensively (a string cursor, or `pos`/`next`
  inside an object) because a provider may answer a numeric or object value; `"0"` or a blank
  value ends paging. Fixture at `fixtures/discourse/gif-search.json`.
- Failures: `404` when `enable_gifs` is off (`ensure_gifs_enabled` raises `NotFound`), `403` when
  the site has no provider key (a bare `head :forbidden`, which is indistinguishable from a
  permission refusal at this layer), `429` from the route's own 20-requests-per-10-s limiter, and
  `502` when the provider cannot be reached. Both reads are ordinary GETs on the site's own
  origin: they carry the session and need no CSRF token. The media URLs inside a result point at
  the provider's CDN: they are public links, not site routes, and a client must not send the
  reader's cookies to them.
