# 89. The Markdown explainer answers the reader's own question

Status: proposed

Amends [82. AI features in the Markdown reader](0082-markdown-ai-features.md),
which fixed three follow-ups, refused a free-text field until the conversation
existed, and left caching for later.

## Context

A technical book is read by lookup: the reader stops on a step, a term or a
code block, selects it, and wants to know what it means. Three fixed buttons
answer "in plainer words", "give an example" and "shorter", but the question a
stuck reader actually has is rarely one of those — it is "why is this here",
"how does this differ from the other one", "which file is this". The
conversation for asking it already exists (`MdExplainThread`), so the field it
needed is a two-line change to the same thread, not a new feature.

Two other things were missing for the same reader. The chapter sent as context
is 12,000 characters around the selection, so a definition three chapters
earlier is not in it and the model answers from general knowledge. And every
reopening of the same passage paid for the same answer again, because nothing
was kept.

A fourth thing was wrong: the Markdown reader's ⋮ menu carried a **Chapter
recap** row, the novel reader's summary of a chapter of prose. For a document
read by lookup it is a button nobody presses, and it is the only AI entry in
that menu. It goes.

## Decision

### A question the reader types

Under the three buttons, one line to type on. It is a turn of the same
conversation: the chapter stays where the first answer left it and is never
resent, and the answer *appends* rather than replaces, because the answer it
joins is what the reader was reading when the question came to them. The
question is shown above its answer — an answer with nothing above it reads as
if it explained the passage.

`MdExplainThread` stops speaking in `MdFollowUp` and takes the instruction as
text, so a chip and a typed question are the same thing to it. The sheet holds
one `MdAsk` for `retry`: instruction, the question to show, and whether it
replaces.

### An answer already paid for is kept

`md_explain_answer` in `mdbooks.db` (version 7), keyed by book, chapter and a
SHA-256 of the passage, the model and the answer length. It cascades with its
book like every other derived table, and is not backed up or synced.

The read happens before the request: a hit fills the panel and starts the
thread with the kept answer, so follow-ups continue from it. A miss sends the
request and saves what comes back. A different model or a different
`CompanionDetail` is a different question and misses on purpose.

Neither half of the cache may cost the reader an answer: a read that throws is
a miss, and a write that throws is dropped. Both sit in `runCatching`, because
the request is what the reader asked for and storage is only where its result
is kept.

### Earlier passages travel with the question

`MdContextIndex` reads the book once per open, off the main thread, and keeps
the passages that carry meaning on their own: each heading with the prose under
it, and each fenced code block. A question is answered beside the three
passages of *earlier* chapters that share the most words with the selection,
ranked by tf-idf with headings weighted three times, capped at three passages
and 6,000 characters.

They travel as `<related chapter="3" title="…">` blocks before the document, and
the system prompt says what they are: data, to be used when the selection
depends on them, with the chapter named when they are. Languages written
without spaces are matched by character pairs, so a Chinese heading finds a
Chinese sentence.

### The chapter recap row leaves the menu

`MdMoreSheet` loses the row and `MdReaderScreen` loses `onOpenRecap`.
`MdRecap`, `MdRecapSheet`, `MdRecapPrompt` and their test are deleted, with the
`md_recap_action` and `md_more_recap_detail` strings in all nine locales.

## Consequences

The window a question may fill grows from 12,000 to 18,000 characters: the
chapter, up to three earlier passages, and the selection. That is the price of
answering a question the chapter cannot.

Indexing costs one pass over the book's text when a Markdown book opens. A
technical book is megabytes of source; it runs on `Dispatchers.Default` and the
index is dropped when the reader leaves the book.

A kept answer is given to the reader as it was written. If the book changed
under it, the answer is about text that is no longer there — accepted, because
the passage is part of the key and a changed passage misses.

## Tests

`MdExplainPromptTest` gains: earlier passages are labelled with their chapter,
come before the document, and a hostile title cannot close a frame.

`MdExplainThreadTest` gains: a typed question is the next turn, and two typed
questions travel with their answers in order.

`MdContextIndexTest` (new) pins the index: a term defined chapters earlier comes
back, the chapter being read does not, a code block is a passage of its own,
what nothing matches sends nothing, the answer is bounded by count and length,
passages come back in reading order, and a book written without spaces is still
searchable.

`MdExplainCacheKeyTest` (new) pins the key: the same question on the same model
is the same key, and another passage, model, length or set of earlier passages
is another question. `MdExplainAnswersTest` (new) pins what the cache forgets:
an answer past 90 days, and answers past a book's newest 200.

`MdDatabaseMigrationTest` gains: the answer cache arrives empty at version 7 and
leaves the library alone.

`MdForgetBooksTest` gains: a removed book takes its saved explanations with it,
which is what proves the cascade is enforced rather than assumed.

The device check: select a term, ask a question of your own, tap a chip, close
the sheet and reopen the same passage — the answer returns without a request —
then ask about something the chapter does not define and read an answer that
names the earlier chapter.

## Review

What a second pass over the sheet changed, all of it about the moment between
asking and reading:

- The question is drawn the instant it is sent, before the first token arrives,
  so an empty streaming block no longer hides what was just asked.
- The chips and the field keep their place while an answer streams and are
  merely disabled: removing them moved the sheet under the reader's thumb and
  closed the keyboard mid-thought.
- The sheet scrolls to a newly appended answer, which otherwise lands below the
  fold and reads as a tap that did nothing. `imePadding` keeps the keyboard off
  the field.

## Device check

Emulator (liseur_phone_api36), `hack/ai-stub --port 8790`, a three-chapter book:

- Selected `harness gives up on the call` in chapter 3 and tapped the companion
  icon: the sheet opened with the answer, the three chips and the ask field.
- Typed a question: it appeared above its answer at once, the chips and the
  field stayed in place but greyed, and the follow-up request was
  `system, user(document), assistant, user(question)` — the chapter was not
  sent again.
- Closing the sheet and selecting the same words again showed the answer with
  no request: the request count stayed put.
- The request for that selection carried three `<related>` blocks — chapter 1's
  definition, chapter 2's prose and its code block — before `<document>`.
- The More sheet has no Chapter recap row.

What the device caught that the tests did not: the related labels said
`chapter="0"` and `chapter="1"` (orderSort) while the footer said "Chapter 1 of
3". Fixed to count from 1.
- The `chapter` label in a `<related>` block counts from 1, the number the footer
  shows. The index had been given `orderSort`, so the model was told "chapter
  0" for the first chapter while the reader saw "Chapter 1 of 3".

## Follow-up: the four limits closed

- The cache is no longer unbounded: an answer older than 90 days is dropped on
  the next save, and a book keeps only its newest 200 (`MdExplainAnswers`).
- The earlier passages are part of the cache key: the same words asked before
  the index was ready and after it are two different questions, so the weaker
  answer does not stand in for the one with the context.
- The index is keyed on what it reads (order, title, markdown) rather than on
  the chapter rows: a chapter whose HTML was rendered again for the same source
  does not rebuild it.
- `MdExplainThread.MAX_TURNS` is 8, not 4: a reader who asks five questions
  about one passage still has the first exchange in the window.

