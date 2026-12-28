# T-901: Kids hub of release 1.6 with the own Top 10

Status: implemented, **not device tested**. Own build only. Own task numbers start at T-901, because the original app keeps using the next free ones. Asked for by the maintainer of the fork on 28 Dec 2026.
Replaces T-077 (Kids area) and T-080 (its age limit).

## Goal

Take over the Kids hub of the original app (T-276g) instead of the own Kids area, and show the own Top 10 in it.

## What changed

- Removed: the own Kids page, `KidsLogic`, the section "Kids tab" in Settings > Parental control. The stored values
  `parental_kids_age` and `parental_kids_unrated` are no longer read. They are not copied to the hub.
- `HomeScreen.kt`: the hub ranks its movies and series with the own trend board (`TrendLogic.rank`) and shows "Top 10 movies" and
  "Top 10 series" in place of "Popular for kids". `HubTopLogic` fills the list up with "Popular & new". The option of T-076 does not
  apply in the hub.
- `MenuLogic.kt`: Kids keeps the menu id 12 of the own build, Anime gets 15 (original: 15 and 14), so stored menu orders stay valid.
- `DictKidsTop.kt`: the texts of the two rows in all languages.

## Differences to the replaced Kids area

| | Own area (before) | Kids hub (now) |
|---|---|---|
| Switched on | always | off by default, per profile, after agreeing to the TMDB requests |
| Age limit | default 12, can be off | "Highest age" 0, 6, 12 or 16, default 6 |
| Several ratings | the strictest counts | own country first, then the US |
| No rating known | shown | hidden (switch "Show titles without an age rating") |
| Anime | own rows | part of the hub; an Anime hub of its own exists |

## Risks

- A child may see fewer or other titles than before; the default age is lower.
- The own trend list often names only a few children's titles; the rest of the row is "Popular & new".

## Test steps

1. Settings > Genres & categories > "Smart categories": switch them on, then "Kids hub"; agree. "Kids" appears in the menu.
2. Open Kids: under the big picture "Top 10 movies" and "Top 10 series" with numbers; no title twice, only suitable titles.
3. Switch to "Movies": only the movie row stays. "Show all" lists up to 20 titles.
4. Set "Highest age" to 12: the rows change.
5. Movies and Series: "Top 10 today" as before. Home: as before, without cartoons in the Top 10.
6. Settings > View > menu: "Kids" can be moved and hidden; Archive, Discover and Anime open the right pages.

## Test results

JVM tests run outside Gradle: `HubTopLogicTest` and the other logic tests. No Gradle build, no device test.
