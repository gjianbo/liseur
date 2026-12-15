# 86. A Markdown book is packaged as a publication to be read aloud

Status: accepted

ADR 85 tried to share the EPUB narration by abstracting its page, and backed
out: the interface is six members, not two, and the session needs more than a
page. This takes the other road the same spike suggested — **do not abstract
anything; hand the narration a book it already understands.**

## Context

`SpeechReadAloud.start` takes an `OpenBookHandle`, which is
`internal constructor(bookId, publication, ...)`. Everything the narration does
is built on that publication: Readium's `TtsNavigator` cuts its spine into
sentences, walks chapters, and reports a locator for every sentence.

A Markdown book is chapters of HTML in `mdbooks.db`. The spike
(`MdPublicationSpikeTest`) packed two of them into an EPUB and asked Readium to
open it: two spine items, `zh-Hans`, sentences at the chapter's head, and
reading on crossed into the second chapter. So a Markdown book *can* be a
publication — not by pretending, but by actually being packaged as one.

## Decision

**Package the book, hand it over, share the rest.**

```
md_chapter rows ──▶ EPUB in cache ──▶ Publication ──▶ OpenBookHandle
                                                         │
                                   SpeechReadAloud.start(handle, locator, …)
                                                         │
         session · playback · foreground service · notification · Bluetooth ·
         checkpoints · settings · OpenAI TTS                    ← all shared
```

No upstream file is edited. `MdPublication` writes the file; the reader starts
the narration with the handle; the page follows the locator it is told.

The alternative — a fake publication built in memory — was not taken because
Readium's own parser is what decides whether a publication is well-formed, and
an EPUB on disk is the shape that parser is certain about.

## Design

**The file.** `cacheDir/md-narration/<bookId>-<importedAt>-v<format>.epub`,
written once per import and reused: re-importing changes `importedAt`, and a
change to the package's shape bumps the format, so a stale package is never
read. Written to `.tmp` and renamed, so a killed write leaves the old file
rather than half a book; packaging is serialized by a mutex, because two taps
can ask at once.

**The structure.** `mimetype` stored uncompressed (a reflowable EPUB is
identified by it, and a deflated one is not an EPUB), `META-INF/container.xml`,
`OEBPS/content.opf` with the chapters in `orderSort` order, and one
`OEBPS/<chapterId>.xhtml` per chapter. UTF-8 throughout: the books are Chinese
as often as not.

**The chapter's HTML.** `md_chapter.html` is a rendered fragment, so each one is
wrapped in a document of its own — Readium reads resources, not fragments. The
body keeps the reader's `body > main#md-content` wrapper: Readium writes the
sentence's CSS selector against this document, and Readium names it
`#md-content > p`, which is only a real block on the page when the page has
that same wrapper. Without it every selector was one level off and a spoken
sentence could only be found by its words — the first occurrence, if repeated.

**The mapping.** A sentence comes back as `PageSentence(text, href, selector,
before)`. The `href` is a chapter id, which is the one thing the Markdown reader
needs to know which chapter to show; the `selector` is what its `MD_GO` already
takes. Nothing has to be recomputed from offsets.

**The language.** `MdLanguage.guess` over the first chapter, so a Chinese book
gets Chinese sentence rules and a Chinese voice.

## Consequences

The narration is the EPUB reader's, unchanged — including the parts that were
expensive to get right: the foreground service, the media notification,
Bluetooth keys, playing with the screen off, checkpointed listening, and the
OpenAI service.

Deleting a book has to delete its package too. It lives in `cacheDir`, so a leak
is reclaimed by the system, but `MdImporter.forgetBooks` removes it with the
book anyway: a cached publication of a deleted book is a narration that could
still be started.

A book with no chapters writes no package and reports why.

## Tests

`MdPublicationSpikeTest` — the shape Readium must accept, and the sentence walk
across a chapter boundary.

`MdPublicationTest` — the package itself: chapters in reading order, the
mimetype stored, the language guessed, and no file left behind when the write
fails.
