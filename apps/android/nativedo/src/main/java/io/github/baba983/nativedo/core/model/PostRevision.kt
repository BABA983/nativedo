package io.github.baba983.nativedo.core.model

/** One edit of a post: who made it, and what it changed from the version before. */
data class PostRevision(
    /** This version's place among the ones the reader may see, and how many there are. */
    val version: Int,
    val versionCount: Int,
    /** The site's numbers of the edits beside this one, or null at either end. */
    val previous: Int?,
    val next: Int?,
    val editor: String,
    val editedAt: String,
    val reason: String = "",
    /** The site's own diffs, as HTML with `ins` and `del`; blank when it gave none. */
    val bodyDiff: String = "",
    val titleDiff: String = "",
    /** Before and after, or null when the edit left them alone. */
    val tags: Pair<List<String>, List<String>>? = null,
    val categories: Pair<Int?, Int?>? = null,
)
