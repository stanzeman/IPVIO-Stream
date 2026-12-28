package com.ipvio.stream

// T-901: the "Top 10" rows of the Kids hub.
// Format: key¦English¦Turkish¦Bosnian¦Croatian¦Serbian¦Spanish¦French¦Italian; the other languages have own columns below.
// Drafted, not reviewed by a native speaker.
val DictKidsTop = """
Top 10 Filme¦Top 10 movies¦İlk 10 film¦Top 10 filmova¦Top 10 filmova¦Top 10 filmova¦Top 10 películas¦Top 10 films¦Top 10 film
Top 10 Serien¦Top 10 series¦İlk 10 dizi¦Top 10 serija¦Top 10 serija¦Top 10 serija¦Top 10 series¦Top 10 séries¦Top 10 serie
Top 10 Filme · Kinder¦Top 10 movies · Kids¦İlk 10 film · Çocuk¦Top 10 filmova · Djeca¦Top 10 filmova · Djeca¦Top 10 filmova · Deca¦Top 10 películas · Niños¦Top 10 films · Enfants¦Top 10 film · Bambini
Top 10 Serien · Kinder¦Top 10 series · Kids¦İlk 10 dizi · Çocuk¦Top 10 serija · Djeca¦Top 10 serija · Djeca¦Top 10 serija · Deca¦Top 10 series · Niños¦Top 10 séries · Enfants¦Top 10 serie · Bambini
"""

val DictKidsTopNl = """
Top 10 Filme¦Top 10 films
Top 10 Serien¦Top 10 series
Top 10 Filme · Kinder¦Top 10 films · Kinderen
Top 10 Serien · Kinder¦Top 10 series · Kinderen
"""

val DictKidsTopAr = """
Top 10 Filme¦أفضل 10 أفلام
Top 10 Serien¦أفضل 10 مسلسلات
Top 10 Filme · Kinder¦أفضل 10 أفلام · أطفال
Top 10 Serien · Kinder¦أفضل 10 مسلسلات · أطفال
"""

val DictKidsTopPl = """
Top 10 Filme¦Top 10 filmów
Top 10 Serien¦Top 10 seriali
Top 10 Filme · Kinder¦Top 10 filmów · Dzieci
Top 10 Serien · Kinder¦Top 10 seriali · Dzieci
"""

val DictKidsTopZh = """
Top 10 Filme¦十大电影
Top 10 Serien¦十大剧集
Top 10 Filme · Kinder¦十大电影 · 儿童
Top 10 Serien · Kinder¦十大剧集 · 儿童
"""

val DictKidsTopPt = """
Top 10 Filme¦Top 10 filmes
Top 10 Serien¦Top 10 séries
Top 10 Filme · Kinder¦Top 10 filmes · Infantil
Top 10 Serien · Kinder¦Top 10 séries · Infantil
"""

val DictKidsTopHe = """
Top 10 Filme¦טופ 10 סרטים
Top 10 Serien¦טופ 10 סדרות
Top 10 Filme · Kinder¦טופ 10 סרטים · ילדים
Top 10 Serien · Kinder¦טופ 10 סדרות · ילדים
"""

val DictKidsTopUk = """
Top 10 Filme¦Топ-10 фільмів
Top 10 Serien¦Топ-10 серіалів
Top 10 Filme · Kinder¦Топ-10 фільмів · Діти
Top 10 Serien · Kinder¦Топ-10 серіалів · Діти
"""

/** Registers the T-901 texts; called by [Lang]. */
fun loadKidsTopTexts() {
    I18nCore.load(DictKidsTop)
    for ((code, block) in listOf("nl" to DictKidsTopNl, "ar" to DictKidsTopAr, "pl" to DictKidsTopPl, "zh" to DictKidsTopZh, "pt" to DictKidsTopPt, "he" to DictKidsTopHe, "uk" to DictKidsTopUk))
        I18nCore.loadColumn(I18nCore.CODES.indexOf(code), block)
}
