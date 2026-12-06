package io.github.nanomuse.models

import android.content.Context
import com.openminis.app.MinisApp
import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.LLMError
import com.openminis.app.data.model.LLMMessage
import com.openminis.app.data.model.LLMModel
import com.openminis.app.data.model.LLMResponse
import com.openminis.app.data.model.LLMStreamChunk
import com.openminis.app.data.model.ProviderCredential
import com.openminis.app.data.model.ProviderInstance
import com.openminis.app.data.model.ThinkingLevel
import com.openminis.app.logging.AppLogger
import com.openminis.app.provider.LLMProvider
import com.openminis.app.provider.ProviderFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Transparent [LLMProvider] wrapper that provides:
 * 1. Multi-key concurrent distribution (N simultaneous chats use N distinct keys via [ApiKeyPool]).
 * 2. Automatic intra-provider key failover when a key is busy (429), failing (5xx), or invalid (401/403).
 * 3. Optional automatic cross-provider failover (when enabled in Settings) if every key of the
 *    default/selected provider fails.
 */
class ResilientProviderWrapper(
    private val context: Context,
    private val primaryInstance: ProviderInstance,
    private val primaryApiKey: String,
    initialModel: LLMModel,
    private val primaryFallbackInner: LLMProvider,
) : LLMProvider {

    companion object {
        private const val TAG = "ResilientProvider"

        fun wrap(
            context: Context?,
            instance: ProviderInstance,
            apiKey: String,
            model: LLMModel,
            inner: LLMProvider,
        ): LLMProvider {
            if (context == null) return inner
            return ResilientProviderWrapper(context.applicationContext, instance, apiKey, model, inner)
        }
    }

    override val name: String get() = primaryFallbackInner.name

    override var model: LLMModel = initialModel
        set(value) {
            field = value
            primaryFallbackInner.model = value
        }

    override val defaultMaxOutputTokens: Int get() = primaryFallbackInner.defaultMaxOutputTokens
    override val streamTextIsMonolithic: Boolean get() = primaryFallbackInner.streamTextIsMonolithic

    private fun isAuthError(e: Throwable): Boolean =
        e is LLMError.InvalidApiKey ||
            (e.message?.contains("401") == true) ||
            (e.message?.contains("403") == true) ||
            (e.message?.contains("invalid_api_key", ignoreCase = true) == true)

    private fun isRateLimitError(e: Throwable): Boolean =
        e is LLMError.RateLimited ||
            (e.message?.contains("429") == true) ||
            (e.message?.contains("rate limit", ignoreCase = true) == true) ||
            (e.message?.contains("quota", ignoreCase = true) == true)

    private fun buildCandidateProviders(): List<Pair<ProviderInstance, LLMModel>> {
        val list = mutableListOf(primaryInstance to model)
        if (!ApiKeyPool.isAutoProviderFailoverEnabled(context)) return list

        val repo = (context.applicationContext as? MinisApp)?.providerRepositoryOrNull ?: return list
        val cfg = repo.config.value
        val seenIds = mutableSetOf(primaryInstance.id)

        // Add other enabled providers that have at least one usable key
        for (group in cfg.modelGroups) {
            for (entry in group.models) {
                val inst = cfg.instances.firstOrNull { it.id == entry.providerInstanceId } ?: continue
                if (!inst.isEnabled || inst.id in seenIds || !inst.providerType.isUsable) continue
                val key = repo.usableApiKey(inst).orEmpty()
                if (key.isNotEmpty() || ApiKeyPool.getKeys(context, inst.id).isNotEmpty()) {
                    seenIds.add(inst.id)
                    list.add(inst to entry.model)
                }
            }
        }
        for (inst in cfg.instances) {
            if (!inst.isEnabled || inst.id in seenIds || !inst.providerType.isUsable) continue
            val key = repo.usableApiKey(inst).orEmpty()
            if (key.isEmpty() && ApiKeyPool.getKeys(context, inst.id).isEmpty()) continue
            val fallbackModel = inst.providerType.builtInModels.firstOrNull() ?: continue
            seenIds.add(inst.id)
            list.add(inst to fallbackModel)
        }
        return list
    }

    private fun primaryKeyFor(inst: ProviderInstance): String {
        if (inst.id == primaryInstance.id) return primaryApiKey
        val repo = (context.applicationContext as? MinisApp)?.providerRepositoryOrNull ?: return ""
        return repo.usableApiKey(inst).orEmpty()
    }

    override suspend fun sendMessageClamped(
        messages: List<LLMMessage>,
        systemPrompt: String?,
        maxTokens: Int,
        temperature: Double?,
        imageParts: List<LLMMessage.ImagePart>,
        tools: List<AgentToolDefinition>,
        thinkingLevel: ThinkingLevel,
    ): LLMResponse {
        val candidates = buildCandidateProviders()
        var lastError: Throwable? = null

        for ((inst, targetModel) in candidates) {
            val baseKey = primaryKeyFor(inst)
            val isOAuth = inst.credentialType == ProviderCredential.oauth
            if (isOAuth) {
                try {
                    val delegate = if (inst.id == primaryInstance.id) primaryFallbackInner
                    else ProviderFactory.createDirect(inst, baseKey, targetModel, context)
                    return delegate.sendMessageClamped(messages, systemPrompt, maxTokens, temperature, imageParts, tools, thinkingLevel)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    lastError = e
                    AppLogger.warning(TAG, "OAuth provider ${inst.name} failed: ${e.message}")
                    continue
                }
            }

            val triedKeys = mutableSetOf<String>()
            while (true) {
                val key = ApiKeyPool.acquireKey(context, inst.id, baseKey, triedKeys) ?: break
                triedKeys.add(key)
                try {
                    val delegate = ProviderFactory.createDirect(inst, key, targetModel, context)
                    val res = delegate.sendMessageClamped(
                        messages, systemPrompt, maxTokens, temperature, imageParts, tools, thinkingLevel,
                    )
                    ApiKeyPool.markKeyHealthy(inst.id, key)
                    return res
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    lastError = e
                    ApiKeyPool.markKeyError(inst.id, key, isAuthError(e), isRateLimitError(e))
                    AppLogger.warning(TAG, "Key ${ApiKeyPool.maskKey(key)} on ${inst.name} failed (${e.message}); trying next key/provider")
                } finally {
                    ApiKeyPool.releaseKey(inst.id, key)
                }
            }
        }
        throw lastError ?: LLMError.InvalidApiKey()
    }

    override fun streamMessageClamped(
        messages: List<LLMMessage>,
        systemPrompt: String?,
        maxTokens: Int,
        temperature: Double?,
        imageParts: List<LLMMessage.ImagePart>,
        tools: List<AgentToolDefinition>,
        thinkingLevel: ThinkingLevel,
    ): Flow<LLMStreamChunk> = flow {
        val candidates = buildCandidateProviders()
        var lastError: Throwable? = null

        for ((inst, targetModel) in candidates) {
            val baseKey = primaryKeyFor(inst)
            val isOAuth = inst.credentialType == ProviderCredential.oauth
            if (isOAuth) {
                var emittedAny = false
                try {
                    val delegate = if (inst.id == primaryInstance.id) primaryFallbackInner
                    else ProviderFactory.createDirect(inst, baseKey, targetModel, context)
                    delegate.streamMessageClamped(messages, systemPrompt, maxTokens, temperature, imageParts, tools, thinkingLevel)
                        .collect { chunk ->
                            emittedAny = true
                            emit(chunk)
                        }
                    return@flow
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    if (emittedAny) throw e
                    lastError = e
                    AppLogger.warning(TAG, "OAuth stream ${inst.name} failed before first chunk: ${e.message}")
                    continue
                }
            }

            val triedKeys = mutableSetOf<String>()
            while (true) {
                val key = ApiKeyPool.acquireKey(context, inst.id, baseKey, triedKeys) ?: break
                triedKeys.add(key)
                var emittedAny = false
                try {
                    val delegate = ProviderFactory.createDirect(inst, key, targetModel, context)
                    delegate.streamMessageClamped(
                        messages, systemPrompt, maxTokens, temperature, imageParts, tools, thinkingLevel,
                    ).collect { chunk ->
                        emittedAny = true
                        emit(chunk)
                    }
                    ApiKeyPool.markKeyHealthy(inst.id, key)
                    return@flow
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    ApiKeyPool.markKeyError(inst.id, key, isAuthError(e), isRateLimitError(e))
                    if (emittedAny) {
                        // Stream already yielded partial content to user; propagate rather than corrupting output
                        throw e
                    }
                    lastError = e
                    AppLogger.warning(TAG, "Stream key ${ApiKeyPool.maskKey(key)} on ${inst.name} failed (${e.message}); failing over")
                } finally {
                    ApiKeyPool.releaseKey(inst.id, key)
                }
            }
        }
        throw lastError ?: LLMError.InvalidApiKey()
    }
}
