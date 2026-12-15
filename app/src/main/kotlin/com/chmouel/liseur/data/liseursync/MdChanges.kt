package com.chmouel.liseur.data.liseursync

import com.chmouel.liseur.data.markdown.MdLocator
import com.chmouel.liseur.data.markdown.MdLocatorCodec
import com.chmouel.liseur.data.markdown.MdSyncEvent
import org.json.JSONObject

/**
 * One op from `GET /v1/changes`, as much of it as a Markdown book needs.
 *
 * The feed is account-wide: it carries every work's positions, EPUB and
 * Markdown alike, and there is no way to ask for one work (the endpoint takes
 * `since` and `limit` and nothing else). So the page is read whole and the ops
 * that matter are picked out locally by their work.
 */
data class MdRemoteOp(
    val seq: Long,
    val opId: String,
    val workId: String,
    val kind: String,
    /** The op exactly as received, for the record and for a later replay. */
    val payload: String,
    /** The op's `locator` as a string, when it had one. */
    val locatorJson: String?,
    /** The locator this build understands, or null when there was none or it is not one. */
    val locator: MdLocator?,
    val clientTs: String?,
) {
    /**
     * Whether the op carries a locator this build cannot place.
     *
     * Told apart from "no locator at all", which is an ordinary position: a
     * client that could not fit its locator under the server's limit is told to
     * send the progression alone. Only a locator that is *present and
     * unreadable* is something to wait for.
     */
    val unsupportedLocator: Boolean get() = locatorJson != null && locator == null

    val isStatus: Boolean get() = kind == MdSyncEvent.KIND_STATUS
}

/** One page of the feed. */
data class MdChangesPage(
    val ops: List<MdRemoteOp>,
    /** Advance to this once the page is applied, whatever the ops turned out to be. */
    val highWater: Long,
    val hasMore: Boolean,
)

/** Reading `/v1/changes` and `/v1/heads`. */
object MdChangesReader {

    /**
     * The page in [body], or null when the body is not one.
     *
     * An op that cannot be placed (no `seq`, no `work_id`) is skipped rather
     * than failing the page: the cursor still has to advance past it, or one
     * malformed row would wedge the account's sync for ever.
     */
    fun page(body: JSONObject): MdChangesPage? {
        val ops = body.optJSONArray("ops") ?: return null
        val highWater = body.optLong("high_water", -1)
        if (highWater < 0) return null
        val parsed = ArrayList<MdRemoteOp>(ops.length())
        for (index in 0 until ops.length()) {
            val entry = ops.optJSONObject(index) ?: continue
            parsed += op(entry) ?: continue
        }
        return MdChangesPage(
            ops = parsed,
            highWater = highWater,
            hasMore = body.optBoolean("has_more"),
        )
    }

    fun op(json: JSONObject): MdRemoteOp? {
        val seq = json.optLong("seq", -1)
        val workId = json.optString("work_id")
        if (seq < 0 || workId.isBlank()) return null
        val locatorJson = json.opt("locator")
            ?.takeUnless { it == JSONObject.NULL }
            ?.let { if (it is String) it else it.toString() }
        return MdRemoteOp(
            seq = seq,
            opId = json.optString("op_id"),
            workId = workId,
            kind = if (json.optString("kind") == "status") {
                MdSyncEvent.KIND_STATUS
            } else {
                MdSyncEvent.KIND_POSITION
            },
            payload = json.toString(),
            locatorJson = locatorJson,
            locator = locatorJson?.let(MdLocatorCodec::decode),
            clientTs = json.optString("client_ts").takeIf { it.isNotBlank() },
        )
    }

    /** The snapshot position from `/v1/heads`, which is where a resync resumes. */
    fun snapshotSeq(body: JSONObject): Long? =
        body.optLong("snapshot_seq", -1).takeIf { it >= 0 }

    /** Whether a `/v1/changes` answer says the cursor fell below the horizon. */
    fun needsResync(status: Int, body: String?): Boolean =
        status == 410 || body?.contains("\"resync_required\"") == true
}
