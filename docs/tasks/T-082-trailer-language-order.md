# T-082 Trailer language order

- **Goal:** the trailer on the detail page is chosen in this language order: title-info language (T-061), then the app language (by default the system language), then English, then any other. Example: title info Russian, app German: Russian, German, English.
- **Affected files:** `TrailerLogic.kt` (`langOrder`, `pick` with a language list; language now ranks before trailer/teaser), `Meta.kt` (TMDB `include_video_language` and the pick use the same order), test `TrailerLangOrderTest.kt`.
- **Acceptance:** a Russian trailer wins over German and English; without Russian a German one wins; without both English; a Russian teaser wins over an English trailer.
- **Risks:** titles whose details were loaded before this change keep their stored trailer until their TMDB details are loaded again. One more language in the TMDB request (no extra request).
- **Tests:** JVM 859 OK (new `TrailerLangOrderTest` 3, `TrailerLogicTest` unchanged and green). Not built with Gradle, not device tested.
- **Status:** implemented on branch `feat/T-082-trailer-language-order`, waiting for the maintainer's go to merge into `my-build`.

## Device test steps
1. Settings: title-info language Russian, app language German.
2. Open a Russian film with a Russian trailer on TMDB: the trailer is Russian.
3. Open a German/international film with a German trailer but no Russian one: the trailer is German.
4. A title with only English trailers: English.
