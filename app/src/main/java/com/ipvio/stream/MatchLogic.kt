package com.ipvio.stream

/**
 * Matching a playlist title with TMDB hits (without Android, testable).
 *
 * Formerly the first hit was always taken. But TMDB also sorts by popularity: for "Game of Thrones" a popular
 * spin-off with a single season can be at the front – then the series shows wrong images and nothing at all from season 2.
 * Now a hit with exactly the same name wins; if there is none, the first TMDB hit remains.
 */
object MatchLogic {
    /** A search hit from TMDB (series or movie). */
    data class Candidate(val id: Int, val name: String?, val original: String?, val year: String?, val votes: Int)

    private val MARKS = Regex("""\p{Mn}+""")
    private val NON_ALNUM = Regex("""[^\p{L}\p{N}]+""")

    /** Comparison form: lowercase, without accents and punctuation, "&" = "and". */
    fun norm(t: String?): String {
        if (t.isNullOrBlank()) return ""
        val s = java.text.Normalizer.normalize(t.lowercase(), java.text.Normalizer.Form.NFD).replace(MARKS, "")
            .replace("&", " and ").replace("ß", "ss")
        return s.replace(NON_ALNUM, " ").trim()
    }

    /** Same title (name or original name)? A year at the end of the playlist title is ignored as a second try (#218). */
    fun sameTitle(title: String, name: String?, original: String? = null): Boolean {
        val st = searchTitle(title)
        val n = norm(st)
        if (n.isNotEmpty() && (n == norm(name) || n == norm(original))) return true
        val nb = trailingYear(st)?.first?.let { norm(it) } ?: return false
        return nb.isNotEmpty() && (nb == norm(name) || nb == norm(original))
    }

    private val YEAR_END = Regex("""^(.*\S)\s+[\(\[]?\s*((?:19|20)\d{2})\s*[\)\]]?$""")

    /**
     * "Tulsa King 2022" gives ("Tulsa King", 2022): a year (1900 to 2029) at the end of a title that has more in front of it (#218).
     * Only for a second try: a title can really end in a number ("Wonder Woman 1984"), so the full title is searched first.
     */
    fun trailingYear(title: String): Pair<String, Int>? {
        val m = YEAR_END.matchEntire(title.trim()) ?: return null
        val y = m.groupValues[2].toInt()
        if (y > 2029) return null
        val base = m.groupValues[1].trim().trim('-', '|', ':', ' ')
        return if (base.isBlank()) null else base to y
    }

    // Language/country tag at the start: "DE - ", "DE: ", "|DE| ", "[DE] ", "(GER) ", "DE | "
    private val LEAD = Regex("""^\s*[\[(|]?\s*([A-Za-z]{2,4})\s*(?:[\])|]\s*[-–|:]?|\s*[-–|:])\s*""")

    /**
     * Title for the TMDB search: without the provider's language tag at the start (also "DE - ", which stays in the displayed title).
     * "DE - Game of Thrones" otherwise found other series at TMDB.
     */
    // T-067: country added to tell two series of the same name apart ("The Office (UK)"); TMDB names them without it
    private val COUNTRY_END = Regex("""\s*[\(\[]\s*(?:US|UK|AU|NZ|CA)\s*[\)\]]\s*$""", RegexOption.IGNORE_CASE)

    // T-074: season in the series name ("Маша и Медведь. Сезон 5", "Lupin (Season 2)", "Невский 2 сезон"); TMDB names
    // the series without it, so the search found nothing and the trend list never matched
    private val SEASON_END = Regex(
        """(?iu)[\s.,:;|–—-]*[(\[]?\s*(?:(?:сезон|season|staffel|saison|temporada|stagione|seizoen|sezon)\s*\d{1,2}(?:\s*[-–]\s*\d{1,2})?|\d{1,2}(?:\s*-?(?:й|ый))?\s*(?:сезон|season|staffel))\s*[)\]]?[\s.]*$"""
    )

    private val SEASON_NUM = Regex("""(?iu)(?:(?:сезон|season|staffel|saison|temporada|stagione|seizoen|sezon)\s*(\d{1,2})|(\d{1,2})(?:\s*-?(?:й|ый))?\s*(?:сезон|season|staffel))""")

    /** Season number in the name ("Невский. Сезон 5" = 5), 0 if the name holds none (T-074). */
    fun seasonOf(title: String): Int {
        val m = SEASON_END.find(title.trim()) ?: return 0
        val n = SEASON_NUM.find(m.value) ?: return 0
        return (n.groupValues[1].ifEmpty { n.groupValues[2] }).toIntOrNull() ?: 0
    }

    fun searchTitle(title: String): String {
        var t = title.trim().replace(COUNTRY_END, "").ifEmpty { title.trim() }
        t = t.replace(SEASON_END, "").trim().ifEmpty { t }
        repeat(2) {
            val m = LEAD.find(t) ?: return@repeat
            if (LangTagLogic.detect(m.groupValues[1]) == null) return@repeat
            val rest = t.substring(m.range.last + 1).trim()
            if (rest.isNotEmpty()) t = rest
        }
        return t
    }

    /**
     * Best hit: exactly the same name (for movies with a matching year preferred), among several equal ones the one with the most
     * votes. Without a hit of the same name the first TMDB hit (as before).
     *
     * T-073: among hits of the same name, one whose ORIGINAL name is the title wins over one that only carries the title as
     * translation. Searching "Корни" in Russian returns the Russian series "Корни" (2020) and "Roots" (1977, Russian name
     * "Корни"); without this rule the one with more votes (Roots) won.
     */
    fun pick(title: String, year: Int?, results: List<Candidate>): Candidate? {
        if (results.isEmpty()) return null
        val exact = results.filter { sameTitle(title, it.name, it.original) }
        if (exact.isEmpty()) return results.first()
        return best(title, year, exact)
    }

    /** Among hits that all carry the title: matching year (movies), then original name, then most votes. */
    fun best(title: String, year: Int?, exact: List<Candidate>): Candidate? {
        val y = year?.toString()
        val sameYear = if (y != null) exact.filter { it.year == y } else emptyList()
        val pool = sameYear.ifEmpty { exact }
        return pool.filter { sameOriginal(title, it.original) }.ifEmpty { pool }.maxByOrNull { it.votes }
    }

    /** The title is the original name of the hit (not only its translation). */
    fun sameOriginal(title: String, original: String?): Boolean {
        val n = norm(searchTitle(title))
        return n.isNotEmpty() && n == norm(original)
    }

    /**
     * Does a stored hit still fit? No if the playlist has more seasons than the series at TMDB
     * (typical for a wrong hit), or if neither name nor original name matches the title and there is a better one.
     */
    fun seasonsFit(playlistMaxSeason: Int, tmdbSeasons: Int): Boolean =
        playlistMaxSeason <= 0 || tmdbSeasons <= 0 || playlistMaxSeason <= tmdbSeasons
}
