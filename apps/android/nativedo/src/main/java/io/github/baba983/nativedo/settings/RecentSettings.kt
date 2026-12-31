package io.github.baba983.nativedo.settings

/** Persist only destination IDs. Resolve titles and actions against the current session's rows. */
internal object RecentSettings {
    private fun ids(saved: String) = saved.split(',').mapNotNull { it.toIntOrNull() }.distinct()

    @JvmStatic
    fun visit(saved: String, id: Int): String =
        (listOf(id) + (ids(saved) - id)).take(8).joinToString(",")

    @JvmStatic
    fun <T : Any> visible(saved: String, current: Map<Int, T>): List<T> =
        ids(saved).mapNotNull(current::get)
}
