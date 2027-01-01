package io.github.baba983.nativedo.core.network

import io.github.baba983.nativedo.core.model.LoginDevice
import io.github.baba983.nativedo.core.model.Post
import io.github.baba983.nativedo.core.model.PostPoll
import io.github.baba983.nativedo.core.model.PostPollOption
import io.github.baba983.nativedo.core.model.PostPollVote
import io.github.baba983.nativedo.core.model.PostBoost
import io.github.baba983.nativedo.core.model.PostReaction
import io.github.baba983.nativedo.core.model.PostRevision
import io.github.baba983.nativedo.core.model.PostReactionUser
import io.github.baba983.nativedo.core.model.PostReactionUsersGroup
import io.github.baba983.nativedo.core.html.plainTextFromHtml
import io.github.baba983.nativedo.core.model.Bookmark
import io.github.baba983.nativedo.core.model.ChatChannel
import io.github.baba983.nativedo.core.model.ChatChannelPage
import io.github.baba983.nativedo.core.model.ChatLastMessage
import io.github.baba983.nativedo.core.model.ChatMembership
import io.github.baba983.nativedo.core.model.ChatMessage
import io.github.baba983.nativedo.core.model.ChatMessagePage
import io.github.baba983.nativedo.core.model.ChatMessageUpload
import io.github.baba983.nativedo.core.model.ChatMyChannels
import io.github.baba983.nativedo.core.model.ChatReplyTarget
import io.github.baba983.nativedo.core.model.ChatUser
import io.github.baba983.nativedo.core.model.CreatedTopic
import io.github.baba983.nativedo.core.model.SiteDraft
import io.github.baba983.nativedo.core.model.Tag
import io.github.baba983.nativedo.core.model.TagChoices
import io.github.baba983.nativedo.core.model.CategorySummary
import io.github.baba983.nativedo.core.model.DiscourseEmoji
import io.github.baba983.nativedo.core.model.DiscourseEmojiCategory
import io.github.baba983.nativedo.core.model.SearchResult
import io.github.baba983.nativedo.core.model.SearchUserSummary
import io.github.baba983.nativedo.core.model.MentionCandidate
import io.github.baba983.nativedo.core.model.MentionSearchResult
import io.github.baba983.nativedo.core.model.NotificationCursor
import io.github.baba983.nativedo.core.model.NotificationItem
import io.github.baba983.nativedo.core.model.NotificationPage
import io.github.baba983.nativedo.core.model.TopicDetail
import io.github.baba983.nativedo.core.model.TopicListPage
import io.github.baba983.nativedo.core.model.TopicPostsPage
import io.github.baba983.nativedo.core.model.TopicSummary
import io.github.baba983.nativedo.core.model.UserActionPage
import io.github.baba983.nativedo.core.model.UserBadge
import io.github.baba983.nativedo.core.model.UserProfile
import io.github.baba983.nativedo.core.model.UserPreferences
import io.github.baba983.nativedo.core.model.UserSummary
import io.github.baba983.nativedo.core.session.SessionUserSummary
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MultipartBody
import okhttp3.RequestBody
import okhttp3.ResponseBody
import org.jsoup.Jsoup
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.Field
import retrofit2.http.FieldMap
import retrofit2.http.FormUrlEncoded
import retrofit2.http.GET
import retrofit2.http.HTTP
import retrofit2.http.Header
import retrofit2.http.Headers
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Part
import retrofit2.http.Path
import retrofit2.http.Query

interface DiscourseApiService {
    @Headers("Accept: text/html")
    @GET("/")
    suspend fun bootstrap(): ResponseBody

    @GET("latest.json")
    suspend fun latest(@Query("page") page: Int): TopicListResponseDto

    @GET("new.json")
    suspend fun newTopics(@Query("page") page: Int): TopicListResponseDto

    /** The reader's own unread feed; the same envelope `latest.json` answers with. */
    @GET("unread.json")
    suspend fun unread(@Query("page") page: Int): TopicListResponseDto

    /** The site's most popular topics of one [period] (`daily` ... `yearly`, `all`). */
    @GET("top.json")
    suspend fun topTopics(@Query("period") period: String, @Query("page") page: Int): TopicListResponseDto

    /** The site's hot list; the same envelope `latest.json` answers with. */
    @GET("hot.json")
    suspend fun hotTopics(@Query("page") page: Int): TopicListResponseDto

    /** Dismisses the reader's new topics. A site with the unified new list needs the flag named. */
    @FormUrlEncoded
    @PUT("topics/reset-new")
    suspend fun resetNew(
        @Field("dismiss_topics") dismissTopics: Boolean,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ResponseBody

    /**
     * `GET /topics/private-messages/{username}.json`: the reader's private-message inbox, carried in
     * the same `topic_list` envelope a public feed answers with. The site answers it only for the
     * reader themselves, so the username is the session's own.
     */
    @GET("topics/private-messages/{username}.json")
    suspend fun privateMessages(
        @Path("username") username: String,
        @Query("page") page: Int,
    ): TopicListResponseDto

    /** `GET /topics/private-messages-sent/{username}.json`: the messages the reader sent. */
    @GET("topics/private-messages-sent/{username}.json")
    suspend fun privateMessagesSent(
        @Path("username") username: String,
        @Query("page") page: Int,
    ): TopicListResponseDto

    /** `GET /topics/private-messages-unread/{username}.json`: the reader's unread messages. */
    @GET("topics/private-messages-unread/{username}.json")
    suspend fun privateMessagesUnread(
        @Path("username") username: String,
        @Query("page") page: Int,
    ): TopicListResponseDto

    /** `GET /topics/private-messages-archive/{username}.json`: the messages the reader put away. */
    @GET("topics/private-messages-archive/{username}.json")
    suspend fun privateMessagesArchive(
        @Path("username") username: String,
        @Query("page") page: Int,
    ): TopicListResponseDto

    /** Puts a private message away; the site answers with no body, or the group it was filed for. */
    @PUT("t/{id}/archive-message.json")
    suspend fun archivePrivateMessage(
        @Path("id") topicId: Long,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ResponseBody

    @PUT("t/{id}/move-to-inbox.json")
    suspend fun movePrivateMessageToInbox(
        @Path("id") topicId: Long,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ResponseBody

    /** The reader's last five searches, on any device; refused by a site that keeps no search log. */
    @GET("u/recent-searches.json")
    suspend fun recentSearches(): RecentSearchesDto

    @DELETE("u/recent-searches.json")
    suspend fun clearRecentSearches(@Header("X-CSRF-Token") csrfToken: String): ResponseBody

    /** [page] counts from 1; the site answers 0 with the first page too. */
    @GET("search.json")
    suspend fun search(
        @Query("q") query: String,
        @Query("page") page: Int,
        @Query("type_filter") typeFilter: String? = null,
    ): SearchResponseDto

    /**
     * One page of the reader's notification history, newest first. The site pages by cursor
     * (`before_created_at` + `before_id`, both issued in `load_more_notifications`) and rejects
     * an `offset` parameter with a 400, so no offset is ever sent: the first page carries
     * neither cursor parameter.
     */
    @GET("notifications.json")
    suspend fun notifications(
        @Query("username") username: String? = null,
        @Query("before_created_at") beforeCreatedAt: String? = null,
        @Query("before_id") beforeId: Long? = null,
        @Query("limit") limit: Int,
        @Header("Discourse-Present") present: String? = null,
        /** Comma-separated type names; the site refuses the read when it does not know one. */
        @Query("filter_by_types") types: String? = null,
    ): NotificationsResponseDto

    /**
     * `PUT /notifications/mark-read.json`: mark the reader's own notifications read. With `id` it
     * is that one notification; without it, every one of them (the site's own `mark-read` route,
     * whose `id` parameter is optional). Requires `X-CSRF-Token`.
     */
    @FormUrlEncoded
    @PUT("notifications/mark-read.json")
    suspend fun markNotificationsRead(
        @Field("id") id: Long?,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ResponseBody

    @GET("u/search/users")
    suspend fun searchMentionUsers(
        @Query("term") term: String,
        @Query("topic_id") topicId: Long? = null,
        @Query("include_groups") includeGroups: Boolean = true,
        @Query("limit") limit: Int = 6,
    ): MentionSearchResponseDto

    /** What a `#` in a composer offers, best first in the [order] of kinds asked for. */
    @GET("hashtags/search.json")
    suspend fun searchHashtags(
        @Query("term") term: String,
        @Query("order[]") order: List<String>,
    ): HashtagSearchResponseDto

    /**
     * `GET /u/{username}/bookmarks.json`: the reader's own bookmarks, a page of twenty at a time.
     * The site only answers this for the reader themselves (an admin may read another's).
     */
    @GET("u/{username}/bookmarks.json")
    suspend fun bookmarks(
        @Path("username") username: String,
        @Query("page") page: Int,
        @Query("limit") limit: Int,
    ): UserBookmarksResponseDto

    /** `GET /tags.json`: the site's tags, for a topic list's tag filter. */
    @GET("tags.json")
    suspend fun tags(): TagsResponseDto

    /**
     * `GET /tags/filter/search.json` as the web composer's tag field asks it: the site answers only
     * the tags this reader may put on a topic of the category beside the ones already chosen.
     */
    @GET("tags/filter/search.json")
    suspend fun topicTags(
        @Query("q") query: String,
        @Query("categoryId") categoryId: Int?,
        @Query("selected_tag_ids[]") selectedTagIds: List<Long>,
        @Query("filterForInput") forInput: Boolean = true,
    ): TagSearchResponseDto

    /** One tag's own latest feed. */
    @GET("tag/{slug}/{id}/l/latest.json")
    suspend fun tagTopics(
        @Path("slug") slug: String,
        @Path("id") id: Long,
        @Query("page") page: Int,
    ): TopicListResponseDto

    /** The same feed for a tag known by its name only; the site does not take a slug here. */
    @GET("tag/{name}/l/latest.json")
    suspend fun tagTopicsByName(
        @Path("name") name: String,
        @Query("page") page: Int,
    ): TopicListResponseDto

    /**
     * One category *and* one tag: the canonical combined route, which carries both the category's
     * and the tag's id in its path.
     */
    @GET("tags/c/{categorySlug}/{categoryId}/{tagSlug}/{tagId}/l/latest.json")
    suspend fun categoryTagTopics(
        @Path("categorySlug") categorySlug: String,
        @Path("categoryId") categoryId: Int,
        @Path("tagSlug") tagSlug: String,
        @Path("tagId") tagId: Long,
        @Query("page") page: Int,
    ): TopicListResponseDto

    @GET("site.json")
    suspend fun site(): SiteResponseDto

    /**
     * `GET /categories.json`: the category list a topic list is filtered by. The same entries
     * `site.json` embeds, with the site's own ordering and the colors the badges draw with.
     */
    @GET("categories.json")
    suspend fun categories(): CategoriesResponseDto

    /** One category's own latest feed; the same envelope `latest.json` answers with. */
    @GET("c/{slug}/{id}/l/latest.json")
    suspend fun categoryLatest(
        @Path("slug") slug: String,
        @Path("id") id: Int,
        @Query("page") page: Int,
    ): TopicListResponseDto

    /**
     * One topic. `username_filters` asks the site for the filtered stream: post 1 plus the posts of
     * the usernames named there, paged over that filtered list (`TopicView#setup_filtered_posts`).
     * Null omits the parameter, which is the whole topic.
     */
    @GET("t/{id}.json")
    suspend fun topic(
        @Path("id") id: Long,
        @Query("username_filters") usernameFilters: String? = null,
    ): TopicResponseDto

    /** The same read, answered with the window around [postNumber] of the filtered stream. */
    @GET("t/{id}/{postNumber}.json")
    suspend fun topicAtPost(
        @Path("id") id: Long,
        @Path("postNumber") postNumber: Int,
        @Query("username_filters") usernameFilters: String? = null,
    ): TopicResponseDto

    @GET("t/{id}/posts.json")
    suspend fun topicPosts(
        @Path("id") id: Long,
        @Query("post_ids[]") postIds: List<Long>,
        /**
         * `include_suggested=true` on the page that reaches the real end of the stream, so the site
         * carries its own ranked `suggested_topics` with it; null omits the field, which the site
         * reads as false (the same as any page that is not the end).
         */
        @Query("include_suggested") includeSuggested: Boolean?,
    ): TopicPostsResponseDto

    @GET("posts/by_number/{topicId}/{postNumber}.json")
    suspend fun postByNumber(
        @Path("topicId") topicId: Long,
        @Path("postNumber") postNumber: Int,
    ): PostDto

    @GET("posts/{id}/replies")
    suspend fun postReplies(
        @Path("id") postId: Long,
        @Query("after") afterPostNumber: Int,
    ): List<PostDto>

    /**
     * `GET /posts/{id}.json`: one post on its own. This is a post's own read - the same serializer
     * `posts/by_number` answers with - and unlike a topic window it carries `raw`, the markdown an
     * edit begins from. A moderator may read a deleted post; another reader gets a 404.
     */
    @GET("posts/{id}.json")
    suspend fun post(@Path("id") id: Long): PostDto

    /** The body of a post the site hid, for a reader it lets see it. */
    @GET("posts/{id}/cooked.json")
    suspend fun postCooked(@Path("id") id: Long): PostCookedDto

    /**
     * `PUT /posts/{id}.json`: the edit route. Discourse's `posts#update` requires `post` and reads
     * `post[raw]` (and optional `post[edit_reason]`; `post[original_text]` makes it refuse with 409 an
     * edit written over markdown the post no longer has), and answers `{"post": {...}}` - not a bare post
     * like `show`.
     */
    @FormUrlEncoded
    @PUT("posts/{id}.json")
    suspend fun updatePost(
        @Path("id") id: Long,
        @Field("post[raw]") raw: String,
        @Field("post[edit_reason]") editReason: String?,
        @Field("post[original_text]") originalText: String?,
        @Header("X-CSRF-Token") csrfToken: String,
    ): PostUpdateResponseDto

    /**
     * `DELETE /posts/{id}.json`: the delete route. Discourse's `posts#destroy` renders no body, so
     * the site answers a bodyless `204`. Retrofit hands a `204`/`205` a null body, which a non-null
     * `ResponseBody` return cannot accept; `Unit` is the return that reads a bodyless success.
     */
    @DELETE("posts/{id}.json")
    suspend fun deletePost(
        @Path("id") id: Long,
        @Header("X-CSRF-Token") csrfToken: String,
    ): Unit

    /**
     * `PUT /posts/{id}/recover.json`: the undelete route. Discourse's `posts#recover` renders the
     * recovered post through the same helper `show` uses, so the answer is a bare post.
     */
    @PUT("posts/{id}/recover.json")
    suspend fun recoverPost(
        @Path("id") id: Long,
        @Header("X-CSRF-Token") csrfToken: String,
    ): PostDto

    @FormUrlEncoded
    @POST("posts.json")
    suspend fun createPost(
        @Field("topic_id") topicId: Long,
        @Field("raw") raw: String,
        @Field("reply_to_post_number") replyToPostNumber: Int?,
        @Header("X-CSRF-Token") csrfToken: String,
    ): JsonObject

    /**
     * `POST /posts.json` as the web composer sends a *new topic*: the same route a reply takes, with
     * the topic's own fields instead of `topic_id` - the site creates the topic and its first floor
     * from `title`, `category` and `raw`, with its tags by id. Requires `X-CSRF-Token`.
     */
    @FormUrlEncoded
    @POST("posts.json")
    suspend fun createTopic(
        @Field("title") title: String,
        @Field("category") categoryId: Int,
        @Field("raw") raw: String,
        @Field("tags[][id]") tagIds: List<Long>,
        @Header("X-CSRF-Token") csrfToken: String,
    ): JsonObject

    /**
     * `POST /posts.json` as the site's own private-message composer sends it: the same route a new
     * topic takes, with `archetype=private_message` and `target_recipients` (a comma-separated list
     * of usernames) instead of a category. The site - not the client - decides whether the reader
     * may send to those recipients and refuses the rest with the usual `errors` array. The field is
     * `target_recipients`, not `target_usernames`. Requires `X-CSRF-Token`.
     */
    @FormUrlEncoded
    @POST("posts.json")
    suspend fun createPrivateMessage(
        @Field("title") title: String,
        @Field("raw") raw: String,
        @Field("archetype") archetype: String,
        @Field("target_recipients") targetRecipients: String,
        @Header("X-CSRF-Token") csrfToken: String,
    ): JsonObject

    /**
     * `POST /uploads.json` as the web composer sends it: the file as a multipart part, the
     * composer upload type, and `synchronous=true` so the answer carries the id and URL instead
     * of the asynchronous upload's empty acknowledgement. Requires `X-CSRF-Token`.
     */
    @Multipart
    @POST("uploads.json")
    suspend fun upload(
        @Part file: MultipartBody.Part,
        @Part("upload_type") uploadType: RequestBody,
        @Part("synchronous") synchronous: RequestBody,
        @Header("X-CSRF-Token") csrfToken: String,
    ): UploadResponseDto

    @FormUrlEncoded
    @POST("topics/timings")
    suspend fun postTimings(
        @Field("topic_id") topicId: Long,
        @Field("topic_time") topicTime: Long,
        @FieldMap timings: Map<String, String>,
        @Header("X-CSRF-Token") csrfToken: String,
    )

    @FormUrlEncoded
    @POST("bookmarks.json")
    suspend fun createBookmark(
        @Field("bookmarkable_id") bookmarkableId: Long,
        @Field("bookmarkable_type") bookmarkableType: String,
        @Field("auto_delete_preference") autoDeletePreference: Int,
        @Header("X-CSRF-Token") csrfToken: String,
    ): BookmarkCreatedDto

    /** Sets a bookmark's note and reminder; a field left out is cleared, not kept. */
    @FormUrlEncoded
    @PUT("bookmarks/{id}.json")
    suspend fun updateBookmark(
        @Path("id") bookmarkId: Long,
        @Field("name") name: String?,
        @Field("reminder_at") reminderAt: String?,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ResponseBody

    /**
     * `PUT /t/{id}` as the web's topic edit sends it. The body is JSON because the site compares the
     * ids in `original_tags` as numbers, which a form cannot carry; a title or tags that no longer
     * match the originals answer 409.
     */
    @PUT("t/{id}.json")
    suspend fun updateTopic(
        @Path("id") topicId: Long,
        @Body body: TopicUpdateRequestDto,
        @Header("X-CSRF-Token") csrfToken: String,
    ): TopicUpdateResponseDto

    /** One edit of a post, by the site's number for it or `latest`. */
    @GET("posts/{id}/revisions/{revision}.json")
    suspend fun postRevision(
        @Path("id") postId: Long,
        @Path("revision") revision: String,
    ): PostRevisionDto

    @GET("drafts.json")
    suspend fun drafts(@Query("offset") offset: Int, @Query("limit") limit: Int): SiteDraftsResponseDto

    @FormUrlEncoded
    @POST("drafts.json")
    suspend fun saveDraft(
        @Field("draft_key") key: String,
        @Field("sequence") sequence: Long,
        @Field("data") data: String,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ResponseBody

    /** Answers success for a sequence that is no longer the draft's too, and then removes nothing. */
    @DELETE("drafts/{key}.json")
    suspend fun deleteDraft(
        @Path("key") key: String,
        @Query("sequence") sequence: Long,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ResponseBody

    /** Reports a post for one of the site's reasons; answers the post, bare, as this reader now sees it. */
    @FormUrlEncoded
    @POST("post_actions.json")
    suspend fun reportPost(
        @Field("id") postId: Long,
        @Field("post_action_type_id") reasonId: Int,
        @Field("message") message: String?,
        @Header("X-CSRF-Token") csrfToken: String,
    ): PostDto

    /** Reports a chat message; the site allows four a minute. */
    @FormUrlEncoded
    @POST("chat/api/channels/{channel}/messages/{message}/flags")
    suspend fun reportChatMessage(
        @Path("channel") channelId: Long,
        @Path("message") messageId: Long,
        @Field("flag_type_id") reasonId: Int,
        @Field("message") message: String?,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ResponseBody

    @FormUrlEncoded
    @POST("discourse-boosts/posts/{id}/boosts")
    suspend fun createBoost(
        @Path("id") postId: Long,
        @Field("raw") raw: String,
        @Header("X-CSRF-Token") csrfToken: String,
    ): BoostDto

    @DELETE("discourse-boosts/boosts/{id}")
    suspend fun deleteBoost(
        @Path("id") boostId: Long,
        @Header("X-CSRF-Token") csrfToken: String,
    ): retrofit2.Response<Unit>

    /** Drops one bookmark by its own id, whatever it is on: a post, a topic or a chat message. */
    @DELETE("bookmarks/{id}.json")
    suspend fun deleteBookmark(
        @Path("id") bookmarkId: Long,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ResponseBody

    @DELETE("posts/{id}/bookmark")
    suspend fun deletePostBookmark(
        @Path("id") postId: Long,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ResponseBody

    /** Bookmarks the topic itself (Discourse's `topics#bookmark`); the state lands in `bookmarked`. */
    @PUT("t/{id}/bookmark.json")
    suspend fun bookmarkTopic(
        @Path("id") topicId: Long,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ResponseBody

    /** Drops the reader's bookmarks on this topic - a topic's own bookmark has no single id here. */
    @PUT("t/{id}/remove_bookmarks.json")
    suspend fun removeTopicBookmarks(
        @Path("id") topicId: Long,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ResponseBody

    /**
     * `POST /t/{id}/notifications.json`: the reader's own notification level for one topic, as the
     * web client's topic-tracking control sends it - `0` mute, `1` regular, `2` tracking, `3`
     * watching. Requires `X-CSRF-Token`; the site answers `{"success":"OK"}`.
     */
    @FormUrlEncoded
    @POST("t/{id}/notifications.json")
    suspend fun setTopicNotificationLevel(
        @Path("id") topicId: Long,
        @Field("notification_level") level: Int,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ResponseBody

    /** The reader's own level for one category; the levels a topic has, and 4 for first posts only. */
    @FormUrlEncoded
    @POST("category/{id}/notifications.json")
    suspend fun setCategoryNotificationLevel(
        @Path("id") categoryId: Int,
        @Field("notification_level") level: Int,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ResponseBody

    /** The reader's own level for one tag, which no tag list carries. */
    @GET("tag/{id}/notifications.json")
    suspend fun tagNotificationLevel(@Path("id") tagId: Long): TagNotificationResponseDto

    @FormUrlEncoded
    @PUT("tag/{id}/notifications.json")
    suspend fun setTagNotificationLevel(
        @Path("id") tagId: Long,
        @Field("tag_notification[notification_level]") level: Int,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ResponseBody

    @GET("discourse-reactions/posts/{id}/reactions-users.json")
    suspend fun reactionUsers(
        @Path("id") postId: Long,
    ): ReactionUsersResponseDto

    @PUT("discourse-reactions/posts/{id}/custom-reactions/{reaction}/toggle.json")
    suspend fun toggleReaction(
        @Path("id") postId: Long,
        @Path("reaction") reactionId: String,
        @Header("X-CSRF-Token") csrfToken: String,
    ): PostDto

    @FormUrlEncoded
    @PUT("polls/vote")
    suspend fun votePoll(
        @Field("post_id") postId: Long,
        @Field("poll_name") pollName: String,
        @Field("options[]") optionIds: List<String>,
        @Header("X-CSRF-Token") csrfToken: String,
    ): PollVoteResponseDto

    /** A ranked poll's vote: `options[n][digest]` and `options[n][rank]` for every option it has. */
    @FormUrlEncoded
    @PUT("polls/vote")
    suspend fun rankPoll(
        @Field("post_id") postId: Long,
        @Field("poll_name") pollName: String,
        @retrofit2.http.FieldMap options: Map<String, String>,
        @Header("X-CSRF-Token") csrfToken: String,
    ): PollVoteResponseDto

    /**
     * `PUT /checklist/toggle` (the checklist plugin's `checkboxes#toggle`): a JSON body naming the
     * box by its rendered index and the post's `raw` and `updated_at` the reader saw. A post that
     * changed since answers `409`, a locked box `422`. Requires `X-CSRF-Token`.
     */
    @PUT("checklist/toggle")
    suspend fun toggleChecklist(
        @Body body: ChecklistToggleRequestDto,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ResponseBody

    @FormUrlEncoded
    @HTTP(method = "DELETE", path = "polls/vote", hasBody = true)
    suspend fun removePollVote(
        @Field("post_id") postId: Long,
        @Field("poll_name") pollName: String,
        @Header("X-CSRF-Token") csrfToken: String,
    ): PollVoteResponseDto

    @GET("polls/voters.json")
    suspend fun pollVoters(
        @Query("post_id") postId: Long,
        @Query("poll_name") pollName: String,
        @Query("option_id") optionId: String? = null,
        @Query("page") page: Int = 1,
        @Query("limit") limit: Int = 50,
    ): PollVotersResponseDto

    @GET("emojis.json")
    suspend fun emojis(): EmojiGroupsDto

    @GET("u/{username}.json")
    suspend fun profile(@Path("username") username: String): UserProfileResponseDto

    /**
     * `GET /u/{username}.json` again, read for its other half: the same payload carries the
     * reader's own `user_option` when the username is the signed-in one. The public profile
     * endpoint does not have it, so the settings screens ask for the same route this way.
     */
    @GET("u/{username}.json")
    suspend fun userPreferences(@Path("username") username: String): UserPreferencesResponseDto

    /**
     * `PUT /u/{username}.json`: the reader updating their own preferences. Discourse's
     * `users#update` takes the option attributes as top-level form fields (`UserUpdater::
     * OPTION_ATTR`), a boolean as the string `"true"`/`"false"`, and answers with the updated
     * user. The write needs the session's CSRF token.
     */
    @FormUrlEncoded
    @PUT("u/{username}.json")
    suspend fun updateUserPreferences(
        @Path("username") username: String,
        @FieldMap fields: Map<String, String>,
        @Header("X-CSRF-Token") csrfToken: String,
    ): PreferencesUpdateResponseDto

    /** `GET /u/{username}/summary.json`: the stats block (likes, days visited, post counts). */
    @GET("u/{username}/summary.json")
    suspend fun userSummary(@Path("username") username: String): UserSummaryResponseDto

    /** `GET /user-badges/{username}.json`: the badges granted to the reader, newest first. */
    @GET("user-badges/{username}.json")
    suspend fun userBadges(@Path("username") username: String): UserBadgesResponseDto

    /** Follows: the discourse-follow plugin's `PUT /follow/{username}`. */
    @PUT("follow/{username}.json")
    suspend fun follow(
        @Path("username") username: String,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ResponseBody

    /** Unfollows: the plugin's `DELETE /follow/{username}`. */
    @DELETE("follow/{username}.json")
    suspend fun unfollow(
        @Path("username") username: String,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ResponseBody

    /**
     * `PUT /u/{username}/notification_level.json`: `mute`, `ignore` or `normal`. The site answers
     * with the reader's new notification level for that user. `ignore` requires `expiring_at`;
     * a null one is left out of the form.
     */
    @FormUrlEncoded
    @PUT("u/{username}/notification_level.json")
    suspend fun setNotificationLevel(
        @Path("username") username: String,
        @Field("notification_level") level: String,
        @Field("expiring_at") expiringAt: String?,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ResponseBody

    /**
     * Signs one device out: `users#revoke_auth_token` with `token_id`. Without `token_id` the
     * same route signs out every session, this app's included, so the parameter is not optional.
     */
    @FormUrlEncoded
    @POST("u/{username}/preferences/revoke-auth-token")
    suspend fun revokeAuthToken(
        @Path("username") username: String,
        @Field("token_id") tokenId: Long,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ResponseBody

    @GET("session/current.json")
    suspend fun currentSession(): CurrentSessionResponseDto

    @GET("session/csrf")
    suspend fun csrf(): CsrfResponseDto

    // Discourse user activity stream. filter values: 4 = topics created,
    // 5 = replies/posts. Returns a uniform action feed (see contracts/discourse/endpoints.md).
    @GET("user_actions.json")
    suspend fun userActions(
        @Query("username") username: String,
        @Query("filter") filter: String,
        @Query("offset") offset: Int,
        @Query("limit") limit: Int,
    ): UserActionsResponseDto

    /**
     * `GET /chat/api/channels.json?limit=25&offset=N`: the public (category) channels the reader can
     * see, in the site's own order, one page at a time. Direct-message channels are not public and
     * are not in this list. The envelope is `{channels:[...], meta:{load_more_url}}`, and each
     * channel carries its own `status`, `current_user_membership` and `meta` (the live-update ids).
     */
    @GET("chat/api/channels.json")
    suspend fun chatChannels(
        @Query("limit") limit: Int,
        @Query("offset") offset: Int,
    ): ChatChannelsResponseDto

    /** `GET /chat/api/channels/{id}.json`: one channel, with the reader's own membership. */
    @GET("chat/api/channels/{id}.json")
    suspend fun chatChannel(@Path("id") channelId: Long): ChatChannelResponseDto

    /**
     * `GET /chat/api/me/channels.json` (`current_user_channels#index`): the reader's own channels,
     * `{public_channels, direct_message_channels, tracking:{channel_tracking:{id:{unread_count,
     * mention_count}}}}`. The public channels here are only the ones the reader follows.
     */
    @GET("chat/api/me/channels.json")
    suspend fun myChatChannels(): ChatMyChannelsResponseDto

    /**
     * `POST /chat/api/direct-message-channels.json` (`direct_messages#create`): the direct message
     * with [targetUsernames]. With `upsert=true` an existing conversation with exactly those
     * members is answered instead of a second one. Answers `{channel:{...}}`; a recipient who does
     * not accept direct messages is refused with the site's own `errors`. Requires `X-CSRF-Token`.
     */
    @FormUrlEncoded
    @POST("chat/api/direct-message-channels.json")
    suspend fun createDirectMessageChannel(
        @Field("target_usernames[]") targetUsernames: List<String>,
        @Field("upsert") upsert: Boolean,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ChatChannelResponseDto

    /**
     * `GET /chat/api/channels/{id}/messages.json`: one window of a channel's messages. With no
     * `target_message_id` the site answers around the reader's last-read position; with one and a
     * `direction` of `past` or `future` it answers a window before or after that message. The
     * answer's own `meta` says whether another window follows in each direction.
     */
    @GET("chat/api/channels/{id}/messages.json")
    suspend fun chatChannelMessages(
        @Path("id") channelId: Long,
        @Query("page_size") pageSize: Int,
        @Query("target_message_id") targetMessageId: Long? = null,
        @Query("direction") direction: String? = null,
        @Query("fetch_from_last_read") fetchFromLastRead: Boolean? = null,
    ): ChatMessagesResponseDto

    /**
     * `POST /chat/api/channels/{id}/memberships/me.json`: joins the channel. Discourse's
     * `channels_current_user_membership#create` takes no body and answers `{membership:{...}}`.
     * Requires `X-CSRF-Token`.
     */
    @POST("chat/api/channels/{id}/memberships/me.json")
    suspend fun joinChatChannel(
        @Path("id") channelId: Long,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ChatMembershipResponseDto

    /**
     * `POST /chat/{id}.json` (the chat controller route, **not** `chat/api/...`): sends one message,
     * as the web client sends it - form fields `message`, optional `in_reply_to_id`, `staged_id` and
     * `upload_ids[]`. The message may be blank when uploads are attached (the service validates
     * `message` only when there are no `upload_ids` and no `blocks`). The answer is an
     * acknowledgement only (`{success:"OK", message_id}`) - not the cooked message - so a client
     * reads the accepted id back rather than drawing the write. Requires `X-CSRF-Token`.
     */
    /** `PUT /chat/{channel}/react/{message}.json` (`chat#react`): `emoji`, `react_action` add/remove. */
    @FormUrlEncoded
    @PUT("chat/{channel}/react/{message}.json")
    suspend fun reactChatMessage(
        @Path("channel") channelId: Long,
        @Path("message") messageId: Long,
        @Field("emoji") emoji: String,
        @Field("react_action") action: String,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ChatWriteAckDto

    /** `PUT /chat/api/channels/{channel}/messages/{message}` (`channel_messages#update`). */
    @FormUrlEncoded
    @PUT("chat/api/channels/{channel}/messages/{message}.json")
    suspend fun editChatMessage(
        @Path("channel") channelId: Long,
        @Path("message") messageId: Long,
        @Field("message") message: String,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ChatWriteAckDto

    /** `DELETE /chat/api/channels/{channel}/messages/{message}` (`channel_messages#destroy`). */
    @DELETE("chat/api/channels/{channel}/messages/{message}.json")
    suspend fun deleteChatMessage(
        @Path("channel") channelId: Long,
        @Path("message") messageId: Long,
        @Header("X-CSRF-Token") csrfToken: String,
    ): retrofit2.Response<Unit>

    @FormUrlEncoded
    @POST("chat/{id}.json")
    suspend fun createChatMessage(
        @Path("id") channelId: Long,
        @Field("message") message: String,
        @Field("in_reply_to_id") inReplyToId: Long?,
        @Field("staged_id") stagedId: String?,
        @Field("upload_ids[]") uploadIds: List<Long>?,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ChatWriteAckDto

    /**
     * `PUT /chat/api/channels/{id}/read.json`: advances the reader's last-read position, form field
     * `message_id`. The site answers `{success:"OK"}`. Requires `X-CSRF-Token`.
     */
    @FormUrlEncoded
    @PUT("chat/api/channels/{id}/read.json")
    suspend fun markChatChannelRead(
        @Path("id") channelId: Long,
        @Field("message_id") messageId: Long,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ChatAckDto

    /**
     * `PUT /chat/api/channels/{id}/notifications-settings/me.json`: the reader's own settings for one
     * channel, form field `notifications_settings[muted]`. Muting without an end time lasts until it
     * is undone. Answers `{membership:{...}}`. Requires `X-CSRF-Token`.
     */
    @FormUrlEncoded
    @PUT("chat/api/channels/{id}/notifications-settings/me.json")
    suspend fun muteChatChannel(
        @Path("id") channelId: Long,
        @Field("notifications_settings[muted]") muted: Boolean,
        @Header("X-CSRF-Token") csrfToken: String,
    ): ChatMembershipResponseDto

    /**
     * `GET /presence/get?channels[]=/chat-reply/{id}`: the current state of each named presence
     * channel, keyed by the full name. The body is the site's own object whose values are either a
     * state or `null`; it is returned as JSON and decoded by the client so a `null` value (the
     * site's answer for a channel this reader may not view) stays distinguishable from a state.
     */
    @GET("presence/get")
    suspend fun presenceGet(
        @Query("channels[]") channels: List<String>,
    ): JsonObject

    /**
     * `POST /presence/update`: marks this client present in `present_channels[]` and absent in
     * `leave_channels[]`, naming each channel by its full presence name. The form also carries the
     * per-client random `client_id`; no message content is ever sent. The answer is the site's own
     * per-channel verdict (`true` accepted, `false` not allowed), so only `true` proves presence.
     * Requires `X-CSRF-Token`.
     */
    @FormUrlEncoded
    @POST("presence/update")
    suspend fun presenceUpdate(
        @Field("client_id") clientId: String,
        @Field("present_channels[]") presentChannels: List<String>?,
        @Field("leave_channels[]") leaveChannels: List<String>?,
        @Header("X-CSRF-Token") csrfToken: String,
    ): JsonObject
}

/** What an edit of a topic changes; a field left null stays as it is. */
@Serializable
data class TopicUpdateRequestDto(
    val title: String? = null,
    @SerialName("original_title") val originalTitle: String? = null,
    @SerialName("category_id") val categoryId: Int? = null,
    val tags: List<TopicTagDto>? = null,
    @SerialName("original_tags") val originalTags: List<TopicTagDto>? = null,
)

@Serializable
data class TopicTagDto(val id: Long, val name: String)

@Serializable
data class TopicUpdateResponseDto(@SerialName("basic_topic") val topic: BasicTopicDto)

@Serializable
data class BasicTopicDto(val title: String)

@Serializable
data class BookmarkCreatedDto(val id: Long? = null)

@Serializable
data class PostRevisionDto(
    @SerialName("previous_revision") val previousRevision: Int? = null,
    @SerialName("next_revision") val nextRevision: Int? = null,
    @SerialName("current_version") val currentVersion: Int = 0,
    @SerialName("version_count") val versionCount: Int = 0,
    @SerialName("display_username") val displayUsername: String? = null,
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("edit_reason") val editReason: String? = null,
    @SerialName("body_changes") val bodyChanges: RevisionDiffDto? = null,
    @SerialName("title_changes") val titleChanges: RevisionDiffDto? = null,
    @SerialName("tags_changes") val tagsChanges: RevisionTagsDto? = null,
    @SerialName("category_id_changes") val categoryChanges: RevisionCategoryDto? = null,
)

@Serializable
data class RevisionDiffDto(
    val inline: String? = null,
    @SerialName("inline_markdown") val inlineMarkdown: String? = null,
)

@Serializable
data class RevisionTagsDto(
    @Serializable(with = TopicTagListSerializer::class) val previous: List<String> = emptyList(),
    @Serializable(with = TopicTagListSerializer::class) val current: List<String> = emptyList(),
)

@Serializable
data class RevisionCategoryDto(val previous: Int? = null, val current: Int? = null)

@Serializable
data class SiteDraftsResponseDto(val drafts: List<SiteDraftDto> = emptyList())

@Serializable
data class SiteDraftDto(
    @SerialName("draft_key") val key: String,
    val sequence: Long = 0,
    val data: String = "{}",
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("topic_id") val topicId: Long? = null,
    /** The topic's title; a new topic's own is in [data]. */
    val title: String? = null,
)

/** The body of `PUT /checklist/toggle`: one box, and the post as the reader last saw it. */
@Serializable
data class ChecklistToggleRequestDto(
    @SerialName("post_id") val postId: Long,
    val toggles: List<ChecklistToggleDto>,
    @SerialName("expected_raw") val expectedRaw: String,
    @SerialName("expected_updated_at") val expectedUpdatedAt: String,
    @SerialName("mutation_id") val mutationId: String,
)

/** One box: its rendered index, and its `data-chk-src` when the cook wrote one, else the box count. */
@Serializable
data class ChecklistToggleDto(
    @SerialName("checkbox_index") val checkboxIndex: Int,
    @SerialName("checkbox_source") val checkboxSource: String? = null,
    @SerialName("checkbox_count") val checkboxCount: Int? = null,
    val checked: Boolean,
)

@Serializable
data class TopicListResponseDto(
    val users: List<TopicListUserDto> = emptyList(),
    @SerialName("topic_list")
    val topicList: TopicListDto,
)

@Serializable
data class TopicListDto(
    @SerialName("more_topics_url")
    val moreTopicsUrl: String? = null,
    val topics: List<TopicDto>,
)

@Serializable
data class TopicDto(
    val id: Long,
    val title: String = "",
    @SerialName("fancy_title")
    val fancyTitle: String = "",
    @SerialName("image_url")
    val imageUrl: String? = null,
    val slug: String = "",
    @SerialName("reply_count")
    val replyCount: Int = 0,
    val views: Int = 0,
    @SerialName("like_count")
    val likeCount: Int = 0,
    @SerialName("last_posted_at")
    val lastPostedAt: String = "",
    @SerialName("category_id")
    val categoryId: Int? = null,
    @SerialName("last_poster_username")
    val lastPosterUsername: String? = null,
    val pinned: Boolean = false,
    @SerialName("pinned_globally")
    val pinnedGlobally: Boolean = false,
    @SerialName("is_hot")
    val isHot: Boolean = false,
    @Serializable(with = TopicTagListSerializer::class)
    val tags: List<String> = emptyList(),
    val excerpt: String = "",
    val posters: List<PosterDto> = emptyList(),
    @SerialName("unread_posts")
    val unreadPosts: Int = 0,
    val unseen: Boolean = false,
    @SerialName("notification_level")
    val notificationLevel: Int? = null,
    val closed: Boolean = false,
    val archived: Boolean = false,
)

/**
 * `POST /uploads.json`'s answer: `url` is what a post embeds (usually absolute; a path when the
 * site answered a relative one), the dimensions are what the site read from the file.
 */
@Serializable
data class UploadResponseDto(
    val id: Long = 0,
    val url: String = "",
    @SerialName("original_filename")
    val originalFilename: String? = null,
    // The site sends `null` for anything that is not an image or a video, so these must be nullable
    // even though the DTO's reader wants a number - a non-nullable Int here fails the decode of a
    // perfectly good 200 response (a `.zip` upload), which reads as "the upload failed".
    val width: Int? = null,
    val height: Int? = null,
    val extension: String? = null,
    @SerialName("short_url")
    val shortUrl: String? = null,
    // The site's own human size ("12.3 KB"), which its composer appends to an attachment's markdown.
    @SerialName("human_filesize")
    val humanFilesize: String? = null,
)

@Serializable
data class SearchResponseDto(
    val topics: List<TopicDto> = emptyList(),
    val posts: List<SearchPostDto> = emptyList(),
    val users: List<SearchUserDto> = emptyList(),
    @SerialName("grouped_search_result")
    val groupedSearchResult: GroupedSearchResultDto? = null,
)

@Serializable
data class GroupedSearchResultDto(
    @SerialName("more_posts")
    val morePosts: Boolean? = null,
    @SerialName("more_topics")
    val moreTopics: Boolean? = null,
    @SerialName("more_full_page_results")
    val moreFullPageResults: Boolean? = null,
)

@Serializable
data class SearchPostDto(
    val id: Long,
    @SerialName("topic_id")
    val topicId: Long,
    @SerialName("post_number")
    val postNumber: Int? = null,
    @SerialName("topic_title")
    val topicTitle: String = "",
    val username: String = "",
    @SerialName("avatar_template")
    val avatarTemplate: String = "",
    @SerialName("animated_avatar")
    val animatedAvatar: String? = null,
    @SerialName("created_at")
    val createdAt: String = "",
    val blurb: String = "",
    @SerialName("like_count")
    val likeCount: Int = 0,
    @SerialName("category_id")
    val categoryId: Int? = null,
)

@Serializable
data class RecentSearchesDto(
    @SerialName("recent_searches")
    val recentSearches: List<String> = emptyList(),
)

@Serializable
data class SearchUserDto(
    val id: Long? = null,
    val username: String = "",
    val name: String? = null,
    @SerialName("avatar_template")
    val avatarTemplate: String = "",
    @SerialName("animated_avatar")
    val animatedAvatar: String? = null,
)

@Serializable
data class HashtagSearchResponseDto(val results: List<HashtagDto> = emptyList())

@Serializable
data class HashtagDto(val text: String = "", val ref: String = "", val type: String = "")

@Serializable
data class TagNotificationResponseDto(
    @SerialName("tag_notification")
    val tagNotification: TagNotificationDto,
)

@Serializable
data class TagNotificationDto(
    @SerialName("notification_level")
    val notificationLevel: Int,
)

@Serializable
data class MentionSearchResponseDto(
    val users: List<MentionUserDto> = emptyList(),
    val groups: List<MentionGroupDto> = emptyList(),
)

@Serializable
data class MentionUserDto(
    val username: String = "",
    val name: String? = null,
    @SerialName("avatar_template")
    val avatarTemplate: String = "",
    @SerialName("animated_avatar")
    val animatedAvatar: String? = null,
    @SerialName("priority_group")
    val priorityGroup: Int? = null,
)

@Serializable
data class MentionGroupDto(
    val name: String = "",
    @SerialName("full_name")
    val fullName: String? = null,
    @SerialName("flair_url")
    val flairUrl: String? = null,
    @SerialName("user_count")
    val userCount: Int? = null,
)

@Serializable
data class PosterDto(
    val description: String = "",
    @SerialName("user_id")
    val userId: Long? = null,
    val user: PosterUserDto? = null,
)

@Serializable
data class PosterUserDto(
    val username: String = "",
    @SerialName("avatar_template")
    val avatarTemplate: String = "",
    @SerialName("animated_avatar")
    val animatedAvatar: String? = null,
)

@Serializable
data class SiteResponseDto(
    val categories: List<SiteCategoryDto> = emptyList(),
    @SerialName("category_list")
    val categoryList: SiteCategoryListDto? = null,
    @SerialName("post_action_types")
    val postActionTypes: List<PostActionTypeDto> = emptyList(),
)

/** One entry of `site.json`'s `post_action_types`: the like, or a reason to report. */
@Serializable
data class PostActionTypeDto(
    val id: Int,
    @SerialName("name_key")
    val nameKey: String? = null,
    val name: String? = null,
    val description: String? = null,
    @SerialName("is_flag")
    val isFlag: Boolean = false,
    val enabled: Boolean = true,
    @SerialName("require_message")
    val requireMessage: Boolean = false,
    val position: Int? = null,
)

/** What the reader did, or may do, to a post with one of the site's post action types. */
@Serializable
data class PostActionSummaryDto(
    val id: Int,
    @SerialName("can_act")
    val canAct: Boolean = false,
)

/**
 * `GET /categories.json`: the list itself. Its envelope is the one `site.json` carries under
 * `category_list`, so the entries are the same type and are read the same way.
 */
@Serializable
data class CategoriesResponseDto(
    @SerialName("category_list")
    val categoryList: SiteCategoryListDto? = null,
)

/**
 * The bookmarks list. A page with rows arrives under `user_bookmark_list`; a page the site has
 * nothing for is a bare `bookmarks: []` with no wrapper at all (the site's own client reads both).
 */
/**
 * The site's tag list. A site that lists its tags by group answers `extras.tag_groups` beside the
 * plain list; the plain list is always there, so it is the one this client reads.
 */
@Serializable
data class TagsResponseDto(
    val tags: List<TagDto> = emptyList(),
    val extras: TagExtrasDto? = null,
)

@Serializable
data class TagExtrasDto(
    @SerialName("tag_groups")
    val tagGroups: List<TagGroupDto> = emptyList(),
)

@Serializable
data class TagGroupDto(
    val id: Long = 0,
    val name: String = "",
    val tags: List<TagDto> = emptyList(),
)

/** The tag field's answer; a tag that matches but may not be used here comes back `disabled`. */
@Serializable
data class TagSearchResponseDto(
    val results: List<TagDto> = emptyList(),
    @SerialName("required_tag_group")
    val requiredTagGroup: RequiredTagGroupDto? = null,
)

@Serializable
data class RequiredTagGroupDto(
    val name: String = "",
    @SerialName("min_count")
    val minCount: Int = 0,
)

/** One tag: what a reader reads it as, what a URL calls it, and how many topics carry it. */
@Serializable
data class TagDto(
    val id: Long,
    val text: String = "",
    val name: String = "",
    val slug: String = "",
    val description: String? = null,
    val count: Int = 0,
    val disabled: Boolean = false,
)

/** What the site answers a write it refused: one or more messages, and the site's own type for it. */
@Serializable
data class DiscourseErrorsDto(
    val errors: List<String> = emptyList(),
    @SerialName("error_type")
    val errorType: String? = null,
)

@Serializable
data class UserBookmarksResponseDto(
    @SerialName("user_bookmark_list")
    val list: UserBookmarkListDto? = null,
    val bookmarks: List<UserBookmarkDto> = emptyList(),
)

@Serializable
data class UserBookmarkListDto(
    val bookmarks: List<UserBookmarkDto> = emptyList(),
    @SerialName("more_bookmarks_url")
    val moreBookmarksUrl: String? = null,
)

/**
 * One bookmark, as the site's own serializer writes it. The post is `bookmarkable_id` with
 * `bookmarkable_type == "Post"`, and the floor it is on is `linked_post_number` - the field the
 * serializer resolves from the post, not a copy of it.
 */
@Serializable
data class UserBookmarkDto(
    val id: Long,
    @SerialName("bookmarkable_id")
    val bookmarkableId: Long? = null,
    @SerialName("bookmarkable_type")
    val bookmarkableType: String = "",
    @SerialName("topic_id")
    val topicId: Long = 0,
    @SerialName("linked_post_number")
    val linkedPostNumber: Int? = null,
    val title: String = "",
    @SerialName("fancy_title")
    val fancyTitle: String = "",
    val excerpt: String = "",
    @SerialName("created_at")
    val createdAt: String = "",
    val name: String? = null,
    @SerialName("reminder_at")
    val reminderAt: String? = null,
    val user: TopicListUserDto? = null,
)

@Serializable
data class SiteCategoryListDto(
    val categories: List<SiteCategoryDto> = emptyList(),
)

@Serializable
data class SiteCategoryDto(
    val id: Int,
    @SerialName("read_restricted")
    val readRestricted: Boolean? = null,
    val name: String = "",
    val slug: String = "",
    val color: String = "",
    @SerialName("text_color")
    val textColor: String = "",
    @SerialName("parent_category_id")
    val parentCategoryId: Int? = null,
    /** Null for a reader the site does not know. */
    @SerialName("notification_level")
    val notificationLevel: Int? = null,
    @SerialName("subcategory_list")
    val subcategoryList: List<SiteCategoryDto> = emptyList(),
)

@Serializable
data class TopicListUserDto(
    val id: Long,
    val username: String = "",
    /** Only the payloads that embed a full user carry this; a topic list's users do not. */
    val name: String? = null,
    @SerialName("avatar_template")
    val avatarTemplate: String = "",
    @SerialName("animated_avatar")
    val animatedAvatar: String? = null,
)

@Serializable
data class TopicResponseDto(
    val id: Long,
    val title: String,
    val archetype: String = "",
    /** Discourse's title slug; the canonical topic URL carries it (`/t/<slug>/<id>`). */
    val slug: String = "",
    @SerialName("posts_count")
    val postsCount: Int = 0,
    @SerialName("highest_post_number")
    val highestPostNumber: Int = 0,
    @SerialName("last_read_post_number")
    val lastReadPostNumber: Int? = null,
    @SerialName("last_read_post_id")
    val lastReadPostId: Long? = null,
    @SerialName("created_at")
    val createdAt: String = "",
    /** Null for a private message. */
    @SerialName("category_id")
    val categoryId: Int? = null,
    /** The reader's own topic-level bookmark; a post's own flag is the same idea one level down. */
    val bookmarked: Boolean = false,
    @SerialName("last_posted_at")
    val lastPostedAt: String = "",
    val views: Int = 0,
    val tags: JsonElement? = null,
    @SerialName("valid_reactions")
    val validReactions: List<String> = emptyList(),
    @SerialName("post_stream")
    val postStream: PostStreamDto,
    val details: TopicDetailsDto? = null,
    /**
     * The site's own suggestions for what to read after this topic, in the order it ranked them
     * (`suggested_topics`, a `SuggestedTopicSerializer` array; the key is simply absent when the
     * site has none). Each entry is the topic-list shape the feed already reads, so the same
     * mapping applies. The client never invents the order or the ids.
     */
    @SerialName("suggested_topics")
    val suggestedTopics: List<TopicDto> = emptyList(),
    /** Where `/topic/{id}` stood when this answer was made; its live updates start from here. */
    @SerialName("message_bus_last_id")
    val messageBusLastId: Long? = null,
)

@Serializable
data class TopicDetailsDto(
    @SerialName("created_by")
    val createdBy: TopicCreatedByDto? = null,
    val participants: List<TopicParticipantDto> = emptyList(),
    /**
     * The reader's own notification level for this topic, as the site's topic view reports it:
     * `0` mute, `1` regular, `2` tracking, `3` watching. Null when the site did not name one.
     */
    @SerialName("notification_level")
    val notificationLevel: Int? = null,
    @SerialName("can_create_post")
    val canCreatePost: Boolean = false,
    @SerialName("can_edit")
    val canEdit: Boolean = false,
)

/** `details.created_by`, the topic's original poster (Discourse's own BasicUserSerializer). */
@Serializable
data class TopicCreatedByDto(
    val username: String = "",
    val name: String? = null,
    @SerialName("avatar_template")
    val avatarTemplate: String = "",
    @SerialName("animated_avatar")
    val animatedAvatar: String? = null,
)

@Serializable
data class TopicParticipantDto(
    val username: String = "",
    val name: String? = null,
    @SerialName("avatar_template")
    val avatarTemplate: String = "",
    @SerialName("animated_avatar")
    val animatedAvatar: String? = null,
    @SerialName("post_count")
    val postCount: Int = 0,
)

@Serializable
data class PostStreamDto(
    val stream: List<Long> = emptyList(),
    val posts: List<PostDto>,
)

@Serializable
data class TopicPostsResponseDto(
    @SerialName("post_stream")
    val postStream: TopicPostsStreamDto,
    /**
     * The site's own ranked suggestions for what to read after the topic, carried only when the
     * read asked for them (`include_suggested=true`) and the site has any. The key is absent in
     * every other answer, so an empty list here is "the site named none". Each entry is the same
     * topic-list shape a feed's `topic_list.topics[]` uses.
     */
    @SerialName("suggested_topics")
    val suggestedTopics: List<TopicDto> = emptyList(),
)

@Serializable
data class TopicPostsStreamDto(
    val posts: List<PostDto>,
)

@Serializable
data class PostDto(
    val id: Long,
    @SerialName("post_type")
    val postType: Int? = null,
    val hidden: Boolean = false,
    @SerialName("post_number")
    val postNumber: Int? = null,
    @SerialName("reply_to_post_number")
    val replyToPostNumber: Int? = null,
    // A created topic answers with the post plus the topic it created. A reply carries none of
    // these, so they are optional; a private message's own answer is what a client navigates by.
    @SerialName("topic_id")
    val topicId: Long? = null,
    @SerialName("topic_slug")
    val topicSlug: String? = null,
    @SerialName("topic_title")
    val topicTitle: String? = null,
    @SerialName("reply_count")
    val replyCount: Int = 0,
    val username: String,
    @SerialName("name")
    val displayName: String? = null,
    @SerialName("avatar_template")
    val avatarTemplate: String = "",
    @SerialName("animated_avatar")
    val animatedAvatar: String? = null,
    @SerialName("user_title")
    val userTitle: String? = null,
    @SerialName("flair_name")
    val flairName: String? = null,
    @SerialName("flair_url")
    val flairUrl: String? = null,
    @SerialName("flair_bg_color")
    val flairBgColor: String? = null,
    @SerialName("flair_color")
    val flairColor: String? = null,
    @SerialName("created_at")
    val createdAt: String = "",
    @SerialName("updated_at")
    val updatedAt: String = "",
    val version: Int = 1,
    /** The site's own authorship and permissions for this post; the menu is built from these. */
    val yours: Boolean? = null,
    @SerialName("can_edit")
    val canEdit: Boolean? = null,
    @SerialName("can_delete")
    val canDelete: Boolean? = null,
    @SerialName("can_recover")
    val canRecover: Boolean? = null,
    @SerialName("can_view_edit_history")
    val canViewHistory: Boolean? = null,
    @SerialName("actions_summary")
    val actionsSummary: List<PostActionSummaryDto> = emptyList(),
    @SerialName("deleted_at")
    val deletedAt: String? = null,
    /** The markdown the site stores; present on a post's own read, absent in a topic window. */
    val raw: String? = null,
    @SerialName("reactions")
    val reactions: List<PostReactionDto> = emptyList(),
    @SerialName("current_user_reaction")
    val currentUserReaction: CurrentUserReactionDto? = null,
    @SerialName("reaction_users_count")
    val reactionUsersCount: Int = 0,
    @SerialName("bookmarked")
    val bookmarked: Boolean? = null,
    /** discourse-boosts: absent on a site without the plugin, or a read that did not load them. */
    val boosts: List<BoostDto> = emptyList(),
    @SerialName("can_boost")
    val canBoost: Boolean? = null,
    @SerialName("cooked")
    val cookedHtml: String,
    /** True when `cooked` is the site's sentence about a hidden post rather than the post. */
    @SerialName("cooked_hidden")
    val cookedHidden: Boolean = false,
    @SerialName("can_see_hidden_post")
    val canSeeHiddenPost: Boolean = false,
    @SerialName("action_code")
    val actionCode: String? = null,
    @SerialName("action_code_who")
    val actionCodeWho: String? = null,
    val polls: List<DiscoursePollDto> = emptyList(),
    @SerialName("polls_votes")
    val pollsVotes: Map<String, List<PollVoteDto>> = emptyMap(),
)

/** The answer to `GET /posts/{id}/cooked.json`: the body alone. */
@Serializable
data class PostCookedDto(val cooked: String)

/** The answer to `PUT /posts/{id}.json`: Discourse's `posts#update` wraps the post under `post`. */
@Serializable
data class PostUpdateResponseDto(
    val post: PostDto,
)

@Serializable
data class DiscoursePollDto(
    val id: Long = 0,
    val name: String,
    val type: String? = null,
    val status: String? = null,
    @SerialName("public")
    val isPublic: Boolean? = null,
    val results: String? = null,
    val voters: Int? = null,
    @SerialName("chart_type")
    val chartType: String? = null,
    val title: String? = null,
    val min: Int? = null,
    val max: Int? = null,
    val step: Int? = null,
    @SerialName("closed_at")
    val closedAt: String? = null,
    @SerialName("ranked_choice_outcome")
    val rankedOutcome: RankedPollOutcomeDto? = null,
    val options: List<DiscoursePollOptionDto> = emptyList(),
)

@Serializable
data class DiscoursePollOptionDto(
    val id: String,
    val html: String = "",
    /** Missing, not null, while the reader may not see results. */
    val votes: Int? = null,
    /** Only a vote response carries the reader's own selection. */
    val chosen: Boolean = false,
)

/** What a ranked poll's rounds came to, once the reader may see results; null before any vote. */
@Serializable
data class RankedPollOutcomeDto(
    @SerialName("winning_candidate")
    val winner: RankedPollCandidateDto? = null,
    @SerialName("tied_candidates")
    val tied: List<RankedPollCandidateDto>? = null,
)

@Serializable
data class RankedPollCandidateDto(val html: String = "")

/** One option of a `polls_votes` entry: a plain digest, or a ranked `{digest, rank}` object. */
@Serializable(with = PollVoteDtoSerializer::class)
data class PollVoteDto(
    val digest: String,
    val rank: Int? = null,
)

/** The answer to `PUT`/`DELETE /polls/vote`: the poll's new state, and the reader's selection. */
@Serializable
data class PollVoteResponseDto(
    val poll: DiscoursePollDto? = null,
    val vote: List<PollVoteDto> = emptyList(),
)

@Serializable
data class PostReactionDto(
    val id: String,
    val count: Int = 0,
    @SerialName("icon")
    val icon: String? = null,
)

/** One boost, the plugin's `BoostSerializer`, both on a post and as the create's bare answer. */
@Serializable
data class BoostDto(
    val id: Long,
    val cooked: String = "",
    @SerialName("can_delete")
    val canDelete: Boolean? = null,
    val user: BoostUserDto? = null,
)

@Serializable
data class BoostUserDto(
    val username: String = "",
    val name: String? = null,
    @SerialName("avatar_template")
    val avatarTemplate: String = "",
)

internal fun BoostDto.toModel(): PostBoost = PostBoost(
    id = id,
    cookedHtml = cooked,
    username = user?.username.orEmpty(),
    name = user?.name.orEmpty(),
    avatarTemplate = user?.avatarTemplate.orEmpty(),
    canDelete = canDelete == true,
)

@Serializable
data class CurrentUserReactionDto(
    val id: String,
)

@Serializable
data class ReactionUsersResponseDto(
    @SerialName("reaction_users")
    val reactionUsers: List<PostReactionUsersGroupDto> = emptyList(),
)

@Serializable
data class PostReactionUsersGroupDto(
    val id: String,
    val count: Int = 0,
    val users: List<PostReactionUserDto> = emptyList(),
)

@Serializable
data class PostReactionUserDto(
    val id: Long? = null,
    val username: String,
    @SerialName("name")
    val displayName: String? = null,
    @SerialName("avatar_template")
    val avatarTemplate: String = "",
    @SerialName("animated_avatar")
    val animatedAvatar: String? = null,
    @SerialName("can_undo")
    val canUndo: Boolean = false,
    @SerialName("created_at")
    val createdAt: String = "",
)

@Serializable
data class PollVotersResponseDto(
    val voters: Map<String, List<PollVoterDto>> = emptyMap(),
)

@Serializable
data class PollVoterDto(
    val id: Long? = null,
    val username: String = "",
    @SerialName("name")
    val displayName: String? = null,
    @SerialName("avatar_template")
    val avatarTemplate: String = "",
    val title: String? = null,
    val user: PollVoterUserDto? = null,
)

@Serializable
data class PollVoterUserDto(
    val id: Long? = null,
    val username: String = "",
    @SerialName("name")
    val displayName: String? = null,
    @SerialName("avatar_template")
    val avatarTemplate: String = "",
)

typealias EmojiGroupsDto = Map<String, List<EmojiDto>>

@Serializable
data class EmojiDto(
    val name: String,
    val url: String,
    val group: String? = null,
)

@Serializable
data class CurrentSessionResponseDto(
    @SerialName("current_user")
    val currentUser: kotlinx.serialization.json.JsonElement,
)

@Serializable
data class CurrentUserDto(
    val id: Long? = null,
    val username: String = "",
    val name: String = "",
    @SerialName("avatar_template")
    val avatarTemplate: String = "",
    /**
     * `current_user.user_option` from `CurrentUserSerializer`'s embedded `CurrentUserOptionSerializer`.
     * Only the presence switch is mapped here; the preferences screen reads `GET /u/{username}.json`.
     */
    @SerialName("user_option")
    val userOption: CurrentUserOptionDto? = null,
)

/** The part of `current_user.user_option` the presence backend reads. */
@Serializable
data class CurrentUserOptionDto(
    /** Whether the reader asked not to appear in presence; null when the site omitted it. */
    @SerialName("hide_presence")
    val hidePresence: Boolean? = null,
)

internal fun CurrentUserDto.toSessionUserSummary(): SessionUserSummary? {
    val normalizedUsername = username.takeIf { it.isNotBlank() } ?: return null
    return SessionUserSummary(
        username = normalizedUsername,
        displayName = name.takeIf { it.isNotBlank() } ?: normalizedUsername,
        avatarTemplate = avatarTemplate,
    )
}

@Serializable
data class UserProfileResponseDto(
    val user: UserDto,
)

/**
 * The reader's own payload read for its preferences: just enough of `user` to reach
 * `user_option`, which is the object the settings screens draw from. It is present only when the
 * username asked for is the signed-in reader.
 */
@Serializable
data class UserPreferencesResponseDto(
    val user: PreferencesUserDto,
)

@Serializable
data class PreferencesUserDto(
    val username: String = "",
    @SerialName("user_option")
    val userOption: UserOptionDto? = null,
    @SerialName("muted_usernames")
    val mutedUsernames: List<String> = emptyList(),
    @SerialName("ignored_usernames")
    val ignoredUsernames: List<String> = emptyList(),
    @SerialName("can_ignore_users")
    val canIgnoreUsers: Boolean = false,
    @SerialName("user_auth_tokens")
    val userAuthTokens: List<UserAuthTokenDto> = emptyList(),
)

/** One entry of `user_auth_tokens`; `client_ip` is deliberately not read. */
@Serializable
data class UserAuthTokenDto(
    val id: Long,
    val browser: String? = null,
    val os: String? = null,
    val device: String? = null,
    val location: String? = null,
    @SerialName("seen_at")
    val seenAt: String? = null,
    @SerialName("is_active")
    val isActive: Boolean = false,
)

@Serializable
data class UserOptionDto(
    @SerialName("like_notification_frequency")
    val likeNotificationFrequency: Int? = null,
    @SerialName("notify_on_linked_posts")
    val notifyOnLinkedPosts: Boolean? = null,
    @SerialName("notification_level_when_replying")
    val notificationLevelWhenReplying: Int? = null,
    @SerialName("auto_track_topics_after_msecs")
    val autoTrackTopicsAfterMsecs: Int? = null,
    @SerialName("new_topic_duration_minutes")
    val newTopicDurationMinutes: Int? = null,
    @SerialName("allow_private_messages")
    val allowPrivateMessages: Boolean? = null,
    @SerialName("hide_profile")
    val hideProfile: Boolean? = null,
    @SerialName("email_level")
    val emailLevel: Int? = null,
    @SerialName("email_messages_level")
    val emailMessagesLevel: Int? = null,
    @SerialName("email_digests")
    val emailDigests: Boolean? = null,
    @SerialName("digest_after_minutes")
    val digestAfterMinutes: Int? = null,
)

/** `PUT /u/{username}.json` answers `{"success":"OK",...}` and the updated user. */
@Serializable
data class PreferencesUpdateResponseDto(
    val success: String = "",
)

internal fun UserPreferencesResponseDto.toModel(): UserPreferences? {
    val option = user.userOption ?: return null
    return UserPreferences(
        likeNotificationFrequency = option.likeNotificationFrequency ?: 0,
        notifyOnLinkedPosts = option.notifyOnLinkedPosts ?: true,
        notificationLevelWhenReplying = option.notificationLevelWhenReplying ?: 2,
        autoTrackTopicsAfterMsecs = option.autoTrackTopicsAfterMsecs ?: 300000,
        newTopicDurationMinutes = option.newTopicDurationMinutes ?: 2880,
        allowPrivateMessages = option.allowPrivateMessages ?: true,
        hideProfile = option.hideProfile ?: false,
        emailLevel = option.emailLevel ?: 1,
        emailMessagesLevel = option.emailMessagesLevel ?: 0,
        emailDigests = option.emailDigests ?: true,
        digestAfterMinutes = option.digestAfterMinutes ?: 10080,
        mutedUsernames = user.mutedUsernames,
        ignoredUsernames = user.ignoredUsernames,
        canIgnoreUsers = user.canIgnoreUsers,
        devices = user.userAuthTokens.map { token ->
            LoginDevice(
                id = token.id,
                browser = token.browser.orEmpty(),
                os = token.os.orEmpty(),
                device = token.device.orEmpty(),
                location = token.location.orEmpty(),
                seenAt = token.seenAt?.let { runCatching { java.time.Instant.parse(it).epochSecond }.getOrNull() } ?: 0L,
                current = token.isActive,
            )
        },
    )
}

@Serializable
data class UserDto(
    val username: String,
    @SerialName("name")
    val displayName: String? = null,
    @SerialName("bio_cooked")
    val bio: String? = null,
    @SerialName("avatar_template")
    val avatarTemplate: String = "",
    @SerialName("animated_avatar")
    val animatedAvatar: String? = null,
    @SerialName("flair_name")
    val flairName: String? = null,
    @SerialName("flair_url")
    val flairUrl: String? = null,
    @SerialName("flair_bg_color")
    val flairBgColor: String? = null,
    @SerialName("flair_color")
    val flairColor: String? = null,
    @SerialName("trust_level")
    val trustLevel: Int = 0,
    val title: String? = null,
    @SerialName("badge_count")
    val badgeCount: Int = 0,
    @SerialName("time_read")
    val timeRead: Int = 0,
    @SerialName("recent_time_read")
    val recentTimeRead: Int = 0,
    @SerialName("created_at")
    val createdAt: String? = null,
    @SerialName("last_seen_at")
    val lastSeenAt: String? = null,
    @SerialName("last_posted_at")
    val lastPostedAt: String? = null,
    @SerialName("profile_view_count")
    val profileViewCount: Int = 0,
    val admin: Boolean = false,
    val moderator: Boolean = false,
    @SerialName("gamification_score")
    val gamificationScore: Int = 0,
    @SerialName("cakedate")
    val cakeDate: String? = null,
    @SerialName("total_followers")
    val totalFollowers: Int = 0,
    @SerialName("total_following")
    val totalFollowing: Int = 0,
    @SerialName("accepted_answers")
    val acceptedAnswers: Int = 0,
    @SerialName("primary_group_name")
    val primaryGroupName: String? = null,
    // Optional fields: a public profile the reader may not act on sends none of these.
    val location: String? = null,
    val website: String? = null,
    @SerialName("website_name")
    val websiteName: String? = null,
    @SerialName("can_send_private_message_to_user")
    val canSendPrivateMessage: Boolean = false,
    @SerialName("can_chat_user")
    val canChatUser: Boolean = false,
    @SerialName("can_follow")
    val canFollow: Boolean = false,
    @SerialName("is_followed")
    val isFollowed: Boolean = false,
    @SerialName("can_mute_user")
    val canMuteUser: Boolean = false,
    @SerialName("can_ignore_user")
    val canIgnoreUser: Boolean = false,
    val muted: Boolean = false,
    val ignored: Boolean = false,
)

@Serializable
data class UserSummaryResponseDto(
    @SerialName("user_summary")
    val userSummary: UserSummaryDto = UserSummaryDto(),
    /** The badge definitions the summary's own grants refer to; the same join as user-badges. */
    val badges: List<BadgeDto> = emptyList(),
)

@Serializable
data class UserSummaryDto(
    @SerialName("topic_count")
    val topicCount: Int = 0,
    @SerialName("post_count")
    val postCount: Int = 0,
    @SerialName("likes_given")
    val likesGiven: Int = 0,
    @SerialName("likes_received")
    val likesReceived: Int = 0,
    @SerialName("days_visited")
    val daysVisited: Int = 0,
    @SerialName("posts_read_count")
    val postsReadCount: Int = 0,
    @SerialName("topics_entered")
    val topicsEntered: Int = 0,
    @SerialName("bookmark_count")
    val bookmarkCount: Int = 0,
    @SerialName("time_read")
    val timeRead: Int = 0,
)

@Serializable
data class UserBadgesResponseDto(
    @SerialName("user_badges")
    val userBadges: List<UserBadgeGrantDto> = emptyList(),
    val badges: List<BadgeDto> = emptyList(),
)

@Serializable
data class UserBadgeGrantDto(
    val id: Long,
    @SerialName("badge_id")
    val badgeId: Long = 0,
    @SerialName("granted_at")
    val grantedAt: String = "",
    val count: Int = 1,
    /** Some payloads (the profile endpoint's own badge block) flatten the definition in. */
    val name: String? = null,
    val description: String? = null,
    val icon: String? = null,
    @SerialName("image_url")
    val imageUrl: String? = null,
)

@Serializable
data class BadgeDto(
    val id: Long,
    val name: String = "",
    val description: String = "",
    val icon: String? = null,
    @SerialName("image_url")
    val imageUrl: String? = null,
)

@Serializable
data class CsrfResponseDto(
    val csrf: String,
)

internal fun EmojiGroupsDto.toEmojiCatalog(): Map<String, String> =
    values.flatten().associate { emoji -> emoji.name to emoji.url }

internal fun EmojiGroupsDto.toEmojiCategories(): List<DiscourseEmojiCategory> =
    entries.mapNotNull { (groupName, emojis) ->
        val items = emojis.mapNotNull { emoji ->
            val name = emoji.name.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val url = emoji.url.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            DiscourseEmoji(name = name, url = url)
        }.distinctBy { it.name }
        if (items.isEmpty()) {
            null
        } else {
            DiscourseEmojiCategory(
                id = groupName,
                title = emojiGroupTitle(groupName),
                emojis = items,
            )
        }
    }

private fun emojiGroupTitle(groupName: String): String =
    groupName.replace('_', ' ')
        .replace('&', '/')
        .split(' ')
        .filter { it.isNotBlank() }
        .joinToString(" ") { word ->
            word.replaceFirstChar { char -> char.titlecase() }
        }

internal fun ReactionUsersResponseDto.toModel(): List<PostReactionUsersGroup> =
    reactionUsers.map { group ->
        PostReactionUsersGroup(
            id = group.id,
            count = group.count,
            users = group.users.map { user ->
                PostReactionUser(
                    id = user.id ?: 0L,
                    username = user.username,
                    displayName = user.displayName.orEmpty(),
                    avatarTemplate = user.avatarTemplate,
                    animatedAvatarUrl = user.animatedAvatar.orEmpty(),
                    canUndo = user.canUndo,
                    createdAt = user.createdAt,
                )
            },
        )
    }

internal fun PollVotersResponseDto.toModel(): List<PostReactionUsersGroup> =
    voters.map { (optionId, voters) ->
        val users = voters.mapNotNull { voter -> voter.toPostReactionUser() }
            .distinctBy { user -> user.username }
        PostReactionUsersGroup(
            id = optionId,
            // Pagination uses the number of slots consumed before filtering or deduplication.
            count = voters.size,
            users = users,
        )
    }.filter { group -> group.id.isNotBlank() }

internal fun PollVoterDto.toPostReactionUser(): PostReactionUser? {
    val resolvedUsername = user?.username?.takeIf { it.isNotBlank() } ?: username.takeIf { it.isNotBlank() }
        ?: return null
    val resolvedDisplayName = user?.displayName?.takeIf { it.isNotBlank() }
        ?: displayName?.takeIf { it.isNotBlank() }
        ?: resolvedUsername
    val resolvedAvatar = user?.avatarTemplate?.takeIf { it.isNotBlank() }
        ?: avatarTemplate
    return PostReactionUser(
        id = user?.id ?: id ?: 0L,
        username = resolvedUsername,
        displayName = resolvedDisplayName,
        avatarTemplate = resolvedAvatar,
    )
}

internal fun TopicListResponseDto.toModel(): TopicListPage = TopicListPage(
    topics = topicList.topics.map { topic ->
        topic.toTopicSummary(
            usersById = users.associateBy(TopicListUserDto::id),
        )
    },
    moreTopicsUrl = topicList.moreTopicsUrl,
)

internal fun SearchResponseDto.toModel(): SearchResult {
    val usersById = users.mapNotNull { user ->
        user.id?.let { id ->
            TopicListUserDto(
                id = id,
                username = user.username,
                avatarTemplate = user.avatarTemplate,
                animatedAvatar = user.animatedAvatar,
            )
        }
    }.associateBy(TopicListUserDto::id)
    val usersByUsername = users.mapNotNull { user ->
        user.username.takeIf(String::isNotBlank)?.let { username ->
            username to posterUser(
                username = username,
                avatarTemplate = user.avatarTemplate,
                animatedAvatarUrl = user.animatedAvatar.orEmpty(),
            )
        }
    }.toMap()
    val topicHits = topics.map { topic ->
        topic.toTopicSummary(
            usersById = usersById,
            usersByUsername = usersByUsername,
        )
    }
    val postTopicHits = posts.map { post -> post.toTopicSummary() }
    return SearchResult(
        topics = topicHits,
        posts = postTopicHits,
        users = users.mapNotNull { user ->
            user.username.takeIf(String::isNotBlank)?.let { username ->
                SearchUserSummary(
                    username = username,
                    name = user.name.orEmpty(),
                    avatarTemplate = user.avatarTemplate,
                    animatedAvatarUrl = user.animatedAvatar.orEmpty(),
                )
            }
        },
        hasMore = groupedSearchResult?.let { result ->
            result.moreTopics == true || result.morePosts == true || result.moreFullPageResults == true
        } ?: false,
    )
}

internal fun HashtagSearchResponseDto.toModel(): List<MentionCandidate> =
    results.filter { it.ref.isNotBlank() }.map { hashtag ->
        MentionCandidate(
            username = hashtag.ref,
            displayName = hashtag.text,
            hashtagKind = when (hashtag.type) {
                "category" -> "版块"
                "tag" -> "标签"
                else -> "频道"
            },
        )
    }

internal fun MentionSearchResponseDto.toModel(): MentionSearchResult = MentionSearchResult(
    candidates = users.mapNotNull { user ->
        user.username.takeIf(String::isNotBlank)?.let { username ->
            MentionCandidate(
                username = username,
                displayName = user.name.orEmpty(),
                avatarTemplate = user.avatarTemplate,
                animatedAvatarUrl = user.animatedAvatar.orEmpty(),
                priorityGroup = user.priorityGroup,
            )
        }
    } + groups.mapNotNull { group ->
        group.name.takeIf(String::isNotBlank)?.let { name ->
            MentionCandidate(
                username = name,
                displayName = group.fullName.orEmpty().ifBlank { name },
                isGroup = true,
                flairUrl = group.flairUrl.orEmpty(),
                userCount = group.userCount,
            )
        }
    },
)

internal fun SiteResponseDto.toModel(): List<CategorySummary> = (
    categories.takeIf { it.isNotEmpty() } ?: categoryList?.categories.orEmpty()
    ).flatMap { category ->
    category.flattenedModels()
}

internal fun TagsResponseDto.toModel(): List<Tag> = tags.map { tag -> tag.toModel() }

internal fun TagSearchResponseDto.toModel(): TagChoices = TagChoices(
    tags = results.filterNot { it.disabled }.map { tag -> tag.toModel() },
    requiredGroup = requiredTagGroup?.name?.takeIf { it.isNotBlank() },
    requiredCount = requiredTagGroup?.minCount ?: 0,
)

private fun TagDto.toModel(): Tag = Tag(
    id = id,
    name = text.takeIf { it.isNotBlank() } ?: name,
    // A tag without a slug of its own is addressed as `<id>-tag`, which is what the site substitutes
    // into the answer and into the route.
    slug = slug.takeIf { it.isNotBlank() } ?: "$id-tag",
    count = count,
)

internal fun UserBookmarksResponseDto.toModel(): List<Bookmark> =
    (list?.bookmarks ?: bookmarks).map { bookmark -> bookmark.toModel() }

private fun UserBookmarkDto.toModel(): Bookmark = Bookmark(
    id = id,
    topicId = topicId,
    postId = bookmarkableId ?: 0L,
    postNumber = linkedPostNumber ?: 0,
    title = fancyTitle.takeIf { it.isNotBlank() } ?: title,
    // The site computes a bookmark's excerpt from the post's cooked HTML, so it arrives as markup
    // ("<a name=\"p-123\" class=\"anchor\">..."). A row draws one line of text, so the excerpt is
    // read as text before it reaches the cell.
    excerpt = excerpt.plainTextFromHtml(),
    createdAt = createdAt,
    authorUsername = user?.username.orEmpty(),
    authorDisplayName = user?.name.orEmpty(),
    authorAvatarTemplate = user?.avatarTemplate.orEmpty(),
    name = name.orEmpty(),
    reminderAt = reminderAt.orEmpty(),
)

internal fun PostRevisionDto.toModel(): PostRevision = PostRevision(
    version = currentVersion,
    versionCount = versionCount,
    previous = previousRevision,
    next = nextRevision,
    editor = displayUsername.orEmpty(),
    editedAt = createdAt,
    reason = editReason.orEmpty(),
    bodyDiff = bodyChanges?.inlineMarkdown.orEmpty(),
    titleDiff = titleChanges?.inline.orEmpty(),
    tags = tagsChanges?.let { it.previous to it.current },
    categories = categoryChanges?.let { it.previous to it.current },
)

internal fun SiteDraftDto.toModel(): SiteDraft {
    val fields = draftFields(data)
    fun text(name: String) = (fields[name] as? JsonPrimitive)?.contentOrNull.orEmpty()
    return SiteDraft(
        key = key,
        sequence = sequence,
        data = data,
        savedAt = createdAt,
        topicId = topicId ?: 0,
        topicTitle = title.orEmpty(),
        action = text("action"),
        raw = text("reply"),
        title = text("title"),
        categoryId = text("categoryId").toIntOrNull(),
        tags = fields["tags"].topicTags().filter { it.id > 0 },
        recipients = text("recipients"),
        postId = text("postId").toLongOrNull() ?: 0,
        originalText = text("original_text"),
    )
}

/** The web composer's fields in a draft; one that cannot be read has none. */
internal fun draftFields(data: String): JsonObject =
    runCatching { NetworkJson.instance.parseToJsonElement(data) as JsonObject }.getOrDefault(JsonObject(emptyMap()))

/** A topic's tags with their ids; a site that sends only names leaves the ids 0. */
private fun JsonElement?.topicTags(): List<Tag> = (this as? JsonArray).orEmpty().mapNotNull { element ->
    val id = ((element as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0
    topicTagNameOrNull(element)?.let { name -> Tag(id = id, name = name, slug = "$id-tag") }
}

internal fun CategoriesResponseDto.toModel(): List<CategorySummary> =
    categoryList?.categories.orEmpty().flatMap { category -> category.flattenedModels() }

internal fun TopicResponseDto.toModel(
    emojiCatalog: Map<String, String> = emptyMap(),
    emojiCategories: List<DiscourseEmojiCategory> = emptyList(),
): TopicDetail {
    val streamPostIds = postStream.stream.ifEmpty { postStream.posts.map { it.id } }
    return TopicDetail(
        id = id,
        title = title,
        archetype = archetype,
        slug = slug,
        highestPostNumber = highestPostNumber,
        lastReadPostNumber = lastReadPostNumber ?: 0,
        lastReadPostId = lastReadPostId,
        categoryId = categoryId ?: 0,
        canEdit = details?.canEdit == true,
        canCreatePost = details?.canCreatePost == true,
        bookmarked = bookmarked,
        createdBy = details?.createdBy?.toModel(),
        notificationLevel = details?.notificationLevel ?: 1,
        posts = postStream.posts.map { post -> post.toModel(emojiCatalog = emojiCatalog) },
        participants = details?.participants.orEmpty().mapNotNull { participant ->
            participant.username.takeIf(String::isNotBlank)?.let { username ->
                MentionCandidate(
                    username = username,
                    displayName = participant.name.orEmpty(),
                    avatarTemplate = participant.avatarTemplate,
                    animatedAvatarUrl = participant.animatedAvatar.orEmpty(),
                    postCount = participant.postCount.coerceAtLeast(0),
                )
            }
        },
        createdAt = createdAt,
        lastPostedAt = lastPostedAt,
        viewCount = views,
        tags = tags.topicTags(),
        validReactions = validReactions,
        emojiCatalog = emojiCatalog,
        emojiCategories = emojiCategories,
        totalPosts = postsCount.takeIf { it > 0 } ?: streamPostIds.size,
        streamPostIds = streamPostIds,
        messageBusLastId = messageBusLastId,
        suggestedTopics = suggestedTopics.map { topic -> topic.toTopicSummary(usersById = emptyMap()) },
    )
}

internal fun TopicPostsResponseDto.toModel(
    emojiCatalog: Map<String, String> = emptyMap(),
): TopicPostsPage =
    TopicPostsPage(
        posts = postStream.posts.map { post -> post.toModel(emojiCatalog = emojiCatalog) },
        suggestedTopics = suggestedTopics.map { topic -> topic.toTopicSummary(usersById = emptyMap()) },
    )

private fun TopicCreatedByDto.toModel(): MentionCandidate? {
    val name = username.takeIf(String::isNotBlank) ?: return null
    return MentionCandidate(
        username = name,
        displayName = this.name.orEmpty(),
        avatarTemplate = avatarTemplate,
        animatedAvatarUrl = animatedAvatar.orEmpty(),
    )
}

internal fun UserProfileResponseDto.toModel(): UserProfile = UserProfile(
    username = user.username,
    displayName = user.displayName.orEmpty(),
    bio = user.bio.orEmpty(),
    avatarTemplate = user.avatarTemplate,
    animatedAvatarUrl = user.animatedAvatar.orEmpty(),
    flairName = user.flairName.orEmpty(),
    flairUrl = user.flairUrl.orEmpty(),
    flairBgColor = user.flairBgColor.orEmpty(),
    flairColor = user.flairColor.orEmpty(),
    trustLevel = user.trustLevel,
    title = user.title.orEmpty(),
    badgeCount = user.badgeCount,
    timeRead = user.timeRead,
    recentTimeRead = user.recentTimeRead,
    createdAt = user.createdAt.orEmpty(),
    lastSeenAt = user.lastSeenAt.orEmpty(),
    lastPostedAt = user.lastPostedAt.orEmpty(),
    profileViewCount = user.profileViewCount,
    admin = user.admin,
    moderator = user.moderator,
    gamificationScore = user.gamificationScore,
    cakeDate = user.cakeDate.orEmpty(),
    totalFollowers = user.totalFollowers,
    totalFollowing = user.totalFollowing,
    acceptedAnswers = user.acceptedAnswers,
    primaryGroupName = user.primaryGroupName.orEmpty(),
    location = user.location.orEmpty(),
    website = user.website.orEmpty(),
    websiteName = user.websiteName.orEmpty(),
    canSendPrivateMessage = user.canSendPrivateMessage,
    canChatUser = user.canChatUser,
    canFollow = user.canFollow,
    isFollowed = user.isFollowed,
    canMuteUser = user.canMuteUser,
    canIgnoreUser = user.canIgnoreUser,
    muted = user.muted,
    ignored = user.ignored,
)

internal fun UserSummaryResponseDto.toModel(): UserSummary = UserSummary(
    topicCount = userSummary.topicCount,
    postCount = userSummary.postCount,
    likesGiven = userSummary.likesGiven,
    likesReceived = userSummary.likesReceived,
    daysVisited = userSummary.daysVisited,
    postsReadCount = userSummary.postsReadCount,
    topicsEntered = userSummary.topicsEntered,
    bookmarkCount = userSummary.bookmarkCount,
    timeRead = userSummary.timeRead,
)

/**
 * The badges list joins each grant with its definition by `badge_id`. A payload that already
 * carries the definition on the grant (the profile endpoint's flattened badge block) is read as
 * it is; a grant whose definition is missing is dropped rather than drawn as a nameless row.
 */
internal fun UserBadgesResponseDto.toModel(): List<UserBadge> {
    val definitions = badges.associateBy(BadgeDto::id)
    return userBadges.mapNotNull { grant ->
        val definition = definitions[grant.badgeId]
        val name = grant.name?.takeIf(String::isNotBlank) ?: definition?.name.orEmpty()
        if (name.isBlank()) {
            return@mapNotNull null
        }
        UserBadge(
            id = grant.id,
            badgeId = grant.badgeId,
            name = name,
            description = (grant.description ?: definition?.description.orEmpty()).plainTextFromHtml(),
            icon = grant.icon ?: definition?.icon.orEmpty(),
            imageUrl = grant.imageUrl ?: definition?.imageUrl.orEmpty(),
            grantedAt = grant.grantedAt,
            count = grant.count.coerceAtLeast(1),
        )
    }
}

/** Discourse's fixed id for the like, the one post action type that is not a report. */
private const val LIKE_ACTION_ID = 2

internal fun PostDto.toModel(
    emojiCatalog: Map<String, String> = emptyMap(),
): Post {
    return Post(
        id = id,
        postNumber = postNumber,
        replyToPostNumber = replyToPostNumber,
        authorUsername = username,
        authorDisplayName = displayName.orEmpty(),
        authorAvatarTemplate = avatarTemplate,
        authorAnimatedAvatarUrl = animatedAvatar.orEmpty(),
        authorTitle = userTitle.orEmpty(),
        authorFlairName = flairName.orEmpty(),
        authorFlairUrl = flairUrl.orEmpty(),
        authorFlairBgColor = flairBgColor.orEmpty(),
        authorFlairColor = flairColor.orEmpty(),
        createdAt = createdAt,
        updatedAt = updatedAt,
        editCount = (version - 1).coerceAtLeast(0),
        replyCount = replyCount,
        currentUserReaction = currentUserReaction?.id,
        reactionUsersCount = reactionUsersCount,
        reactions = reactions.map { reaction ->
            PostReaction(
                id = reaction.id,
                count = reaction.count,
                iconUrl = reaction.icon ?: emojiCatalog[reaction.id],
                reacted = reaction.id == currentUserReaction?.id,
            )
        },
        isBookmarked = bookmarked == true,
        boosts = boosts.map { boost -> boost.toModel() },
        canBoost = canBoost == true,
        yours = yours == true,
        canEdit = canEdit == true,
        canDelete = canDelete == true,
        canRecover = canRecover == true,
        canViewHistory = canViewHistory == true,
        reportReasonIds = actionsSummary.filter { it.canAct && it.id != LIKE_ACTION_ID }.map { it.id },
        isDeleted = deletedAt != null,
        deletedAt = deletedAt.orEmpty(),
        raw = raw.orEmpty(),
        actionCode = actionCode.orEmpty(),
        actionWho = actionCodeWho.orEmpty(),
        canRevealHidden = cookedHidden && canSeeHiddenPost,
        visibleRegularPost = postType == 1 && !hidden && !cookedHidden,
        cookedHtml = cookedHtml,
        imageUrls = Regex("<img[^>]+src=\\\"([^\\\"]+)\\\"")
            .findAll(cookedHtml)
            .map { match -> match.groupValues[1] }
            .toList(),
        // The rendered body no longer needs the poll's state written into it: the poll is drawn
        // from this model, and the cooked HTML only says where the poll sits.
        polls = polls.map { poll -> poll.toModel(votes = pollsVotes[poll.name].orEmpty()) },
    )
}

/**
 * A write that created a topic - a new topic or a private message - answers with the post and the
 * topic the site made for it. The topic id is the whole point: a private message has no list to
 * return to, so its screen opens the topic the writer just created. A site that answers without one
 * left nothing to open, and that is a failure rather than a silent success.
 */
internal fun PostDto.toCreatedTopic(): CreatedTopic {
    val createdTopicId = topicId
        ?: throw IllegalStateException("the site answered a created post without a topic id")
    return CreatedTopic(
        topicId = createdTopicId,
        slug = topicSlug.orEmpty(),
        title = topicTitle.orEmpty(),
    )
}

internal fun DiscoursePollDto.toModel(
    votes: List<PollVoteDto> = emptyList(),
): PostPoll = PostPoll(
    id = id,
    name = name,
    type = type.orEmpty().ifBlank { "regular" },
    status = status.orEmpty().ifBlank { "open" },
    results = results.orEmpty().ifBlank { "always" },
    title = title.orEmpty(),
    options = options.map { option ->
        PostPollOption(
            id = option.id,
            // An option's html is markup ("<strong>Tool B</strong>"); the poll button draws text.
            label = Jsoup.parse(option.html).text().ifBlank { option.id },
            votes = option.votes,
            chosen = option.chosen,
        )
    },
    voters = voters ?: 0,
    chartType = chartType.orEmpty(),
    isPublic = isPublic == true,
    min = min,
    max = max,
    step = step,
    closedAt = closedAt.orEmpty(),
    votes = votes.map { vote -> PostPollVote(digest = vote.digest, rank = vote.rank) },
    rankedWinners = rankedOutcome?.let { outcome -> outcome.winner?.let(::listOf) ?: outcome.tied }.orEmpty()
        .map { Jsoup.parse(it.html).text() },
)


private fun TopicDto.toTopicSummary(
    usersById: Map<Long, TopicListUserDto>,
    usersByUsername: Map<String, PosterUser> = emptyMap(),
): TopicSummary {
    val posterUser = posters.primaryPosterOrNull()?.let { poster ->
        poster.user?.let { user ->
            posterUser(
                username = user.username,
                avatarTemplate = user.avatarTemplate,
                animatedAvatarUrl = user.animatedAvatar.orEmpty(),
            )
        } ?: poster.userId
            ?.let(usersById::get)
            ?.let { user ->
                posterUser(
                    username = user.username,
                    avatarTemplate = user.avatarTemplate,
                    animatedAvatarUrl = user.animatedAvatar.orEmpty(),
                )
            }
    }
    val recentPosterUser = posters.mostRecentPosterOrNull()?.let { poster ->
        poster.user?.let { user ->
            posterUser(
                username = user.username,
                avatarTemplate = user.avatarTemplate,
                animatedAvatarUrl = user.animatedAvatar.orEmpty(),
            )
        } ?: poster.userId
            ?.let(usersById::get)
            ?.let { user ->
                posterUser(
                    username = user.username,
                    avatarTemplate = user.avatarTemplate,
                    animatedAvatarUrl = user.animatedAvatar.orEmpty(),
                )
            }
    }
    val resolvedPosterUser = posterUser?.let { embedded ->
        usersByUsername[embedded.username]?.let { responseUser ->
            embedded.copy(
                avatarTemplate = embedded.avatarTemplate.ifBlank { responseUser.avatarTemplate },
                animatedAvatarUrl = embedded.animatedAvatarUrl.ifBlank { responseUser.animatedAvatarUrl },
            )
        } ?: embedded
    } ?: lastPosterUsername
        ?.takeIf(String::isNotBlank)
        ?.let(usersByUsername::get)
    val resolvedRecentPosterUser = recentPosterUser?.let { embedded ->
        usersByUsername[embedded.username]?.let { responseUser ->
            embedded.copy(
                avatarTemplate = embedded.avatarTemplate.ifBlank { responseUser.avatarTemplate },
                animatedAvatarUrl = embedded.animatedAvatarUrl.ifBlank { responseUser.animatedAvatarUrl },
            )
        } ?: embedded
    }

    return TopicSummary(
        id = id,
        title = title.ifBlank { fancyTitle },
        authorUsername = resolvedPosterUser?.username.orEmpty(),
        authorAvatarTemplate = resolvedPosterUser?.avatarTemplate.orEmpty(),
        authorAnimatedAvatarUrl = resolvedPosterUser?.animatedAvatarUrl.orEmpty(),
        imageUrl = imageUrl,
        slug = slug,
        replyCount = replyCount,
        viewCount = views,
        likeCount = likeCount,
        lastPostedAt = lastPostedAt,
        categoryId = categoryId,
        lastPosterUsername = lastPosterUsername.orEmpty().ifBlank { resolvedRecentPosterUser?.username.orEmpty() },
        isPinned = pinned || pinnedGlobally,
        isPinnedGlobally = pinnedGlobally,
        isHot = isHot,
        tags = tags,
        excerpt = excerpt,
        unreadCount = if (notificationLevel != null && notificationLevel >= 2) unreadPosts else 0,
        isUnseen = unseen,
        isMuted = notificationLevel == 0,
        isClosed = closed || archived,
    )
}

private fun SearchPostDto.toTopicSummary(): TopicSummary = TopicSummary(
    id = topicId,
    title = topicTitle,
    authorUsername = username,
    authorAvatarTemplate = avatarTemplate,
    authorAnimatedAvatarUrl = animatedAvatar.orEmpty(),
    likeCount = likeCount,
    lastPostedAt = createdAt,
    categoryId = categoryId,
    lastPosterUsername = username,
    excerpt = blurb,
    targetPostNumber = postNumber,
    targetPostId = id,
    rowIdentity = "search-post:$id",
)

@Serializable
data class UserActionsResponseDto(
    @SerialName("user_actions")
    val userActions: List<UserActionDto> = emptyList(),
)

@Serializable
data class NotificationDataDto(
    @SerialName("topic_title")
    val topicTitle: String? = null,
    @SerialName("display_username")
    val displayUsername: String? = null,
    @SerialName("display_name")
    val displayName: String? = null,
    @SerialName("original_username")
    val originalUsername: String? = null,
    val username: String? = null,
    val username2: String? = null,
    val count: Int? = null,
    @SerialName("consolidated_count")
    val consolidatedCount: Int? = null,
    @SerialName("badge_name")
    val badgeName: String? = null,
    @SerialName("boost_raw")
    val boostRaw: String? = null,
    val message: String? = null,
    val title: String? = null,
    @SerialName("group_name")
    val groupName: String? = null,
    @SerialName("inbox_count")
    val inboxCount: Int? = null,
    @SerialName("badge_id")
    val badgeId: Long? = null,
    @SerialName("badge_slug")
    val badgeSlug: String? = null,
    @SerialName("bookmarkable_url")
    val bookmarkableUrl: String? = null,
    @SerialName("chat_channel_id")
    val chatChannelId: Long? = null,
    @SerialName("chat_message_id")
    val chatMessageId: Long? = null,
    @SerialName("chat_thread_id")
    val chatThreadId: Long? = null,
    @SerialName("chat_channel_title")
    val chatChannelTitle: String? = null,
    @SerialName("mentioned_by_username")
    val mentionedByUsername: String? = null,
    @SerialName("invited_by_username")
    val invitedByUsername: String? = null,
)

@Serializable
data class NotificationDto(
    val id: Long,
    @SerialName("notification_type")
    val notificationType: Int = 0,
    val read: Boolean = false,
    @SerialName("created_at")
    val createdAt: String = "",
    @SerialName("post_number")
    val postNumber: Int? = null,
    @SerialName("topic_id")
    val topicId: Long? = null,
    // A notification about no topic at all - a badge, consolidated likes - carries no slug either.
    val slug: String? = null,
    @SerialName("fancy_title")
    val fancyTitle: String? = null,
    val data: NotificationDataDto = NotificationDataDto(),
    @SerialName("acting_user_name")
    val actingUserName: String? = null,
    @SerialName("acting_user_avatar_template")
    val actingUserAvatarTemplate: String? = null,
)

@Serializable
data class NotificationsResponseDto(
    val notifications: List<NotificationDto> = emptyList(),
    @SerialName("seen_notification_id")
    val seenNotificationId: Long = 0,
    @SerialName("load_more_notifications")
    val loadMoreNotifications: String? = null,
)

@Serializable
data class UserActionDto(
    val id: Long? = null,
    @SerialName("post_id")
    val postId: Long? = null,
    @SerialName("topic_id")
    val topicId: Long = 0,
    val title: String = "",
    val excerpt: String = "",
    val username: String = "",
    @SerialName("avatar_template")
    val avatarTemplate: String = "",
    @SerialName("created_at")
    val createdAt: String = "",
    @SerialName("category_id")
    val categoryId: Int? = null,
    val slug: String = "",
    @SerialName("post_number")
    val postNumber: Int? = null,
)

// Maps a Discourse user-action feed to topic-summary rows so the profile feed can
// reuse TopicListAdapter/TopicCell. An action's topic_id may repeat (e.g. several
// replies in one topic); we keep each action as its own row to preserve order.
internal fun UserActionsResponseDto.toModel(): UserActionPage = UserActionPage(
    rawCount = userActions.size,
    items = userActions
        .filter { it.topicId > 0 && it.title.isNotBlank() }
        .map { action ->
            TopicSummary(
                id = action.topicId,
                title = action.title,
                authorUsername = action.username,
                authorAvatarTemplate = action.avatarTemplate,
                slug = action.slug,
                lastPostedAt = action.createdAt,
                categoryId = action.categoryId,
                lastPosterUsername = action.username,
                // The site computes some excerpts from the post's cooked HTML; a row draws one
                // line of text, so the markup comes off the same way a bookmark's excerpt does.
                excerpt = action.excerpt.plainTextFromHtml(),
                targetPostNumber = action.postNumber?.takeIf { it > 0 },
                targetPostId = action.postId?.takeIf { it > 0 },
                rowIdentity = action.activityRowIdentity(),
            )
        },
)

private fun UserActionDto.activityRowIdentity(): String = when {
    postId != null && postId > 0 -> "post:$postId"
    id != null && id > 0 -> "action:$id"
    else -> "fallback:$topicId:${postNumber ?: 0}:$createdAt:$username:$excerpt"
}

internal fun NotificationsResponseDto.toModel(): NotificationPage = NotificationPage(
    items = notifications.map(NotificationDto::toModel),
    nextCursor = loadMoreNotifications?.let(::parseNotificationCursor),
)

/**
 * The next page's boundary, read out of the site's own `load_more_notifications` URL
 * (`/notifications?username=…&before_created_at=…&before_id=…&limit=…`): asking with exactly
 * the pair the site issued is what keeps the page boundary where the site put it, microsecond
 * precision included. A URL without a usable pair ends the list rather than guessing one.
 */
private fun parseNotificationCursor(loadMore: String): NotificationCursor? {
    val query = loadMore.substringAfter('?', "")
    if (query.isBlank()) {
        return null
    }
    val parameters = query.split('&').mapNotNull { part ->
        val separator = part.indexOf('=')
        if (separator <= 0) {
            null
        } else {
            java.net.URLDecoder.decode(part.substring(0, separator), "UTF-8") to
                java.net.URLDecoder.decode(part.substring(separator + 1), "UTF-8")
        }
    }.toMap()
    val beforeCreatedAt = parameters["before_created_at"]?.takeIf { it.isNotBlank() }
        ?: return null
    val beforeId = parameters["before_id"]?.toLongOrNull() ?: return null
    return NotificationCursor(beforeCreatedAt, beforeId)
}

/**
 * The actor is `data.display_username` and its fallbacks, never `user_id`: the site addresses a
 * notification to the reader and keeps the actor in the data. A consolidated notification (several
 * replies the site folded into one row) has no single actor - its `display_username` is a phrase in
 * the site's own language - so the count travels instead and the row names the count.
 */
internal fun NotificationDto.toModel(): NotificationItem {
    val consolidated = data.consolidatedCount ?: 0
    val actor = if (consolidated > 1) {
        ""
    } else {
        data.displayUsername.orAlternate(
            data.originalUsername, data.mentionedByUsername, data.invitedByUsername, data.username,
        )
    }
    return NotificationItem(
        id = id,
        type = notificationType,
        isRead = read,
        createdAt = createdAt,
        topicId = topicId ?: 0,
        postNumber = postNumber?.takeIf { it > 0 },
        // `data.title` is a bookmark's own name, but a translation key everywhere else.
        title = fancyTitle.orAlternate(data.topicTitle, data.title.takeIf { data.bookmarkableUrl != null }),
        actorUsername = actor,
        actorName = if (consolidated > 1) "" else actingUserName.orEmpty(),
        actorAvatarTemplate = if (consolidated > 1) "" else actingUserAvatarTemplate.orEmpty(),
        secondUsername = if (consolidated > 1) "" else data.username2.orEmpty(),
        count = data.count ?: data.inboxCount ?: 0,
        badgeName = data.badgeName.orEmpty(),
        boostRaw = data.boostRaw.orEmpty(),
        consolidatedCount = consolidated,
        message = data.message.orEmpty(),
        groupName = data.groupName.orEmpty(),
        badgeId = data.badgeId ?: 0,
        badgeSlug = data.badgeSlug.orEmpty(),
        url = data.bookmarkableUrl.orEmpty(),
        chatChannelId = data.chatChannelId ?: 0,
        chatMessageId = data.chatMessageId ?: 0,
        chatThreadId = data.chatThreadId ?: 0,
        chatTitle = data.chatChannelTitle.orEmpty(),
    )
}

private fun String?.orAlternate(vararg alternatives: String?): String =
    alternatives.fold(this) { chosen, candidate -> chosen?.takeIf(String::isNotBlank) ?: candidate }
        .orEmpty()

private fun SiteCategoryDto.flattenedModels(): List<CategorySummary> {
    return buildList {
        add(toModel())
        subcategoryList.forEach { category ->
            addAll(category.flattenedModels())
        }
    }
}

private fun SiteCategoryDto.toModel(): CategorySummary = CategorySummary(
    id = id,
    readRestricted = readRestricted,
    name = name,
    slug = slug,
    colorHex = color,
    textColorHex = textColor,
    parentCategoryId = parentCategoryId,
    notificationLevel = notificationLevel ?: 1,
)

private data class PosterUser(
    val username: String,
    val avatarTemplate: String,
    val animatedAvatarUrl: String,
)

private fun List<PosterDto>.primaryPosterOrNull(): PosterDto? {
    return firstOrNull { poster ->
        poster.description.contains("original poster", ignoreCase = true)
    } ?: firstOrNull()
}

private fun List<PosterDto>.mostRecentPosterOrNull(): PosterDto? {
    return firstOrNull { poster ->
        poster.description.contains("most recent poster", ignoreCase = true)
    }
}

private fun posterUser(
    username: String,
    avatarTemplate: String,
    animatedAvatarUrl: String,
): PosterUser = PosterUser(
    username = username,
    avatarTemplate = avatarTemplate,
    animatedAvatarUrl = animatedAvatarUrl,
)

/** A `polls_votes` entry is a plain digest, and a `ranked_choice` one is a `{digest, rank}` object. */
private object PollVoteDtoSerializer : kotlinx.serialization.KSerializer<PollVoteDto> {
    override val descriptor: SerialDescriptor = String.serializer().descriptor

    override fun deserialize(decoder: Decoder): PollVoteDto {
        val jsonDecoder = decoder as? JsonDecoder
            ?: return PollVoteDto(decoder.decodeString())
        return when (val element = jsonDecoder.decodeJsonElement()) {
            is JsonPrimitive -> PollVoteDto(element.content)
            is JsonObject -> PollVoteDto(
                digest = element["digest"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                rank = element["rank"]?.jsonPrimitive?.intOrNull,
            )
            else -> PollVoteDto("")
        }
    }

    override fun serialize(
        encoder: Encoder,
        value: PollVoteDto,
    ) {
        encoder.encodeString(value.digest)
    }
}

private object TopicTagListSerializer : kotlinx.serialization.KSerializer<List<String>> {
    private val delegate = ListSerializer(String.serializer())

    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun deserialize(decoder: Decoder): List<String> {
        val jsonDecoder = decoder as? JsonDecoder
            ?: return decoder.decodeSerializableValue(delegate)
        return when (val element = jsonDecoder.decodeJsonElement()) {
            is JsonArray -> element.mapNotNull(::topicTagNameOrNull)
            else -> emptyList()
        }
    }

    override fun serialize(
        encoder: Encoder,
        value: List<String>,
    ) {
        encoder.encodeSerializableValue(delegate, value)
    }
}

private fun topicTagNameOrNull(element: JsonElement): String? = when (element) {
    is JsonPrimitive -> element.contentOrNull?.takeIf(String::isNotBlank)
    is JsonObject -> {
        element["name"]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank)
            ?: element["slug"]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank)
    }
    else -> null
}

// ---------------------------------------------------------------------------------------------
// Discourse chat (public channels)
// ---------------------------------------------------------------------------------------------

@Serializable
data class ChatChannelsResponseDto(
    val channels: List<ChatChannelDto> = emptyList(),
    val meta: ChatChannelsMetaDto? = null,
)

@Serializable
data class ChatChannelsMetaDto(
    @SerialName("load_more_url")
    val loadMoreUrl: String? = null,
)

@Serializable
data class ChatChannelResponseDto(
    val channel: ChatChannelDto? = null,
)

@Serializable
data class ChatChannelDto(
    val id: Long,
    val title: String = "",
    // A direct message has no slug: the site sends an explicit null.
    val slug: String? = null,
    val description: String? = null,
    val status: String = "open",
    @SerialName("memberships_count")
    val membershipsCount: Int = 0,
    @SerialName("last_message")
    val lastMessage: ChatLastMessageDto? = null,
    @SerialName("current_user_membership")
    val currentUserMembership: ChatMembershipDto? = null,
    val meta: ChatChannelMetaDto? = null,
    @SerialName("chatable_type")
    val chatableType: String? = null,
    /** A category for a public channel; `{group, users}` for a direct message. */
    val chatable: ChatChatableDto? = null,
)

@Serializable
data class ChatChatableDto(
    val users: List<ChatUserDto> = emptyList(),
    val group: Boolean = false,
)

@Serializable
data class ChatMyChannelsResponseDto(
    @SerialName("public_channels")
    val publicChannels: List<ChatChannelDto> = emptyList(),
    @SerialName("direct_message_channels")
    val directMessageChannels: List<ChatChannelDto> = emptyList(),
    val tracking: ChatTrackingDto? = null,
    val meta: ChatMyChannelsMetaDto? = null,
)

@Serializable
data class ChatMyChannelsMetaDto(
    @SerialName("message_bus_last_ids")
    val messageBusLastIds: ChatListBusLastIdsDto? = null,
)

/** The list-wide bus positions `me/channels` answers next to the channels themselves. */
@Serializable
data class ChatListBusLastIdsDto(
    @SerialName("new_channel")
    val newChannel: Long? = null,
    @SerialName("user_tracking_state")
    val userTrackingState: Long? = null,
)

@Serializable
data class ChatTrackingDto(
    /** Keyed by the channel id, as a string. */
    @SerialName("channel_tracking")
    val channelTracking: Map<String, ChatChannelTrackingDto> = emptyMap(),
)

@Serializable
data class ChatChannelTrackingDto(
    @SerialName("unread_count")
    val unreadCount: Int = 0,
    @SerialName("mention_count")
    val mentionCount: Int = 0,
)

@Serializable
data class ChatChannelMetaDto(
    @SerialName("can_join_chat_channel")
    val canJoin: Boolean = false,
    @SerialName("message_bus_last_ids")
    val messageBusLastIds: ChatMessageBusLastIdsDto? = null,
    /** `ChannelSerializer#meta`: what the reader may do to messages here; the write re-checks. */
    @SerialName("can_delete_self")
    val canDeleteSelf: Boolean = false,
    @SerialName("can_delete_others")
    val canDeleteOthers: Boolean = false,
    @SerialName("user_silenced")
    val userSilenced: Boolean = false,
    @SerialName("can_flag")
    val canFlag: Boolean = false,
)

@Serializable
data class ChatMessageBusLastIdsDto(
    @SerialName("channel_message_bus_last_id")
    val channelMessageBusLastId: Long? = null,
    @SerialName("new_messages")
    val newMessages: Long? = null,
)

@Serializable
data class ChatLastMessageDto(
    // Empty channels serialize Chat::NullMessage, an object with explicit null fields.
    val id: Long? = null,
    val message: String? = null,
    val cooked: String? = null,
    @SerialName("created_at")
    val createdAt: String = "",
    @SerialName("chat_channel_id")
    val chatChannelId: Long? = null,
    val user: ChatUserDto? = null,
    val excerpt: String? = null,
)

/** The reader's membership, as the channel serializer and the membership serializer both carry it. */
@Serializable
data class ChatMembershipDto(
    val following: Boolean = false,
    @SerialName("last_read_message_id")
    val lastReadMessageId: Long? = null,
    val muted: Boolean = false,
)

@Serializable
data class ChatMembershipResponseDto(
    val membership: ChatMembershipDto? = null,
)

/**
 * One presence channel's state (`PresenceChannelStateSerializer`). `users` is absent for a
 * `count_only` channel, so it is nullable rather than an empty list; the count is the site's own
 * and remains meaningful without identities.
 */
@Serializable
data class PresenceChannelStateDto(
    val count: Int = 0,
    @SerialName("last_message_id")
    val lastMessageId: Long? = null,
    val users: List<ChatUserDto>? = null,
)

/**
 * One presence channel's state, from `GET /presence/get` (`PresenceChannelStateSerializer`): the
 * site's count, the message-bus position a subscriber starts from, and the users when the channel
 * publishes identities. [users] is null for a `count_only` channel - the site never reveals who is
 * there - which is why the count is kept apart from the list.
 */
data class ChatPresenceState(
    val users: List<ChatUser>? = null,
    val count: Int = 0,
    val lastMessageId: Long? = null,
)

/**
 * One presence delta, from a `/presence/{name}` message-bus message. A normal channel publishes
 * [enteringUsers] and [leavingUserIds]; a `count_only` channel publishes [countDelta] instead and
 * no identities at all.
 */
data class ChatPresenceDelta(
    val enteringUsers: List<ChatUser> = emptyList(),
    val leavingUserIds: List<Long> = emptyList(),
    val countDelta: Int? = null,
)

/** A chat participant, as `MessageUserSerializer` / `BasicUserSerializer` write one. */
@Serializable
data class ChatUserDto(
    val id: Long? = null,
    val username: String = "",
    @SerialName("name")
    val name: String? = null,
    @SerialName("avatar_template")
    val avatarTemplate: String = "",
)

@Serializable
data class ChatMessageDto(
    val id: Long,
    val message: String = "",
    val cooked: String = "",
    @SerialName("created_at")
    val createdAt: String = "",
    @SerialName("chat_channel_id")
    val chatChannelId: Long? = null,
    val user: ChatUserDto? = null,
    @SerialName("in_reply_to")
    val inReplyTo: ChatInReplyToDto? = null,
    // The message's attachments, from `UploadSerializer` (`has_many :uploads` on the message
    // serializer). A recorded voice message is one of these, identified by its extension, which is
    // why the model carries them rather than dropping them.
    val uploads: List<UploadResponseDto> = emptyList(),
    /** `MessageSerializer#reactions`: one entry per emoji, omitted when the message has none. */
    val reactions: List<ChatReactionDto> = emptyList(),
    /** `MessageSerializer#edited`: the message was revised after it was sent. */
    val edited: Boolean = false,
    @SerialName("available_flags")
    val availableFlags: List<String> = emptyList(),
)

@Serializable
data class ChatReactionDto(
    val emoji: String,
    val count: Int = 0,
    val reacted: Boolean = false,
)

@Serializable
data class ChatInReplyToDto(
    val id: Long,
    val cooked: String = "",
    val excerpt: String = "",
    val user: ChatUserDto? = null,
)

@Serializable
data class ChatMessagesResponseDto(
    val messages: List<ChatMessageDto> = emptyList(),
    val meta: ChatMessagesMetaDto? = null,
)

@Serializable
data class ChatMessagesMetaDto(
    @SerialName("can_load_more_past")
    val canLoadMorePast: Boolean = false,
    @SerialName("can_load_more_future")
    val canLoadMoreFuture: Boolean = false,
    @SerialName("target_message_id")
    val targetMessageId: Long? = null,
)

/** `{success:"OK", message_id}` - a send's acknowledgement, which is not the cooked message. */
@Serializable
data class ChatWriteAckDto(
    val success: String = "",
    @SerialName("message_id")
    val messageId: Long? = null,
)

/** `{success:"OK"}` - the site's acknowledgement of a read-position write. */
@Serializable
data class ChatAckDto(
    val success: String = "",
)

internal fun ChatChannelsResponseDto.toModel(): ChatChannelPage = ChatChannelPage(
    channels = channels.map(ChatChannelDto::toModel),
    loadMoreUrl = meta?.loadMoreUrl,
)

internal fun ChatChannelResponseDto.toModel(): ChatChannel? = channel?.toModel()

private fun ChatChannelDto.toModel(): ChatChannel = ChatChannel(
    id = id,
    title = title,
    slug = slug.orEmpty(),
    description = description.orEmpty(),
    status = status.ifBlank { "open" },
    membershipsCount = membershipsCount,
    lastMessage = lastMessage?.toModel(),
    currentUserMembership = currentUserMembership?.toModel(),
    canJoin = meta?.canJoin == true,
    canDeleteSelf = meta?.canDeleteSelf == true,
    canDeleteOthers = meta?.canDeleteOthers == true,
    userSilenced = meta?.userSilenced == true,
    canFlag = meta?.canFlag == true,
    channelMessageBusLastId = meta?.messageBusLastIds?.channelMessageBusLastId,
    newMessagesBusLastId = meta?.messageBusLastIds?.newMessages,
    isDirectMessage = chatableType == "DirectMessage",
    isGroupMessage = chatableType == "DirectMessage" && chatable?.group == true,
    directMessageUsers = if (chatableType == "DirectMessage") {
        chatable?.users.orEmpty().map(ChatUserDto::toModel)
    } else {
        emptyList()
    },
)

/**
 * The reader's channels with each one's tracking applied. Direct messages come newest first, the
 * order a conversation list keeps; a conversation with no message yet sorts last.
 */
internal fun ChatMyChannelsResponseDto.toModel(): ChatMyChannels {
    fun ChatChannelDto.tracked(): ChatChannel {
        val counts = tracking?.channelTracking?.get(id.toString())
        return toModel().copy(
            unreadCount = counts?.unreadCount ?: 0,
            mentionCount = counts?.mentionCount ?: 0,
        )
    }
    return ChatMyChannels(
        directMessages = directMessageChannels.map { it.tracked() }
            .sortedByDescending { it.lastMessage?.createdAt.orEmpty() },
        publicChannels = publicChannels.map { it.tracked() },
        newChannelBusLastId = meta?.messageBusLastIds?.newChannel,
        userTrackingBusLastId = meta?.messageBusLastIds?.userTrackingState,
    )
}

private fun ChatLastMessageDto.toModel(): ChatLastMessage? {
    val messageId = id ?: return null
    return ChatLastMessage(
        id = messageId,
        message = message.orEmpty(),
        cooked = cooked.orEmpty(),
        createdAt = createdAt,
        user = user?.toModel(),
        excerpt = excerpt.orEmpty(),
    )
}

internal fun ChatMembershipDto.toModel(): ChatMembership = ChatMembership(
    following = following,
    lastReadMessageId = lastReadMessageId,
    muted = muted,
)

internal fun PresenceChannelStateDto.toModel(): ChatPresenceState = ChatPresenceState(
    users = users?.map { user -> user.toModel() },
    count = count,
    lastMessageId = lastMessageId,
)

internal fun ChatUserDto.toModel(): ChatUser = ChatUser(
    id = id ?: 0L,
    username = username,
    name = name.orEmpty(),
    avatarTemplate = avatarTemplate,
)

internal fun ChatMessageDto.toModel(): ChatMessage = ChatMessage(
    id = id,
    message = message,
    cooked = cooked,
    createdAt = createdAt,
    channelId = chatChannelId ?: 0L,
    user = user?.toModel(),
    inReplyTo = inReplyTo?.toModel(),
    uploads = uploads.map(UploadResponseDto::toModel),
    reactions = reactions.map { io.github.baba983.nativedo.core.model.PostReaction(id = it.emoji, count = it.count, reacted = it.reacted) },
    edited = edited,
    reportKeys = availableFlags,
)

private fun ChatInReplyToDto.toModel(): ChatReplyTarget = ChatReplyTarget(
    id = id,
    cooked = cooked,
    excerpt = excerpt,
    user = user?.toModel(),
)

/**
 * One attachment on a chat message. `UploadSerializer` answers `original_filename`, `extension`,
 * `url` and `short_url`; `width`/`height` are null for anything that is not an image or a video, so
 * they are read as optional exactly as the upload response is.
 */
internal fun UploadResponseDto.toModel(): ChatMessageUpload = ChatMessageUpload(
    id = id,
    url = url,
    filename = originalFilename.orEmpty(),
    extension = extension.orEmpty(),
    width = width ?: 0,
    height = height ?: 0,
    shortUrl = shortUrl,
    humanSize = humanFilesize,
)

internal fun ChatMessagesResponseDto.toModel(): ChatMessagePage = ChatMessagePage(
    messages = messages.map(ChatMessageDto::toModel),
    canLoadMorePast = meta?.canLoadMorePast == true,
    canLoadMoreFuture = meta?.canLoadMoreFuture == true,
    targetMessageId = meta?.targetMessageId,
)

/** The payload of a `/chat/{id}/new-messages` event: `{type:"channel", message:{...}}`. */
@Serializable
internal data class ChatMessageBusNewMessagesDto(
    val type: String = "",
    @SerialName("channel_id")
    val channelId: Long = 0L,
    val message: ChatMessageDto? = null,
)

@Serializable
internal data class ChatMessageBusEventDto(
    val type: String = "",
    @SerialName("chat_message")
    val chatMessage: ChatMessageDto? = null,
    @SerialName("deleted_id")
    val deletedId: Long? = null,
)

/**
 * One decoded `/chat/{id}` event: the site's own `type` and, for the message-carrying types, the
 * message itself (or the id a `delete` names). A payload the client cannot decode answers null, so a
 * live event it does not understand is dropped rather than drawn - explicit refresh is the fallback.
 */
data class ChatBusEvent(
    val type: String,
    val message: ChatMessage? = null,
    val deletedId: Long? = null,
)

/** The `chat_message` of a `/chat/{id}` event, decoded with the HTTP read's own DTO. */
fun decodeChatMessageBusEvent(element: JsonElement): ChatBusEvent? = runCatching {
    val dto = NetworkJson.instance.decodeFromJsonElement(ChatMessageBusEventDto.serializer(), element)
    ChatBusEvent(
        type = dto.type,
        message = dto.chatMessage?.toModel(),
        deletedId = dto.deletedId,
    )
}.getOrNull()

/** One post's change on `/topic/{id}`: the ids, never the post itself. */
@Serializable
data class TopicPostEvent(
    val type: String = "",
    val id: Long = 0L,
    @SerialName("post_number")
    val postNumber: Int = 0,
    /** Only a `created` event names the author. */
    val username: String? = null,
)

/** A `/topic/{id}` event about a post, or null for the other things that channel carries. */
fun decodeTopicPostEvent(element: JsonElement): TopicPostEvent? = runCatching {
    NetworkJson.instance.decodeFromJsonElement(TopicPostEvent.serializer(), element)
}.getOrNull()?.takeIf { it.id > 0 && it.postNumber > 0 }

/** The `message` of a `/chat/{id}/new-messages` event, decoded with the HTTP read's own DTO. */
fun decodeChatNewMessagesEvent(element: JsonElement): ChatBusEvent? = runCatching {
    val dto = NetworkJson.instance.decodeFromJsonElement(ChatMessageBusNewMessagesDto.serializer(), element)
    ChatBusEvent(type = dto.type, message = dto.message?.toModel())
}.getOrNull()

/** The reader's own counts for one channel, as `/chat/user-tracking-state/{userId}` publishes them. */
data class ChatTrackingUpdate(
    val channelId: Long,
    val unreadCount: Int,
    val mentionCount: Int,
)

@Serializable
internal data class ChatUserTrackingDto(
    @SerialName("channel_id")
    val channelId: Long = 0L,
    @SerialName("unread_count")
    val unreadCount: Int = 0,
    @SerialName("mention_count")
    val mentionCount: Int = 0,
)

/**
 * `/chat/user-tracking-state/{userId}`: one channel's counts after the reader read it (on any
 * device). A thread-only update carries `thread_id` and the channel's counts all the same.
 */
fun decodeChatTrackingEvent(element: JsonElement): ChatTrackingUpdate? = runCatching {
    val dto = NetworkJson.instance.decodeFromJsonElement(ChatUserTrackingDto.serializer(), element)
    if (dto.channelId <= 0L) null else ChatTrackingUpdate(dto.channelId, dto.unreadCount, dto.mentionCount)
}.getOrNull()

/** `/chat/bulk-user-tracking-state/{userId}`: the same counts for several channels, keyed by id. */
fun decodeChatBulkTrackingEvent(element: JsonElement): List<ChatTrackingUpdate> = runCatching {
    NetworkJson.instance.decodeFromJsonElement(
        kotlinx.serialization.builtins.MapSerializer(String.serializer(), ChatUserTrackingDto.serializer()),
        element,
    ).mapNotNull { (key, dto) ->
        key.toLongOrNull()?.let { ChatTrackingUpdate(it, dto.unreadCount, dto.mentionCount) }
    }
}.getOrDefault(emptyList())

/**
 * `/chat/new-channel`: a channel the reader was just added to - most often a direct message
 * someone else started - serialized as `{channel:{...}}` for this reader alone.
 */
fun decodeChatNewChannelEvent(element: JsonElement): ChatChannel? = runCatching {
    NetworkJson.instance.decodeFromJsonElement(ChatChannelResponseDto.serializer(), element).toModel()
}.getOrNull()

/**
 * One `/presence/{name}` delta (`entering_users` / `leaving_user_ids`, or `count_delta` for a
 * `count_only` channel). A payload that carries none of those shapes - or cannot be decoded - is
 * null, which a subscriber treats as "resynchronise from `/presence/get`" exactly as the site's
 * own client does; guessing at a changed protocol would silently drop presence changes.
 */
@Serializable
internal data class ChatPresenceDeltaDto(
    @SerialName("entering_users")
    val enteringUsers: List<ChatUserDto> = emptyList(),
    @SerialName("leaving_user_ids")
    val leavingUserIds: List<Long> = emptyList(),
    @SerialName("count_delta")
    val countDelta: Int? = null,
)

fun decodeChatPresenceDelta(element: JsonElement): ChatPresenceDelta? = runCatching {
    val dto = NetworkJson.instance.decodeFromJsonElement(ChatPresenceDeltaDto.serializer(), element)
    if (dto.enteringUsers.isEmpty() && dto.leavingUserIds.isEmpty() && dto.countDelta == null) {
        null
    } else {
        ChatPresenceDelta(
            enteringUsers = dto.enteringUsers.map { user -> user.toModel() },
            leavingUserIds = dto.leavingUserIds,
            countDelta = dto.countDelta,
        )
    }
}.getOrNull()
