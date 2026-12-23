package io.github.baba983.nativedo.topic

import io.github.baba983.nativedo.core.model.Post
import io.github.baba983.nativedo.core.model.PostPoll
import org.telegram.messenger.MessageObject
import org.telegram.tgnet.TLRPC
import java.nio.charset.StandardCharsets

/**
 * What a tap on a poll answer means for the site: send [digests], or retract the vote. A ranked poll
 * sends [ranks] instead, which names every option, because the site refuses an order with gaps.
 */
class PollVoteSelection @JvmOverloads constructor(
    @JvmField val digests: List<String>,
    @JvmField val retract: Boolean,
    @JvmField val ranks: Map<String, Int> = emptyMap(),
) {
    companion object {
        @JvmStatic
        fun ranked(poll: PostPoll, order: List<String>) = PollVoteSelection(
            order,
            retract = false,
            ranks = poll.options.associate { option -> option.id to order.indexOf(option.id) + 1 },
        )
    }
}

/**
 * A Discourse poll as the message upstream's poll cell draws.
 *
 * Upstream has a complete poll UI (buttons, per-answer counts, checkboxes, vote animation) and it
 * reads everything off `TL_messageMediaPoll`: the answers, the counts, and the reader's own choice
 * as `PollAnswerVoters.chosen`. Discourse's poll payload carries exactly that, so the mapping is a
 * translation - except for the option's identity: Discourse votes by the option's digest, which is
 * an opaque string, and upstream compares options as `byte[]`, so the digest's own bytes are the
 * option. They round-trip, and the answer's `text` stays what the reader sees.
 */
object DiscoursePolls {
    /**
     * The poll of [media] within [post], or null when the media is not one of the post's polls.
     *
     * A poll bubble is one segment of a post, so the poll it draws is found by the id the site
     * assigned it - with the option digests as a fallback for a payload that omits the id.
     */
    @JvmStatic
    fun pollOf(
        post: Post,
        media: TLRPC.MessageMedia,
    ): PostPoll? {
        val poll = (media as? TLRPC.TL_messageMediaPoll)?.poll ?: return null
        post.polls.firstOrNull { candidate -> candidate.id != 0L && candidate.id == poll.id }?.let { return it }
        val digests = poll.answers.map { answer -> String(answer.option, StandardCharsets.UTF_8) }.toSet()
        return post.polls.firstOrNull { candidate ->
            candidate.options.isNotEmpty() && candidate.options.all { option -> option.id in digests }
        }
    }

    /**
     * What a tap on one answer does: a single-choice poll replaces the vote, and re-tapping the
     * chosen answer retracts it; a multiple-choice poll sends the whole selection, and an empty one
     * retracts. Null means the poll takes no tap at all (closed, or ranked, whose order is asked for
     * by [RankedPollUi]).
     */
    @JvmStatic
    fun selectionFor(
        poll: PostPoll,
        digest: String,
    ): PollVoteSelection? {
        if (poll.isClosed || poll.isRanked || digest.isEmpty()) {
            return null
        }
        val chosen = poll.chosenDigests
        if (poll.isMultiple) {
            val next = if (digest in chosen) chosen - digest else chosen + digest
            return if (next.isEmpty()) {
                PollVoteSelection(emptyList(), retract = true)
            } else {
                PollVoteSelection(next.toList(), retract = false)
            }
        }
        return if (digest in chosen) {
            PollVoteSelection(emptyList(), retract = true)
        } else {
            PollVoteSelection(listOf(digest), retract = false)
        }
    }

    /**
     * A post's poll as the media of its own message. The question is the site's own poll title: the
     * body already carries the post's prose, and a poll the site gave a title to is the one place
     * that title belongs - upstream draws it above the options, where an empty question would only
     * leave a blank line. A poll the site left untitled keeps an empty question. A ranked one says
     * so, and whom its rounds leave: the bars only count who ranked an option at all.
     */
    @JvmStatic
    fun media(poll: PostPoll): TLRPC.TL_messageMediaPoll {
        val order = poll.rankedDigests
        val chosen = if (poll.isRanked) order.toSet() else poll.chosenDigests
        val answers = ArrayList<TLRPC.PollAnswer>()
        val results = ArrayList<TLRPC.PollAnswerVoters>()
        var counted = 0
        for (option in poll.options) {
            val optionBytes = option.id.toByteArray(StandardCharsets.UTF_8)
            val answer = TLRPC.TL_pollAnswer()
            answer.text = TLRPC.TL_textWithEntities()
            val rank = order.indexOf(option.id) + 1
            answer.text.text = if (rank == 0 || !poll.isRanked) option.label else rankMark(rank) + " " + option.label
            answer.option = optionBytes
            answers.add(answer)

            val voters = TLRPC.TL_pollAnswerVoters()
            voters.option = optionBytes
            voters.chosen = option.chosen || option.id in chosen
            // A missing count is the site saying "not visible yet", not zero, and upstream draws
            // the answer without a number until there is one.
            voters.voters = option.votes ?: 0
            results.add(voters)
            counted += option.votes ?: 0
        }

        val tlPoll = TLRPC.TL_poll()
        tlPoll.id = poll.id
        tlPoll.question = TLRPC.TL_textWithEntities()
        tlPoll.question.text = listOf(poll.title.trim(), if (poll.isRanked) rankedLine(poll) else "")
            .filter { it.isNotEmpty() }.joinToString("\n")
        tlPoll.answers = answers
        tlPoll.closed = poll.isClosed
        tlPoll.public_voters = poll.isPublic
        tlPoll.multiple_choice = poll.isMultiple
        tlPoll.hide_results_until_close = poll.results == "on_close"

        val tlResults = TLRPC.TL_pollResults()
        tlResults.results = results
        tlResults.total_voters = if (poll.voters > 0) poll.voters else counted

        val media = TLRPC.TL_messageMediaPoll()
        media.poll = tlPoll
        media.results = tlResults
        return media
    }

    private fun rankedLine(poll: PostPoll): String = "排序投票" + when (poll.rankedWinners.size) {
        0 -> ""
        1 -> " · 领先：" + poll.rankedWinners.single()
        else -> " · 平手：" + poll.rankedWinners.joinToString("、")
    }

    /** ① to ⑳, then the number itself. */
    @JvmStatic
    fun rankMark(rank: Int): String = if (rank in 1..20) ('①' + (rank - 1)).toString() else "$rank."

    /**
     * A poll bubble: one floor's poll as the message upstream's poll cell draws, from the same
     * author and the same floor as the body's own bubbles.
     */
    @JvmStatic
    @JvmOverloads
    fun message(
        post: Post,
        poll: PostPoll,
        topicId: Long,
        users: HashMap<Long, TLRPC.User>,
        baseUrl: String,
        replyTo: TLRPC.Message? = null,
    ): MessageObject {
        val user = DiscourseRows.author(post, baseUrl)
        users[user.id] = user
        val pollMedia = media(poll)
        // A Discourse poll has no cap on its options, while Telegram's cell sizes its answer
        // checkboxes from its own cap (12) and then indexes that array per answer: the site's own
        // count is handed over before the cell that draws the poll is built.
        io.github.baba983.nativedo.hooks.NativeDoHooks
            .ensurePollAnswerCapacity(pollMedia.poll.answers.size)
        val message =
            DiscourseRows.localMessage(
                post.id.toInt(),
                DiscourseRows.epochSeconds(post.createdAt),
                topicId,
                user.id,
                pollMedia,
            )
        // The floor's own title belongs on its first bubble, which a poll opening the body is.
        DiscourseRows.applyAuthorTitle(message, post)
        // A poll the floor's body opens with is that floor's first bubble, so it carries the reply
        // header like any other first bubble (set before the MessageObject reads it).
        DiscourseRows.applyReply(message, replyTo)
        return DiscourseRows.messageObject(message, users)
    }
}
