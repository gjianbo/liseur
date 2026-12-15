# 87. Markdown search runs on a Readium publication in memory

Status: accepted

## Context

After the chrome work (D) the Markdown reader's search is still its own: a
jsoup pass over `md_chapter.html` (`searchChapters`). The EPUB reader asks
Readium instead — `publication.search(query)`, its StringSearchService.

E ("A-lite") asked whether a Markdown book can be a Readium publication
without any file: a `Manifest` over the chapter HTML and a `Container` that
serves it. The spike (`MdReadiumSpikeTest`) answered:

- an in-memory `Publication` can be built from `md_chapter.html`;
- its `StringSearchService` finds a query and returns Locators (text context
  filled, `progression` set);
- `DefaultLocatorService.locate(locator)` accepts a text-only Locator — it
  only checks the href is in the reading order, it does not resolve words;
  that happens in the navigator's reflowable JS (TextQuoteSelector);
- a search Locator carries `Locator.Text` but no `cssSelector` — Readium's
  search does not know the DOM block a `MdAnchorRef` names;
- `EpubNavigatorFactory` accepts the in-memory publication and
  `EpubPreferences(scroll = true)`.

The renderer switch (path A proper — EpubNavigatorFragment for the page,
mermaid/katex script injection, scroll mode with long tables) was not
attempted. The spike did not verify it.

## Decision

**Use the in-memory publication for the Markdown search and retire the jsoup
search.** The rest of E stays unbuilt until a renderer switch is on the table.

`ui/markdown/MdReadiumSearch.kt` builds the publication: `Manifest` with one
`Link` per chapter (href = `MdAnchors.href(bookId, chapterId)`, the path the
anchor codec already uses, mediaType XHTML), a `Container` serving each
chapter as a document with the reader's `body > main#md-content` wrapper,
`StringSearchService.createDefaultFactory()` as the search service, and the
language `MdLanguage.guess` would name.

`MdSearch.searchChapters` becomes a suspend function over that publication.
The Locator's href gives the chapter id back, the order the locators come in
gives the per-chapter `occurrence` `MD_FIND` counts, and
`Locator.Text.before / highlight / after` gives the snippet
(`SNIPPET_CONTEXT` each side, ellipses when cut).

## What it does not answer

- `LocatorService.locate` is a href check, not a text lookup; the reader's
  `MD_GO` quote anchor is still what lands on a passage.
- A search Locator has no `cssSelector`; the `MdAnchorRef` selector still
  comes from the page's own selection anchor.
- The navigator, `DecorableNavigator`, `Navigator.currentLocator` and the
  scroll-mode questions remain untested.
