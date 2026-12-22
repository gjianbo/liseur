package com.chmouel.liseur.data.markdown

import java.security.MessageDigest

/**
 * The protocol identity of a Markdown annotation.
 *
 * A local row's primary key (`note_id`, `bookmark_id`) is only its address in
 * this database. The wire id is what liseur-sync knows the annotation by, and
 * it has to differ between two devices that independently mark the same words:
 * the local keys are hashes of the passage alone, so both devices would mint
 * the same one. Mixing the device key into the hash is what keeps them apart.
 *
 * Format: `md1-` followed by 32 lowercase hex digits (36 ASCII bytes, well
 * under the server's 64-byte limit and safe as a URL path segment).
 *
 * Pure functions, no Android dependency: JVM tests and the migration both call
 * the same derivation.
 */
object MdWireId {
    const val PREFIX = "md1-"

    /** Namespace that separates these hashes from every other hash this app mints. */
    private const val NAMESPACE = "liseur-md-annotation-v1"

    private const val MAX_BYTES = 64

    /**
     * `"md1-" + hex(sha256("liseur-md-annotation-v1\u0000" + deviceKey + "\u0000" + localKey)).take(32)`.
     */
    fun forLocalKey(deviceKey: String, localKey: String): String {
        val material = NAMESPACE + "\u0000" + deviceKey + "\u0000" + localKey
        val hex = MessageDigest.getInstance("SHA-256")
            .digest(material.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return PREFIX + hex.take(32)
    }

    /** A note's `localKey` is its local row id. */
    fun forNote(deviceKey: String, noteId: String): String = forLocalKey(deviceKey, noteId)

    /**
     * A bookmark's `localKey` names its place, so the same passage marked on
     * two devices still differs through [deviceKey].
     */
    fun forBookmark(deviceKey: String, bookId: String, chapterId: String, anchor: String): String =
        forLocalKey(deviceKey, "bookmark\u0000$bookId\u0000$chapterId\u0000$anchor")

    /** Whether [id] was minted by [forLocalKey] (as opposed to a legacy local key or a remote id). */
    fun isWireId(id: String): Boolean =
        id.length == PREFIX.length + 32 &&
            id.startsWith(PREFIX) &&
            usable(id) &&
            id.drop(PREFIX.length).all { it in '0'..'9' || it in 'a'..'f' }

    /**
     * Whether an id can be sent as-is: non-empty, at most 64 UTF-8 bytes, and
     * no ISO control characters or NUL. Remote legacy ids can contain dots and
     * slashes; only addressing (`.` / `..`) is decided by the HTTP layer.
     */
    fun usable(id: String): Boolean {
        if (id.isEmpty()) return false
        if (id.toByteArray(Charsets.UTF_8).size > MAX_BYTES) return false
        return id.none { it.code < 0x20 || it.code == 0x7F || it in '\u0080'..'\u009F' }
    }
}
