# T-083 "Popular & new" without duplicates

- **Goal:** the same film or series from several playlist entries shows once in "Popular & new" (Home, Movies, Series, Kids). Upstream 1.5.2 (its T-073) did this for its "Top rated" row, which this build replaced by "Popular & new".
- **Affected files:** `HomeListsLogic.kt` (`popularNew` takes an optional key, uses `TopRatedLogic.distinctByKey`), `HomeScreen.kt` (`tmdbKeyOf`: provider TMDB id first, cached id as fallback; passed to the three `popularNew` calls), `docs/BEHAVIOUR-REGISTER.md` (B-006 and the marker of the provider-id entry now point to this code), test `PopularNewUniqueTest.kt`.
- **Acceptance:** two entries with the same TMDB id appear once, the better-ranked one stays; titles without an id stay; filling up with older titles skips copies already shown.
- **Risks:** titles without a known TMDB id cannot be compared and may still appear twice.
- **Tests:** JVM 859 OK (new `PopularNewUniqueTest` 3). `behaviour-check.sh`: 37 markers, 0 missing. Not built with Gradle, not device tested.
- **Status:** implemented on branch `feat/T-083-popular-new-unique`, waiting for the maintainer's go to merge into `my-build`.

## Device test steps
1. Home: "Popular & new · Movies" and "Popular & new · Series", also "Show all": no title twice.
2. Movies tab and Kids tab: the "Popular & new" row: no title twice.
