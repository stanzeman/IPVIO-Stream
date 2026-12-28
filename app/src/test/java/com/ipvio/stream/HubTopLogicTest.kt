package com.ipvio.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** T-901: the "Top 10" rows of the Kids hub. */
class HubTopLogicTest {
    private val same: (String) -> String = { it.lowercase() }

    @Test fun trendTitlesComeFirstInTheirOrder() =
        assertEquals(listOf("c", "a", "b", "d"), HubTopLogic.list(listOf("c", "a"), listOf("b", "d"), same))

    @Test fun aTitleInBothListsShowsOnceAtItsTrendPlace() =
        assertEquals(listOf("b", "a", "c"), HubTopLogic.list(listOf("b"), listOf("a", "B", "c"), same))

    @Test fun withoutTrendTitlesThePopularOnesFillTheRow() =
        assertEquals(listOf("a", "b"), HubTopLogic.list(emptyList(), listOf("a", "b"), same))

    @Test fun theListIsCut() {
        val many = (1..50).map { "t$it" }
        assertEquals(HubTopLogic.LIST, HubTopLogic.list(many, many, same).size)
        assertEquals(many.take(3), HubTopLogic.list(many, emptyList(), same, 3))
        assertTrue(HubTopLogic.SHOWN <= HubTopLogic.LIST)
    }

    @Test fun nothingAtAllGivesAnEmptyList() = assertTrue(HubTopLogic.list(emptyList<String>(), emptyList(), same).isEmpty())
}
