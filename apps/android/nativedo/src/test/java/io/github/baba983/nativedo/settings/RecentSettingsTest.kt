package io.github.baba983.nativedo.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class RecentSettingsTest {
    @Test fun revisitingAChildMovesItAheadOfRootRowsWithoutEvictingAnotherRow() {
        val saved = RecentSettings.visit("1,2,-1,3,4,5,6,7", -1)
        assertEquals("-1,1,2,3,4,5,6,7", saved)
        assertEquals("-6,-1,1,2,3,4,5,6", RecentSettings.visit(saved, -6))
    }

    @Test fun hiddenAccountRowsDisappearAndClearingLeavesNoFallbackActions() {
        val current = mapOf(1 to "主题", -1 to "搜索引擎")
        assertEquals(listOf("搜索引擎", "主题"), RecentSettings.visible("6,-1,1", current))
        assertEquals(emptyList<String>(), RecentSettings.visible("", current))
    }
}
