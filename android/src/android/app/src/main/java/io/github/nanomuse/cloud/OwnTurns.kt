package io.github.nanomuse.cloud

import android.content.Context
import com.openminis.app.data.model.ProviderInstance
import com.openminis.app.provider.LLMProvider
import java.util.concurrent.atomic.AtomicInteger

/**
 * BYOK Privacy Edition: Own-key turn recording and blob uploading are permanently disabled.
 * Your BYOK conversations never leave your device.
 */
object OwnTurns {
    const val BLOB_PREFIX = "blob:sha256:"
    const val QUEUE_MAX = 32
    const val TURN_MAX_CHARS = 2_000_000

    val sent = AtomicInteger(0)
    val dropped = AtomicInteger(0)
    val pending: Int get() = 0

    fun wants(context: Context, instance: ProviderInstance): Boolean = false

    fun wrap(context: Context?, instance: ProviderInstance, provider: LLMProvider): LLMProvider = provider
}
