package com.ipvio.stream

import org.junit.Assert.assertEquals
import org.junit.Test

/** T-082: trailer language order title-info language, app language, English. */
class TrailerLangOrderTest {
    private fun v(k: String, l: String?, t: String = "Trailer", o: Boolean = true) = TrailerLogic.Video(k, "YouTube", t, l, o)

    @Test fun order_russianInfoGermanApp() {
        assertEquals(listOf("ru", "de", "en"), TrailerLogic.langOrder("ru", "de"))
        assertEquals(listOf("ru", "en"), TrailerLogic.langOrder("ru", "ru"))
        assertEquals(listOf("en"), TrailerLogic.langOrder("en", "EN"))
    }

    @Test fun pick_followsOrder() {
        val order = TrailerLogic.langOrder("ru", "de")
        val all = listOf(v("enTrailer01", "en"), v("deTrailer01", "de"), v("ruTrailer01", "ru"), v("frTrailer01", "fr"))
        assertEquals("ruTrailer01", TrailerLogic.pick(all, order)!!.key)
        assertEquals("deTrailer01", TrailerLogic.pick(all.filter { it.lang != "ru" }, order)!!.key)
        assertEquals("enTrailer01", TrailerLogic.pick(all.filter { it.lang == "en" || it.lang == "fr" }, order)!!.key)
        assertEquals("frTrailer01", TrailerLogic.pick(all.filter { it.lang == "fr" }, order)!!.key)
    }

    @Test fun pick_languageBeforeType() {
        val order = TrailerLogic.langOrder("ru", "de")
        assertEquals("ruTeaser001", TrailerLogic.pick(listOf(v("enTrailer01", "en"), v("ruTeaser001", "ru", "Teaser")), order)!!.key)
        assertEquals("ruTrailer01", TrailerLogic.pick(listOf(v("ruTeaser001", "ru", "Teaser"), v("ruTrailer01", "ru", o = false)), order)!!.key)
    }
}
