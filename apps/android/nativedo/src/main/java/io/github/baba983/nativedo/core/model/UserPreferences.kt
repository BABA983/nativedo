package io.github.baba983.nativedo.core.model

/**
 * The reader's own Discourse preferences, the part of `GET /u/{username}.json`'s `user_option`
 * this client offers. The site carries dozens of options; the ones here are the notification,
 * tracking and profile-visibility choices that change what a linux.do reader sees and receives.
 *
 * <p>Every field mirrors the site's option name in snake case; the values are the site's own
 * enums, not re-numbered. A field the site did not send keeps the default declared here, and the
 * screen draws that row from the fetched object only - so a value the site refuses to answer is
 * never shown as if it were the reader's.</p>
 */
data class UserPreferences(
    /** `like_notification_frequency`: 0 always, 1 first time and daily, 2 first time, 3 never. */
    val likeNotificationFrequency: Int = 0,
    /** `notify_on_linked_posts`: someone quotes, mentions or links to the reader. */
    val notifyOnLinkedPosts: Boolean = true,
    /**
     * `notification_level_when_replying`: the level a topic gets once the reader replies in it.
     * Discourse's NotificationLevels: 1 regular, 2 tracking, 3 watching.
     */
    val notificationLevelWhenReplying: Int = 2,
    /** `auto_track_topics_after_msecs`: how long a topic is read before it is tracked; -1 never. */
    val autoTrackTopicsAfterMsecs: Int = 300000,
    /**
     * `new_topic_duration_minutes`: what the reader considers a new topic; -1 not viewed yet,
     * -2 since the last visit, otherwise a duration in minutes.
     */
    val newTopicDurationMinutes: Int = 2880,
    /** `allow_private_messages`: other users may send the reader private messages. */
    val allowPrivateMessages: Boolean = true,
    /**
     * `hide_profile`: the site's own profile switch, literally "hide my public profile and
     * presence". Discourse's `UserUpdater::OPTION_ATTR` accepts `hide_profile` (and
     * `hide_presence`), and the `hide_profile_and_presence` column the serializer also carries is
     * derived from those two by a model callback - writing the combined field directly is
     * silently filtered out, so the client writes `hide_profile` the way the site's own
     * preferences page does.
     */
    val hideProfile: Boolean = false,
    /**
     * `email_level`: mail for replies, mentions and other notifications. Discourse's
     * `UserOption.email_level_types`: 0 always, 1 only when away, 2 never.
     */
    val emailLevel: Int = 1,
    /** `email_messages_level`: mail for private messages, with the same three values. */
    val emailMessagesLevel: Int = 0,
    /** `email_digests`: the activity summary is sent at all; off is the site's "never". */
    val emailDigests: Boolean = true,
    /** `digest_after_minutes`: how often the summary is sent, one of the site's digest frequencies. */
    val digestAfterMinutes: Int = 10080,
    /** `muted_usernames`, beside `user_option`: users whose notifications and messages are dropped. */
    val mutedUsernames: List<String> = emptyList(),
    /** `ignored_usernames`: users whose posts are hidden too, each until a date the site keeps. */
    val ignoredUsernames: List<String> = emptyList(),
    /** `can_ignore_users`: the site lets this reader ignore (trust level gated on linux.do). */
    val canIgnoreUsers: Boolean = false,
    /** `user_auth_tokens`: where the reader is signed in, this app's own session included. */
    val devices: List<LoginDevice> = emptyList(),
) {
    /** These preferences after the site signed device [id] out. */
    fun withoutDevice(id: Long): UserPreferences = copy(devices = devices.filterNot { it.id == id })

    /**
     * These preferences after the site accepted [level] for [username]. The site keeps a user in
     * at most one list - muting lifts an ignore and the other way round - and `normal` lifts both.
     */
    fun withUserLevel(username: String, level: String): UserPreferences {
        val muted = mutedUsernames.filterNot { it.equals(username, ignoreCase = true) }
        val ignored = ignoredUsernames.filterNot { it.equals(username, ignoreCase = true) }
        return when (level) {
            "mute" -> copy(mutedUsernames = muted + username, ignoredUsernames = ignored)
            "ignore" -> copy(mutedUsernames = muted, ignoredUsernames = ignored + username)
            else -> copy(mutedUsernames = muted, ignoredUsernames = ignored)
        }
    }

    /**
     * These preferences after the site accepted [value] for [field], the option's own snake-case
     * name. The screens write one field at a time and redraw from this, so the field name is the
     * only key a row needs; a field this model does not carry leaves it unchanged.
     */
    fun withField(field: String, value: String): UserPreferences = when (field) {
        "like_notification_frequency" -> copy(likeNotificationFrequency = value.toInt())
        "notify_on_linked_posts" -> copy(notifyOnLinkedPosts = value.toBoolean())
        "notification_level_when_replying" -> copy(notificationLevelWhenReplying = value.toInt())
        "auto_track_topics_after_msecs" -> copy(autoTrackTopicsAfterMsecs = value.toInt())
        "new_topic_duration_minutes" -> copy(newTopicDurationMinutes = value.toInt())
        "allow_private_messages" -> copy(allowPrivateMessages = value.toBoolean())
        "hide_profile" -> copy(hideProfile = value.toBoolean())
        "email_level" -> copy(emailLevel = value.toInt())
        "email_messages_level" -> copy(emailMessagesLevel = value.toInt())
        "email_digests" -> copy(emailDigests = value.toBoolean())
        "digest_after_minutes" -> copy(digestAfterMinutes = value.toInt())
        else -> this
    }
}
