package io.github.baba983.nativedo.topic

import io.github.baba983.nativedo.core.model.Post
import io.github.baba983.nativedo.core.model.PostBoost
import io.github.baba983.nativedo.core.model.PostPoll
import io.github.baba983.nativedo.core.model.PostPollOption
import io.github.baba983.nativedo.core.model.PostPollVote
import io.github.baba983.nativedo.core.model.PostReaction
import io.github.baba983.nativedo.core.model.PostReactionRendering
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal class PostActionsTest {
    private val post = Post(42, authorUsername = "alice", cookedHtml = "<p>Original</p>")

    @Test
    fun boostLimitsCountShortcodesAndUnicodeEmojiTogether() {
        assertNotNull(DiscourseBoosts.problem("  "))
        val five = ":heart:".repeat(4) + "😀"
        assertNull(DiscourseBoosts.problem(five + "字".repeat(11)))
        assertNotNull(DiscourseBoosts.problem(five + "字".repeat(12)))
        assertNotNull(DiscourseBoosts.problem(five + "😀"))
    }

    @Test
    fun moderatingAnotherBoostDoesNotAllowASecondOne() {
        val other = PostBoost(3, "Hi", "other", canDelete = true)
        val mine = PostBoost(7, "Hello", "Baba", canDelete = true)
        val boosted = post.copy(canBoost = true, boosts = listOf(other)).withBoost(mine)
        assertEquals(mine, DiscourseBoosts.own(boosted, "baba"))
        assertNull(DiscourseBoosts.own(boosted, "alice"))
        assertFalse(boosted.withoutBoost(3, own = false).canBoost)
        assertEquals(post.copy(canBoost = true, boosts = listOf(other)), boosted.withoutBoost(7, own = true))
    }

    @Test
    fun reactionGlyphsRoundTripWithoutSubstitutingFallbackLabels() {
        for (id in listOf("+1", "heart", "laughing", "open_mouth", "clap", "tada", "confetti_ball",
                "hugs", "distorted_face", "eyes", "rocket", "thinking", "tieba_087", "site_custom")) {
            assertEquals(id, DiscourseReactions.idOf(DiscourseReactions.emoticonOf(id)))
        }
        assertEquals("heart", DiscourseReactions.idOf("❤️"))
        assertEquals("87", PostReactionRendering.fallbackLabel("tieba_087"))
        val catalog = mapOf("heart" to "site.png")
        assertEquals("custom.png", PostReactionRendering.iconUrl("heart", "custom.png", catalog))
        assertEquals("site.png", PostReactionRendering.iconUrl("heart", " ", catalog))
        assertNull(PostReactionRendering.iconUrl("other", null, catalog))
    }

    @Test
    fun aBareToggleResponseCannotClearTopicPermissionsOrBookmarks() {
        val before = post.copy(canEdit = true, isBookmarked = true, reportReasonIds = listOf(7))
        val changed = post.copy(reactions = listOf(PostReaction("heart", 4)), reactionUsersCount = 4,
            currentUserReaction = "heart")
        assertEquals(changed.copy(canEdit = true, isBookmarked = true, reportReasonIds = listOf(7)),
            before.withReactionsOf(changed))
    }

    @Test
    fun onlyRemovingTheLastChoiceRetractsAMultipleVote() {
        val poll = PostPoll(name = "tools", votes = listOf(PostPollVote("b")))
        assertEquals(listOf("a"), DiscoursePolls.selectionFor(poll, "a")!!.digests)
        assertTrue(DiscoursePolls.selectionFor(poll, "b")!!.retract)
        val multiple = poll.copy(type = "multiple")
        assertEquals(setOf("a", "b"), DiscoursePolls.selectionFor(multiple, "a")!!.digests.toSet())
        assertTrue(DiscoursePolls.selectionFor(multiple, "b")!!.retract)
        val both = multiple.copy(votes = multiple.votes + PostPollVote("a"))
        val remaining = DiscoursePolls.selectionFor(both, "b")!!
        assertFalse(remaining.retract)
        assertEquals(listOf("a"), remaining.digests)
        assertNull(DiscoursePolls.selectionFor(poll.copy(status = "closed"), "a"))
        assertNull(DiscoursePolls.selectionFor(poll, ""))
    }

    @Test
    fun rankedVotesIncludeSkippedOptionsAndDrawInTheReadersOrder() {
        val poll = PostPoll(name = "order", type = "ranked_choice",
            options = listOf("a", "b", "c").map { PostPollOption(it, it.uppercase()) })
        assertNull(DiscoursePolls.selectionFor(poll, "b"))
        val selection = PollVoteSelection.ranked(poll, listOf("b", "a"))
        assertEquals(mapOf("a" to 2, "b" to 1, "c" to 0), selection.ranks)
        val voted = poll.copy(votes = listOf(PostPollVote("a", 2), PostPollVote("b", 1), PostPollVote("c", 0)))
        val media = DiscoursePolls.media(voted)
        assertEquals(listOf("② A", "① B", "C"), media.poll.answers.map { it.text.text })
        assertEquals(listOf(true, true, false), media.results.results.map { it.chosen })
    }

    @Test
    fun longPollKeepsAllDigestsAndOnlyUpdatesTheMatchingQuestion() {
        val poll = PostPoll(id = 11, name = "one", title = "Which?", isPublic = true,
            options = (1..24).map { PostPollOption("option-$it", "Choice $it", votes = it) })
        val other = poll.copy(id = 12, name = "two")
        val floor = post.copy(polls = listOf(other, poll))
        val media = DiscoursePolls.media(poll)
        assertEquals(poll, DiscoursePolls.pollOf(floor, media))
        assertTrue(media.poll.public_voters)
        assertEquals(poll.options.map { it.id }, media.poll.answers.map { it.option.decodeToString() })
        assertEquals(300, media.results.total_voters)
        assertEquals(floor, floor.withUpdatedPoll(poll.copy(id = 12, voters = 13)))
        assertEquals(listOf(other, poll.copy(voters = 13)),
            floor.withUpdatedPoll(poll.copy(title = "", voters = 13)).polls)
    }
}
