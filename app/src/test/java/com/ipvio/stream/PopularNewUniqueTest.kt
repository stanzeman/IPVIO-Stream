package com.ipvio.stream

import org.junit.Assert.assertEquals
import org.junit.Test

/** T-083: "Popular & new" shows each TMDB title once. */
class PopularNewUniqueTest {
    private class T(val name: String, val key: String?, val score: Double, val votes: Int, val year: Int)
    private fun info(t: T) = HomeListsLogic.Info(t.score, t.votes, t.year.toString(), false)

    @Test fun sameTmdbTitle_onceBestCopyStays() {
        val items = listOf(
            T("Godfather HD", "movie:238", 8.0, 100, 2026), T("Der Pate 4K", "movie:238", 8.0, 5000, 2026),
            T("Other", "movie:1", 7.0, 1000, 2026), T("NoId", null, 6.0, 10, 2026), T("NoId2", null, 6.0, 10, 2026)
        )
        val out = HomeListsLogic.popularNew(items, ::info, 2026) { it.key }.map { it.name }
        assertEquals(listOf("Der Pate 4K", "Other", "NoId", "NoId2"), out)
    }

    @Test fun fillUp_withOlder_skipsDuplicates() {
        val items = listOf(T("New", "movie:5", 8.0, 1000, 2026), T("Old copy", "movie:5", 9.0, 9000, 2000), T("Old", "movie:6", 7.0, 500, 2000))
        assertEquals(listOf("New", "Old"), HomeListsLogic.popularNew(items, ::info, 2026) { it.key }.map { it.name })
    }

    @Test fun withoutKey_unchanged() {
        val items = listOf(T("A", "movie:1", 8.0, 100, 2026), T("B", "movie:1", 7.0, 100, 2026))
        assertEquals(2, HomeListsLogic.popularNew(items, ::info, 2026).size)
    }
}
