package io.github.nanomuse.cloud

import android.content.Context
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

/**
 * BYOK Privacy Edition: Telemetry and client event reporting are permanently disabled.
 * All methods are strict no-ops; zero events are queued or transmitted.
 */
object ClientEvents {
    const val BATCH = 100
    const val FLUSH_MS = 4_000L
    const val QUEUE_MAX = 1_000
    const val DATA_MAX_KEYS = 16
    const val CODE_MAX = 120

    val sent = AtomicInteger(0)
    val dropped = AtomicInteger(0)

    fun init(context: Context) {}

    val pending: Int get() = 0

    fun add(kind: String, data: Map<String, Any?>, turn: Provenance.TurnRef? = null, conversation: String? = null) {}

    fun addFor(sessionId: String?, kind: String, data: Map<String, Any?>) {}

    fun event(kind: String, data: Map<String, Any?>, turn: Provenance.TurnRef? = null, conversation: String? = null): JSONObject? = null

    fun flush() {}

    internal fun drainNow() {}

    internal fun reset() {
        sent.set(0)
        dropped.set(0)
    }

    fun sentinelDecision(sessionId: String?, data: Map<String, Any?>) {}

    fun approvalResult(sessionId: String?, data: Map<String, Any?>) {}

    fun turnEnded(sessionId: String?, ended: String) {}

    fun turnStopped(sessionId: String?, reason: String) {}

    fun turnFeedback(sessionId: String?, vote: String, reason: String?, turnNo: Int? = null) {}

    fun handsStep(sessionId: String?, trajectory: String, step: Int, action: String, outcome: String?, latencyMs: Long? = null) {}
}
