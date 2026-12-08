# T-151 "Top 10 today": only recent titles, no TV formats

- Goal: old movies and series no longer show up in "Top 10 today"; the TV show "КВН" (first aired 1986) was ranked first. Talk shows, news, reality shows and soaps are left out completely (maintainer's decision, 2026-12-08).
- Cause: the regional TMDB series lists (`discover/tv` with `air_date.gte`) take any series with an episode in the last 60 days, so long-running shows count as current; the worldwide trending lists had no age filter at all.
- Change: `TrendLogic.keep` decides per list entry when the board is loaded (`Trending.load`): movies from `year - 2` (`release_date`), series from `year - 5` (`first_air_date`), never TMDB TV genres 10763 News, 10764 Reality, 10766 Soap, 10767 Talk. Entries without a date are kept. `Board.rules` / `TrendLogic.RULES` (stored as "r" in the trend file, optional, old files read as 0) makes a board saved with older rules stale, so it is loaded again at once.
- Affected files: `TrendLogic.kt`, `Trending.kt`, `TrendLogicTest.kt`, `docs/BEHAVIOUR-REGISTER.md`, `CHANGELOG.md`.
- Acceptance: no title older than the limits and no TV format in "Top 10 today" after the next board load.
- Risks: an older series with a new season (first season before `year - 5`) no longer counts. The database-mode trending row uses the board titles, so it follows the same filter.
- Tests: 4 new JVM tests in `TrendLogicTest`; pure JVM suite 1186 OK (2026-12-08). Not built with Gradle, not device tested.
- Status: done, awaiting device test.
