# 95. A settings backup carries every catalog, and only the passwords it may

Status: accepted

A shelf is the library's automatic connection plus every catalog the reader
added beside it — shares on a NAS, an OPDS feed, a second Komga. The archive
carried the first and nothing else: restoring on a new phone brought back the
main library and left the added catalogs to be typed in again, from addresses
nobody remembers. This puts them all in the archive, with their credentials
when the archive has a password and without when it does not.

## Context

`remote_server` holds every connection: `id = 1` is the automatic source the
library reads, `id > 1` are browse-only catalogs. `ConnectionBackupRepository`
exported exactly one of them — `accounts.current()`, the row at `id = 1` — inside
`connections.enc.json`, a payload that only exists when the reader sets a
password on the export. Two consequences followed. A reader who left «Include
accounts and passwords» unticked restored a device with no library links at all.
A reader who ticked it restored the main connection and lost the rest.

An id is not decoration. A book taken from a catalog carries `browse:<id>:…` in
`books.url`, and `books.browse_server_id` names the same row, so a catalog that
came back under a different id would orphan every book it lent the shelf.
`nextBrowseId()` already accounts for ids that books still spell.

Credentials split along a line the reader can act on:

| Kind | What it keeps | In an archive |
|---|---|---|
| calibre-web, WebDAV, Custom | username and password | password, encrypted payload only |
| Komga | API key | key, encrypted payload only |
| liseur-sync | a device token minted for this phone | never |
| BookOrbit | access and refresh tokens | unchanged from before |

liseur-sync keeps no password: the one the reader types at pairing is traded
for a device token and never stored (`ServerKind.signsWithStoredPassword` is
false for it). Carrying that token would make two phones one device in the
server's append-only log, and revoking it on either would break both, so the
restored device pairs again — `liseurSyncNeedsPairing`, as before.

## Decision

Two shapes travel, because the archive has an optional password and the
addresses are worth having either way.

**With a password**, `connections.enc.json` gains a `catalogs` array: one entry
per browse-only catalog, holding the row id and the same account object the
automatic connection already uses, credentials included. `catalogsSkipped`
counts the ones a Keystore could not open — their credential is left out rather
than failing the whole export, which with several catalogs would cost the reader
every other setting too.

Reading a payload that an older build wrote is part of the decision, not a
detail of it: `decode()` treats a key it does not find as null — false or zero
for a capability flag — and only `kind` and `baseUrl` are required. The keys
here grew over time (the catalog label and format are new in this change), so a
strict read would turn every archive made before it into `INVALID_ARCHIVE`, and
an archive is the file a reader opens when something has already gone wrong.
A backup that a later version cannot open is worse than one with fewer fields.

**Always**, `settings.json` gains a top-level `catalogs` array with the id, the
kind, the address, the catalog address, the login name, the reader's own label
and the format they last picked — and nothing that signs in. It is a key of
`settings.json` rather than an archive entry of its own on purpose: the entry
list is versioned, so a new file would make every older build refuse the
archive, while an unknown key is ignored by every build. A restore on this
version sees the catalogs; an older one restores its settings and does without.

A restore puts catalogs back under the id they were saved with. An id already
holding another connection is left alone — replacing it would hand this device's
books to a server they never came from — with one exception: a row at that id
holding **no secret at all**, of the same kind at the same address, is replaced
by the archived catalog that has one. Without that exception a plain restore
followed by a protected one would leave the password behind for good, since both
the payload and the list skip an id already present. "Holds no secret" is read
off the credential columns rather than `credentials`, because a WebDAV row with
no password answers `Anonymous` there rather than null.

The plain list is applied after the encrypted payload, not instead of it. That
ordering is what makes one rule serve both cases: a catalog that came back with
its password is already on the shelf under its id and the list leaves it alone,
while a catalog whose credential this archive could not read — counted in
`catalogsSkipped` and therefore absent from the payload — still comes back from
the list as a share to sign into, instead of vanishing.

## Consequences

- A catalog restored from the plain list cannot reach its server until the
  reader signs in again. It answers `RemoteCredentials.Anonymous` and lists
  nothing, which is what an open share already does; no new screen was needed.
- The archive no longer depends on the password for the shape of the shelf, only
  for reaching it.
- `md_explain_answer` and the sync cursors stay out, as ADR 94 decided, and so
  does `syncCursorSeq`: a cursor is where *this* device's log stands.
- A restore still treats an archive's empty connection set as truth and replaces
  the device's account, which retires remote books that were never downloaded.
  That is the behaviour `ConnectionBackupRepositoryTest` already pins, and it is
  unchanged here.
