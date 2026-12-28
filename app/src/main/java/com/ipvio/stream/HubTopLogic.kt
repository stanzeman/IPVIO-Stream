package com.ipvio.stream

/**
 * T-901: the "Top 10" rows of the Kids hub. The own trend board ([TrendLogic]) names the titles of today first; it often holds only
 * a few titles for children, so the list is filled up with "Popular & new" ([HomeListsLogic.popularNew]). Pure logic, covered by
 * `HubTopLogicTest`.
 */
object HubTopLogic {
    /** Cards of the row. */
    const val SHOWN = 10
    /** Titles of the list behind "Show all". */
    const val LIST = 20

    /** [trend] in its order, then [popular], each [key] once, at most [max]. */
    fun <T> list(trend: List<T>, popular: List<T>, key: (T) -> String, max: Int = LIST): List<T> {
        val seen = HashSet<String>()
        return (trend.asSequence() + popular.asSequence()).filter { seen.add(key(it)) }.take(max).toList()
    }
}
