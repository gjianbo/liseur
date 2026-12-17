package com.chmouel.liseur.tts

import java.util.Base64
import okhttp3.HttpUrl
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Xiaomi's MiMo speech, which the reader picks as the Xiaomi server: the
 * one place its address, models, voices and wording live, so read aloud
 * needs nothing but a key pasted on the Services page.
 *
 * Xiaomi is OpenAI-compatible for chat and not for speech: it serves no
 * `audio/speech`. A sentence is spoken by a chat completion whose answer
 * carries the audio: the style asked for in the user turn, the words to
 * say in the assistant turn, `audio.format` and `audio.voice` beside
 * them, and a base64 WAV under `choices[0].message.audio.data`. The same
 * shape serves its voice design and voice clone models. It is read by its
 * host, as Gradium is, so an address of the reader's own keeps working.
 *
 * The TTS models are free for a limited time, so nothing here is assumed
 * to stay: the address and the model are both editable in the settings.
 */
object XiaomiTts {
    /** The address the preset fills in; only the key is left to add. */
    const val BASE_URL = "https://api.xiaomimimo.com/v1"

    /** Where a key is made. */
    const val KEY_URL = "https://mimo.mi.com/platform/console/api-keys"

    /** The hosts whose API answers this way: the pay-as-you-go API, the token plan's, and the batch API's. */
    val HOSTS = listOf("api.xiaomimimo.com", "token-plan-cn.xiaomimimo.com", "batch-api-cn.xiaomimimo.com")

    /** The model read aloud speaks with; the other two describe or clone a voice from an audio sample. */
    const val MODEL = "mimo-v2.5-tts"

    /** Speaks in a timbre described in words, in the user turn rather than in `audio.voice`. */
    const val DESIGN_MODEL = "mimo-v2.5-tts-voicedesign"

    /** Speaks in a timbre cloned from an audio sample, which `audio.voice` carries as base64. */
    const val CLONE_MODEL = "mimo-v2.5-tts-voiceclone"

    /** The models offered when the server lists none, the one read aloud speaks with first. */
    val MODELS = listOf(MODEL, DESIGN_MODEL, CLONE_MODEL)

    /** The voice used when the reader saved none. */
    const val DEFAULT_VOICE = "mimo_default"

    /** Its preset voices, as its documentation names them: the default, four Mandarin timbres, four English. */
    val VOICES = listOf(
        SpeechVoice(DEFAULT_VOICE, "MiMo", null),
        SpeechVoice("冰糖", "冰糖", "zh"),
        SpeechVoice("茉莉", "茉莉", "zh"),
        SpeechVoice("苏打", "苏打", "zh"),
        SpeechVoice("白桦", "白桦", "zh"),
        SpeechVoice("Mia", "Mia", "en"),
        SpeechVoice("Chloe", "Chloe", "en"),
        SpeechVoice("Milo", "Milo", "en"),
        SpeechVoice("Dean", "Dean", "en"),
    )

    /**
     * What the user turn asks of the voice when the reader has no style of
     * their own: a book read out as it is written, without a greeting, a
     * summary or a comment of its own.
     */
    const val STYLE = "自然、平稳地朗读下面的内容，不要寒暄、不要复述指令、不要补充或省略。"

    /** The audio format asked for: a WAV header says the rate, so it is converted from whatever Xiaomi answers. */
    const val FORMAT = "wav"

    private const val MIN_CALL_TIMEOUT_MS = 15_000L
    private const val MAX_CALL_TIMEOUT_MS = 45_000L
    private const val BASE_CALL_TIMEOUT_MS = 10_000L
    private const val CALL_TIMEOUT_PER_CHAR_MS = 60L

    internal fun callTimeoutMillis(textLength: Int): Long =
        (BASE_CALL_TIMEOUT_MS + textLength * CALL_TIMEOUT_PER_CHAR_MS)
            .coerceIn(MIN_CALL_TIMEOUT_MS, MAX_CALL_TIMEOUT_MS)

    fun isXiaomi(base: HttpUrl): Boolean = base.scheme == "https" && HOSTS.any { base.host.equals(it, ignoreCase = true) }

    /** Its models as the reader offers them, every one of which speaks. */
    fun models(): List<SpeechModel> = MODELS.map { SpeechModel(it, speech = true) }

    /** Where a sentence is asked for: the chat route under the address's own API root. */
    fun chatUrl(base: HttpUrl): HttpUrl = base.newBuilder().addPathSegments(CHAT).build()

    /**
     * A sentence to speak: the style in the user turn, [text] in the
     * assistant turn, [voice] and the format in `audio`. A blank model or
     * voice is the default, so a server saved with only a key still reads.
     */
    fun body(text: String, voice: String?, model: String?, style: String = STYLE): JSONObject = JSONObject()
        .put("model", model?.takeIf { it.isNotBlank() } ?: MODEL)
        .put(
            "messages",
            JSONArray()
                .put(turn(USER, style.takeIf { it.isNotBlank() } ?: STYLE))
                .put(turn(ASSISTANT, text)),
        )
        .put(
            "audio",
            JSONObject()
                .put("format", FORMAT)
                .put("voice", voice?.takeIf { it.isNotBlank() } ?: DEFAULT_VOICE),
        )

    private fun turn(role: String, content: String): JSONObject = JSONObject()
        .put("role", role)
        .put("content", content)

    /**
     * The WAV in an answer, base64 under `choices[0].message.audio.data`.
     * Throws [SpeechError.InvalidResponse] when the answer holds none, as
     * a text-only model's does, or when it does not decode.
     */
    fun audio(envelope: String): ByteArray {
        val reply = try {
            JSONObject(envelope.trimStart())
        } catch (_: JSONException) {
            throw SpeechError.InvalidResponse("no answer")
        }
        val message = reply.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
        val data = message?.optJSONObject("audio")?.opt("data") as? String
            ?: throw SpeechError.InvalidResponse("no audio")
        val audio = try {
            Base64.getDecoder().decode(data)
        } catch (_: IllegalArgumentException) {
            throw SpeechError.InvalidResponse("bad audio encoding")
        }
        if (audio.isEmpty()) throw SpeechError.InvalidResponse("empty audio")
        return audio
    }

    private const val CHAT = "chat/completions"
    private const val USER = "user"
    private const val ASSISTANT = "assistant"
}
