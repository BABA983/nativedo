package io.github.baba983.nativedo.core.model

import kotlinx.serialization.Serializable

@Serializable
data class CategorySummary(
    val id: Int,
    val name: String,
    val slug: String = "",
    val colorHex: String = "",
    val textColorHex: String = "",
    val parentCategoryId: Int? = null,
    /** The reader's own level: 0 mute, 1 regular, 2 tracking, 3 watching, 4 watching first posts. */
    val notificationLevel: Int = 1,
    val readRestricted: Boolean? = null,
)
