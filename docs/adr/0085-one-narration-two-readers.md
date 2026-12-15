# 85. One narration, two readers — tried, not taken

Status: rejected

Sharing the narration between the two readers was the first plan, and it is
recorded here because it looks obviously right until the interface is written
down properly. It was started, measured, and backed out.

## What was tried

Abstract the page and let everything above it be shared:

```kotlin
interface NarrationPage {
    fun play()
    val location: StateFlow<UtteranceAnchor>
}
```

`ReadAloudPlayback` already opened its navigator through a `fun interface`
(`NavigatorOpener`), so the seam looked cut. `UtteranceAnchor(locator, text)`
already existed with no Readium in it, so the vocabulary looked ready.

## What it actually needs

The interface is not two members. `ReadAloudPlayback` uses:

| Member | Where |
|---|---|
| `play()` | resuming |
| `pause()` | `pause()` |
| `skipToNextUtterance()` | `skipToNext()` |
| `skipToPreviousUtterance()` | `skipToPrevious()` |
| `playing: StateFlow<Boolean>` | the audio prefetcher |
| `location` **with an `href`** | `stopAtChapterEnd`, the prefetcher, `pendingSkipOrigin` |

That last row is what settles it: `UtteranceAnchor` is `(locator, text)` and has
no `href`, so sharing the page means a new location type, which means
`SpeechKey.at`, `prefetchFrom`, the failure anchor and the skip origin all move
with it — ten-odd call sites, in the one file a synced fork can least afford to
rewrite.

And the page is only the first seam. `ReadAloudSession` reads
`handle.preceding(...)`, `handle.bookFacts`, and stores checkpoints through
`checkpoints.save(handle, ...)`, so a `NarrationBook` interface has to carry
those too before the session can be shared.

## What is left

The EPUB narration keeps its shape. A Markdown narration should share what is
genuinely shared and no more:

- **`SpeechTtsEngine` and the voice settings** — a sentence is a sentence; the
  engine does not care which reader found it. This is the part worth sharing,
  and it is shared.
- **The session, the foreground service, the notification** — these are shaped
  around one book handle and one navigator. Markdown writes its own, smaller.

The estimate in the rejected plan — "~300 lines for the Markdown page" — was
wrong by a factor of three, and the difference was in the interface, not the
implementation.
