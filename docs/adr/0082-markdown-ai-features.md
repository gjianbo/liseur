# 82. AI features in the Markdown reader

Status: proposed

Three features share one companion service and one prompt layer, and answer
three different questions: **explain** ("what does this sentence mean"),
**translate** ("what does this sentence say in my language"), and the
**companion** ("who is this, where are we, what happened"). They are decided
together because they share plumbing, and kept apart in the UI because a reader
reaching for one is not reaching for the others.

Phase 1 is explain. Translation needs no new work. The companion is a later
phase, and its design is recorded here so the adapter it needs is not invented
twice.

## Context

**Explain already works, once.** `MdExplainer` sends the chapter as context and
streams an answer into `MdExplainSheet`, with a prompt that already covers terms
of art, acronyms and names — it may use outside knowledge for them as long as it
says that is what it is doing, and it answers in plain prose. What it cannot do
is answer twice: the sheet is a dead end, and asking "in plainer words?" means
selecting the passage again and paying for a second request with no memory of
the first.

**The entry is mislabelled.** The selection bar's companion action runs the
explanation but takes its label from `companion_action`, "Ask companion",
because it shares the action with the EPUB reader's character lookup. The string
`md_explain_action` — "AI explain" — exists in every locale and is used nowhere.

**Translation already works, per selection.** Selecting a passage and tapping
translate opens `container.translate.Sheet(...)`, the same sheet the EPUB reader
uses, with the book's glossary and per-book preferences. Nothing is missing.

**The companion does not exist for Markdown at all.** The EPUB reader's sheet
offers characters, places and recaps; the Markdown reader offers a per-passage
explanation and nothing else.

The three features differ in how much of the EPUB code they can reuse, measured
against the modules they come from:

| Module | Files | Lines | Files importing Readium |
|---|---|---|---|
| `companion/` | 34 | 9,691 | 11 |
| `translate/` | 42 | 10,731 | 5 |
| `tts/` | 42 | 9,943 | 16 |

Read-aloud is out of scope: 16 of its 42 files drive Readium locators, and the
whole design is "utterance ↔ locator" so the page can highlight the sentence
being spoken. Markdown has no locators. A read-aloud would be a rewrite, not an
integration.

## Decision

### Explain — a conversation, entered from the selection

Select a passage, tap **AI explain** on the selection bar, read the answer in a
sheet. At the bottom are three fixed follow-ups — **plainer**, **example**,
**shorter** — which continue the same conversation.

Three fixed buttons rather than a free-text box: the question the reader has is
almost always one of those three, and a tap beats typing on a phone. A free
field can come later, once the conversation it needs is already there.

### Translate — keep it per selection, and nothing else

No whole-book translation. A 114-chapter book is a large unattended token bill;
the translation goes stale the moment the book changes; and the passage a reader
cannot follow is one paragraph, not a book they will read again in another
language. The EPUB reader offers whole-book translation because it pages through
pre-paginated resources — that argument does not carry over to chapters of
Markdown, and the feature would be built only because it exists elsewhere.

So the translate row is the existing selection action, unchanged, and this ADR
records the refusal so a later merge does not add the feature out of symmetry.

### Companion — a phase of its own, behind an adapter

Characters, places and recaps, entered from an advanced sheet, built on a
`MarkdownCatalog : BookCatalog<MdAnchor>`.

## Design

### Explain

**The label, without touching the shared bar.** `SelectionActionLayout` already
carries per-action label and style overrides (`withLabel`, `withStyle`); the
Markdown reader already uses the second one to shrink the copy button. It gains
`withLabel(SelectionAction.COMPANION.id, R.string.md_explain_action)` and
`withStyle(..., SelectionActionStyle.BOTH)` so the action reads as a word, not
an icon. No upstream file changes, and the dead string is used at last.

**The conversation, in the explainer.** `MdExplainer` keeps the messages it
sent: the system turn, the document-and-selection turn, then one assistant turn
per answer. A follow-up appends `assistant(previous answer)` and
`user(instruction)`, so the model sees what it already said. The document is
never resent, and the conversation is capped at the original exchange plus the
last four turns: an explanation is a question about one passage, not a chat.

**Replace or append.** "Plainer" and "shorter" rewrite the answer, so the sheet
shows one answer that changes. "Example" adds a paragraph, so the sheet shows
the answer followed by what was added. `MdExplainPanel` therefore holds the main
answer and a list of appended blocks, not one string.

**While streaming.** The three buttons are disabled until the answer finishes; a
follow-up during a stream would race the answer it is meant to refine. Failures
keep the previous answer on screen and retry only the turn that failed, not the
whole exchange.

### Translate

Nothing to build. The selection action calls the shared sheet, and the shared
sheet already carries the glossary and the per-book language preference. What
this section adds is a boundary: no background job, no `kept_translations` row
per Markdown book, no translated chapter stored beside the original.

### Companion

**The seam already exists.** The companion is written against
`BookCatalog<P>` — `map`, `scopeOf`, `passagesBefore`, `passagesOf` — and
`CompanionLookups<P>`, `RecapScheduler<P>` and `CodexBackedCatalog<P>` are all
generic over the position type. The only concrete implementation is
`PublicationCatalog : BookCatalog<Locator>`, the Readium adapter. Markdown needs
a second one:

| Member | Markdown source |
|---|---|
| `map` | `md_chapter` rows: `order` for the reading order, `title` for the names |
| `scopeOf` | The chapter holding the asked-from anchor, and everything before it |
| `passagesBefore` | Chapter `markdown`, split into paragraphs, in reading order |
| `passagesOf` | The same for one chapter |

**Storage is reusable.** `CodexStore` (`codex_book`, `codex_unit`,
`codex_passage`) and `CompanionStore` (`chapter_recap`, `recap_queue`,
`story_summary`) are keyed by `book_url` and chapter number, never by locator.
Nothing in them knows what a page is.

**What has to change outside the adapter.** `CodexViewModel` builds a
`PublicationCatalog` itself; it has to accept the catalog instead. The entry
point is a new advanced sheet (`MdMoreSheet`), since the Markdown reader's only
menu today is a dropdown with typography, search and auto-scroll.

**Position type.** `MdAnchor` is the chapter id plus the block anchor the reader
already reports (`b:<block>:<offset>`), which is enough for "the passage being
read" and needs no new bookkeeping.

## Scope

| Phase | Files | Work |
|---|---|---|
| 1 — explain | `ui/markdown/MdReaderScreen.kt`, `companion/MdExplain.kt`, `companion/MdExplainPrompt.kt`, `ui/markdown/MdExplainSheet.kt`, `ui/markdown/MdReaderActivity.kt`, `res/values*/strings.xml` (3 labels × 9 locales) | The conversation, the three buttons, the label |
| 2 — translate | none | The boundary only |
| 3 — companion | `companion/MarkdownCatalog.kt` (new), `companion/CodexViewModel.kt`, `ui/markdown/MdMoreSheet.kt` (new), `ui/markdown/MdReaderActivity.kt` | The adapter, the injected catalog, the sheet and its row |

Not in any phase: read-aloud, whole-book translation, a current-paragraph hook
for explain (explain is entered from a selection), and a cache for explanations.

## Consequences

The second question about the same passage costs one turn, not a whole request.
A reader who asks about the same term in two books pays twice: nothing is
cached, and caching an explanation by (book, chapter, text, detail) is a
separate decision.

The sheet grows a footer, so a long answer scrolls further before the reader
reaches the buttons. That is the trade for keeping the buttons where the thumb
already is.

The companion's cost is one adapter plus a sheet. Its AI, storage and recap
scheduling come for free, because the EPUB side was written against an interface
rather than against Readium.

## Tests

`MdExplainPromptTest` gains: a follow-up turn carries the previous answer and
not the document; plainer and shorter are replace, example is append; the
conversation cap drops the oldest turn first.

The companion's adapter is tested where `PublicationCatalog` is: a catalog over
a fixed chapter list answers `scopeOf`, `passagesBefore` and `passagesOf` for
first, middle and last chapters, and a book with one chapter is not a special
case.

The device check is the one the plan is for: select a term, explain, tap all
three buttons, confirm the answer changes without a second document upload.
