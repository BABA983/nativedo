package io.github.baba983.nativedo.core.model

/**
 * One of the site's own reasons for reporting (Discourse's flags, its custom ones included). A chat
 * message names the ones it accepts by [key], a post by [id].
 */
data class ReportReason(
    val id: Int,
    val key: String,
    val name: String,
    val description: String,
    val needsMessage: Boolean,
)
