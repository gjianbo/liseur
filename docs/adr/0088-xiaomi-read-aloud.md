# 88. Xiaomi MiMo is a speech server, with its own protocol

Status: accepted

## Context

Xiaomi opened its MiMo TTS models (free for a limited time) at
`https://api.xiaomimimo.com/v1`, and they are OpenAI-compatible for chat
but not for speech: there is no `audio/speech`. A sentence is spoken by a
chat completion whose answer carries the audio, base64 WAV under
`choices[0].message.audio.data`, with the style asked for in the user turn
and the words to say in the assistant turn. It lists no `audio/voices`, and
the key goes in an `api-key` header (OpenAI's `Authorization` is taken too).

A reader who points the speech server at that address today gets a 404: the
shared client only knows `audio/speech`, which is why read aloud "does not
support it".

## Decision

Xiaomi is one more entry on the speech server's address field, spoken to its
own way when the host is one of its three, exactly as Gradium is
(`docs/adr/0062-gradium-through-the-speech-server.md`).

- Everything that is Xiaomi's alone lives in `XiaomiTts`: the address, the
  key page, its hosts, the three models, the nine preset voices with the
  language each speaks, the style instruction, and the two pure pieces the
  client cannot share with an OpenAI-style server, the request body and the
  answer's audio. `OpenAiTtsClient` branches on the host there and nowhere
  else; `OpenAiSpeechService`, `ServerConnections` and the screens do not
  branch at all.
- Speech is one `chat/completions` request per sentence, with
  `audio.format` `wav`, decoded by the shared `WavPcm` whatever rate it
  answers, so the 24 kHz PCM every service hands the engine is unchanged.
  There is no MP3 fallback: the answer is read, not asked twice.
- Its models and voices are constants, offered when the server lists none,
  and the voice list is never requested. A server therefore needs only its
  key: a blank model or voice is `mimo-v2.5-tts` / `mimo_default`, and the
  provider counts as configured on its address, not on a saved model and
  voice.
- MiMo synthesis has a 15–45 second whole-call timeout, scaled by input
  length. A stalled call releases the serial synthesis slot and reports a
  network error to the existing retry policy (ADR 0054). Model-list calls
  and other speech providers retain their own timeouts.
- 401/403 is a refused key, 429 a rate limit, a body naming the voice a
  missing voice; a 404 on the model list is a server that answered, so the
  key check still passes there.

## Consequences

- Keys, the server list, backup, per-origin generations, "Test connection",
  voice preferences and the player work with no new code.
- The models are free for a limited time. The address and the model stay
  editable, so the day it is billed a reader edits the model or switches
  servers; nothing else in read aloud assumes them.
- Xiaomi's rate limit is 100 requests a minute, and read aloud asks per
  sentence with a read-ahead. A fast reader on a dense page can reach it;
  the retry in `docs/adr/0054` covers the pause, not a saved allowance.
- A Xiaomi server also appears in the translation and companion server
  pickers, where it fails like a Gradium server does.
- The emulator stub does not answer Xiaomi's route: hearing a sentence
  takes a real key, as Gradium does.
