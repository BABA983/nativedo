package io.github.baba983.nativedo.core.model

data class Post(
    val id: Long,
    val postNumber: Int? = null,
    val replyToPostNumber: Int? = null,
    val authorUsername: String,
    val authorDisplayName: String = "",
    val authorAvatarTemplate: String = "",
    val authorAnimatedAvatarUrl: String = "",
    val authorTitle: String = "",
    val authorFlairName: String = "",
    val authorFlairUrl: String = "",
    val authorFlairBgColor: String = "",
    val authorFlairColor: String = "",
    val createdAt: String = "",
    val updatedAt: String = "",
    val editCount: Int = 0,
    val replyCount: Int = 0,
    val currentUserReaction: String? = null,
    val reactionUsersCount: Int = 0,
    val reactions: List<PostReaction> = emptyList(),
    val isBookmarked: Boolean = false,
    /** The site's boosts on this post (discourse-boosts), oldest first, and whether the reader may add one. */
    val boosts: List<PostBoost> = emptyList(),
    val canBoost: Boolean = false,
    val cookedHtml: String,
    val imageUrls: List<String> = emptyList(),
    /**
     * What the site says about this post and the reader: `yours` is the site's own authorship, and
     * `canEdit`/`canDelete`/`canRecover` are its permissions. The post menu is built from these -
     * a username is never enough to offer a write the site would refuse.
     */
    val yours: Boolean = false,
    val canEdit: Boolean = false,
    val canDelete: Boolean = false,
    val canRecover: Boolean = false,
    /** The site shows this reader what the post said before its edits. */
    val canViewHistory: Boolean = false,
    /** The site's reasons this reader may report the post for; empty once they have, or may not. */
    val reportReasonIds: List<Int> = emptyList(),
    /** The site's deletion state and timestamp; a deleted post keeps its content for its author. */
    val isDeleted: Boolean = false,
    val deletedAt: String = "",
    /**
     * The markdown the site stores. A post's own read (`GET /posts/{id}.json`) carries it and it is
     * what an edit begins from; the topic window carries only cooked bodies and leaves this blank.
     */
    val raw: String = "",
    /** The post's polls, in the order the site sent them; the vote state travels in [PostPoll.votes]. */
    val polls: List<PostPoll> = emptyList(),
    /**
     * Whether this post came from the persisted offline cache rather than the site. A live answer
     * leaves it false; a page of cached posts is recognised by any row carrying it.
     */
    val fromCache: Boolean = false,
    /** What a record in the topic says happened (`closed.enabled`), blank for a post someone wrote. */
    val actionCode: String = "",
    /** The person or group the record is about, when it is about one (`invited_user`). */
    val actionWho: String = "",
    /** The site hid the post behind its own sentence and lets this reader ask for what it says. */
    val canRevealHidden: Boolean = false,
    /** Remains false for whispers and hidden posts even after revealing their text. */
    val visibleRegularPost: Boolean = false,
) {
    /** The same post with the body the site had hidden. */
    fun revealed(cooked: String): Post = copy(cookedHtml = cooked, canRevealHidden = false)

    /**
     * The same post with the reader's bookmark on it (or off it). What the site answered is what the
     * screen keeps, so the menu that offered to add a bookmark offers to take it back next time.
     */
    fun withBookmark(bookmarked: Boolean): Post = copy(isBookmarked = bookmarked)

    /** The same post after the reader reported it, with the reasons the site still accepts. */
    fun withReportReasons(ids: List<Int>): Post = copy(reportReasonIds = ids)

    /**
     * The same post with the reader's new boost at the end. The site allows one per reader, so the
     * post offers no second one.
     */
    fun withBoost(boost: PostBoost): Post = copy(boosts = boosts + boost, canBoost = false)

    /**
     * The same post without one boost. Taking back the reader's own boost lets them boost again;
     * removing someone else's (as staff) leaves the reader's own permission as it was.
     */
    fun withoutBoost(boostId: Long, own: Boolean): Post =
        copy(boosts = boosts.filterNot { it.id == boostId }, canBoost = canBoost || own)

    /**
     * The same post with the poll that shares [updated]'s name replaced. A vote response carries the
     * poll's new state and nothing else of the post, so the screen keeps the post it already drew.
     */
    fun withUpdatedPoll(updated: PostPoll): Post {
        val previous = polls.find { it.name == updated.name && it.id == updated.id } ?: return this
        // The vote response can omit the question that still heads this post's cooked poll.
        val result = updated.copy(title = updated.title.ifBlank { previous.title })
        return copy(polls = polls.map { if (it === previous) result else it })
    }

    /**
     * The same post with [answered]'s reactions. A toggle answers with the post serialized outside
     * its topic, which leaves out what only the topic's view knows, such as the reader's bookmark.
     */
    fun withReactionsOf(answered: Post): Post = copy(
        reactions = answered.reactions,
        reactionUsersCount = answered.reactionUsersCount,
        currentUserReaction = answered.currentUserReaction,
    )
}

/**
 * One poll on a post, from the post's own `polls[]` payload.
 *
 * The site is the only source of options and counts: the cooked HTML names where a poll sits, but
 * which options it has, what they are called and how many votes each carries come from here.
 */
data class PostPoll(
    val id: Long = 0,
    val name: String,
    val type: String = "regular",
    val status: String = "open",
    val results: String = "always",
    val title: String = "",
    val options: List<PostPollOption> = emptyList(),
    val voters: Int = 0,
    val chartType: String = "",
    val isPublic: Boolean = false,
    val min: Int? = null,
    val max: Int? = null,
    val step: Int? = null,
    val closedAt: String = "",
    /** What the reader chose; empty when they have not voted. */
    val votes: List<PostPollVote> = emptyList(),
    /** Who a `ranked_choice` poll's rounds leave: one winner, several that tie, or none yet. */
    val rankedWinners: List<String> = emptyList(),
) {
    val isClosed: Boolean get() = status == "closed"

    /** More than one option may be chosen, so the whole selection travels in one request. */
    val isMultiple: Boolean get() = type == "multiple"

    /** The reader's own selection, as the digests a vote request carries. */
    val chosenDigests: Set<String> get() = votes.map { vote -> vote.digest }.toSet()

    val isRanked: Boolean get() = type == "ranked_choice"

    /** The reader's order in a ranked poll, first choice first; an option passed over is rank 0. */
    val rankedDigests: List<String>
        get() = votes.filter { (it.rank ?: 0) > 0 }.sortedBy { it.rank }.map { it.digest }

    /** The reader may change a vote while the poll is open. */
    val canRevote: Boolean get() = !isClosed
}

data class PostPollOption(
    val id: String,
    val label: String,
    /** The site's count, or `null` when the reader may not see results yet. */
    val votes: Int? = null,
    val chosen: Boolean = false,
)

/** One option the reader chose, with the rank a `ranked_choice` poll assigned it. */
data class PostPollVote(
    val digest: String,
    val rank: Int? = null,
)

/**
 * One boost (discourse-boosts): a reader's short note or emoji on a post, at most 16 visible
 * characters. `cookedHtml` is the site's cook of it, which may hold emoji images.
 */
data class PostBoost(
    val id: Long,
    val cookedHtml: String,
    val username: String,
    val name: String = "",
    val avatarTemplate: String = "",
    val canDelete: Boolean = false,
)

data class PostReaction(
    val id: String,
    val count: Int,
    val iconUrl: String? = null,
    val reacted: Boolean = false,
)

object PostReactionRendering {
    @JvmStatic
    fun iconUrl(
        id: String,
        explicitIconUrl: String?,
        emojiCatalog: Map<String, String>?,
    ): String? {
        return explicitIconUrl
            ?.takeUnless { it.isBlank() }
            ?: emojiCatalog?.get(id)?.takeUnless { it.isBlank() }
    }

    @JvmStatic
    fun fallbackLabel(id: String): String {
        return when (id) {
            "+1" -> "👍"
            "heart" -> "\u2764\uFE0F"
            "laughing" -> "\uD83D\uDE06"
            "open_mouth" -> "😮"
            "clap" -> "👏"
            "confetti_ball", "confetti ball" -> "🎊"
            "tada" -> "🎉"
            "hugs" -> "🤗"
            "distorted_face" -> "\uD83E\uDEEA"
            "tieba_087" -> "87"
            "bili_057" -> "57"
            else -> id.replace('_', ' ')
        }
    }

    @JvmStatic
    fun countText(
        id: String,
        count: Int,
        explicitIconUrl: String?,
        emojiCatalog: Map<String, String>?,
    ): String {
        return if (iconUrl(id, explicitIconUrl, emojiCatalog) != null) {
            count.toString()
        } else {
            "${fallbackLabel(id)} $count"
        }
    }
}

data class PostReactionUser(
    val id: Long = 0L,
    val username: String,
    val displayName: String = "",
    val avatarTemplate: String = "",
    val animatedAvatarUrl: String = "",
    val canUndo: Boolean = false,
    val createdAt: String = "",
)

data class PostReactionUsersGroup(
    val id: String,
    val count: Int = 0,
    val users: List<PostReactionUser> = emptyList(),
)

internal fun Post.defaultReactionFallback(
    emojiCatalog: Map<String, String>,
): List<PostReaction> {
    if (reactions.isNotEmpty()) {
        return reactions
    }
    if (reactionUsersCount <= 0) {
        return emptyList()
    }
    return listOf(
        PostReaction(
            id = currentUserReaction ?: "heart",
            count = reactionUsersCount,
            iconUrl = PostReactionRendering.iconUrl(currentUserReaction ?: "heart", null, emojiCatalog),
            reacted = currentUserReaction != null,
        ),
    )
}

fun Post.toggledReaction(
    reactionId: String,
    emojiCatalog: Map<String, String>,
): Post {
    val currentReactionId = currentUserReaction
    val nextReactions = reactions.toMutableList()
    fun updateReactionCount(targetReactionId: String, delta: Int, reacted: Boolean) {
        val index = nextReactions.indexOfFirst { it.id == targetReactionId }
        if (index == -1) {
            if (delta > 0) {
                nextReactions += PostReaction(
                    id = targetReactionId,
                    count = delta,
                    iconUrl = PostReactionRendering.iconUrl(targetReactionId, null, emojiCatalog),
                    reacted = reacted,
                )
            }
            return
        }
        val current = nextReactions[index]
        val nextCount = (current.count + delta).coerceAtLeast(0)
        if (nextCount == 0) {
            nextReactions.removeAt(index)
        } else {
            nextReactions[index] = current.copy(
                count = nextCount,
                iconUrl = PostReactionRendering.iconUrl(targetReactionId, current.iconUrl, emojiCatalog),
                reacted = reacted,
            )
        }
    }

    if (currentReactionId == reactionId) {
        updateReactionCount(reactionId, delta = -1, reacted = false)
        return copy(
            currentUserReaction = null,
            reactionUsersCount = (reactionUsersCount - 1).coerceAtLeast(0),
            reactions = nextReactions.map { reaction -> reaction.copy(reacted = false) },
        )
    }

    if (currentReactionId != null) {
        updateReactionCount(currentReactionId, delta = -1, reacted = false)
    }
    updateReactionCount(reactionId, delta = 1, reacted = true)

    val totalUsers = if (currentReactionId == null) {
        reactionUsersCount + 1
    } else {
        reactionUsersCount
    }
    return copy(
        currentUserReaction = reactionId,
        reactionUsersCount = totalUsers,
        reactions = nextReactions.map { reaction -> reaction.copy(reacted = reaction.id == reactionId) },
    )
}
