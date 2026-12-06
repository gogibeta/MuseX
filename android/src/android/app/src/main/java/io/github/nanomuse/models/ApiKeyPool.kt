package io.github.nanomuse.models

import android.content.Context
import com.openminis.app.data.model.ProviderInstance
import com.openminis.app.data.model.ProviderType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Multi-key pool per provider instance:
 * - Bulk paste parsing (newlines, commas, semicolons, spaces; deduplicated).
 * - Concurrent key validation with automatic removal of invalid keys during adding.
 * - Thread-safe least-busy + round-robin key acquisition so N concurrent chats spread
 *   across distinct keys automatically instead of bottlenecking on key #1.
 * - Automatic cooldown on 429/5xx/busy errors and instant failover to the next healthy key.
 */
object ApiKeyPool {
    private const val PREFS = "nm_key_pool"
    private const val KEY_PREFIX = "keys."
    private const val KEY_AUTO_FAILOVER = "auto_provider_failover"

    private const val RATE_LIMIT_COOLDOWN_MS = 60_000L
    private const val TRANSIENT_COOLDOWN_MS = 15_000L
    private const val INVALID_COOLDOWN_MS = 10 * 60_000L

    private val inFlight = ConcurrentHashMap<String, AtomicInteger>()
    private val cooldownUntil = ConcurrentHashMap<String, Long>()
    private val rrCursor = ConcurrentHashMap<String, AtomicInteger>()

    private val probeClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .build()

    data class KeyCheckResult(
        val key: String,
        val valid: Boolean,
        val httpStatus: Int,
        val reason: String = "",
    )

    data class BulkValidationResult(
        val validKeys: List<String>,
        val invalidKeys: List<KeyCheckResult>,
    ) {
        val totalChecked: Int get() = validKeys.size + invalidKeys.size
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ── Optional Cross-Provider Automatic Failover Toggle ──────────────────

    fun isAutoProviderFailoverEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_FAILOVER, true)

    fun setAutoProviderFailoverEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_FAILOVER, enabled).apply()
    }

    // ── Bulk Paste Parsing & Persistence ───────────────────────────────────

    /** Splits pasted text on newlines, commas, semicolons, or whitespace and deduplicates. */
    fun parseBulkKeys(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        val seen = LinkedHashSet<String>()
        raw.split(Regex("[\\r\\n,;\\s]+")).forEach { token ->
            val cleaned = token.trim().trim('"', '\'')
            if (cleaned.length >= 6) {
                seen.add(cleaned)
            }
        }
        return seen.toList()
    }

    /** Returns all stored keys for [instanceId], merging [primaryKey] first if present. */
    fun getKeys(context: Context, instanceId: String, primaryKey: String = ""): List<String> {
        val result = LinkedHashSet<String>()
        val raw = prefs(context).getString(KEY_PREFIX + instanceId, null)
        if (!raw.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val k = arr.optString(i).trim()
                    if (k.isNotEmpty()) result.add(k)
                }
            }
        }
        val primary = primaryKey.trim()
        if (primary.isNotEmpty() && primary !in result) {
            return listOf(primary) + result.toList()
        }
        return result.toList()
    }

    fun setKeys(context: Context, instanceId: String, keys: List<String>) {
        val deduped = keys.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val arr = JSONArray()
        deduped.forEach { arr.put(it) }
        prefs(context).edit().putString(KEY_PREFIX + instanceId, arr.toString()).apply()
    }

    fun addKeys(context: Context, instanceId: String, newKeys: List<String>, existingPrimary: String = ""): List<String> {
        val merged = (getKeys(context, instanceId, existingPrimary) + newKeys)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        setKeys(context, instanceId, merged)
        return merged
    }

    fun removeKey(context: Context, instanceId: String, keyToRemove: String): List<String> {
        val remaining = getKeys(context, instanceId).filterNot { it == keyToRemove }
        setKeys(context, instanceId, remaining)
        return remaining
    }

    fun clearKeys(context: Context, instanceId: String) {
        prefs(context).edit().remove(KEY_PREFIX + instanceId).apply()
    }

    fun maskKey(key: String): String {
        val k = key.trim()
        if (k.length <= 10) return "••••" + k.takeLast(minOf(4, k.length))
        return k.take(6) + "…" + k.takeLast(4)
    }

    // ── Concurrent Least-Busy + Round-Robin Scheduler ──────────────────────

    private fun slotKey(instanceId: String, apiKey: String): String = "$instanceId::${apiKey.hashCode()}"

    /**
     * Picks the best key for a new request on [instanceId], skipping [exclude].
     * Prefers healthy keys (not in cooldown) with the lowest current in-flight count,
     * rotating via an atomic round-robin cursor so N simultaneous chats use N distinct keys.
     */
    fun acquireKey(
        context: Context,
        instanceId: String,
        primaryKey: String,
        exclude: Set<String> = emptySet(),
    ): String? {
        val all = getKeys(context, instanceId, primaryKey).filterNot { it in exclude }
        if (all.isEmpty()) return null
        val now = System.currentTimeMillis()
        val healthy = all.filter { (cooldownUntil[slotKey(instanceId, it)] ?: 0L) <= now }
        val candidates = if (healthy.isNotEmpty()) healthy else all

        val cursor = rrCursor.computeIfAbsent(instanceId) { AtomicInteger(0) }
        val startIdx = Math.floorMod(cursor.getAndIncrement(), candidates.size)
        val rotated = (0 until candidates.size).map { i -> candidates[(startIdx + i) % candidates.size] }

        // Choose least-busy key among rotated candidates so concurrent chats spread across keys
        val chosen = rotated.minByOrNull { key ->
            inFlight.computeIfAbsent(slotKey(instanceId, key)) { AtomicInteger(0) }.get()
        } ?: candidates.first()

        inFlight.computeIfAbsent(slotKey(instanceId, chosen)) { AtomicInteger(0) }.incrementAndGet()
        return chosen
    }

    fun releaseKey(instanceId: String, apiKey: String) {
        val counter = inFlight[slotKey(instanceId, apiKey)] ?: return
        counter.updateAndGet { cur -> (cur - 1).coerceAtLeast(0) }
    }

    fun markKeyError(instanceId: String, apiKey: String, isAuthError: Boolean, isRateLimit: Boolean) {
        val duration = when {
            isAuthError -> INVALID_COOLDOWN_MS
            isRateLimit -> RATE_LIMIT_COOLDOWN_MS
            else -> TRANSIENT_COOLDOWN_MS
        }
        cooldownUntil[slotKey(instanceId, apiKey)] = System.currentTimeMillis() + duration
    }

    fun markKeyHealthy(instanceId: String, apiKey: String) {
        cooldownUntil.remove(slotKey(instanceId, apiKey))
    }

    // ── Automatic Validation & Removal of Invalid Keys During Adding ───────

    /**
     * Concurrently validates a list of candidate API keys against the provider's lightweight
     * models endpoint and automatically separates valid keys from invalid ones.
     */
    suspend fun validateAndFilterKeys(
        providerType: ProviderType,
        customBaseUrl: String?,
        candidateKeys: List<String>,
        concurrency: Int = 8,
    ): BulkValidationResult = coroutineScope {
        val semaphore = Semaphore(concurrency)
        val checks = candidateKeys.distinct().map { key ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    probeSingleKey(providerType, customBaseUrl, key)
                }
            }
        }.awaitAll()

        val valid = checks.filter { it.valid }.map { it.key }
        val invalid = checks.filterNot { it.valid }
        BulkValidationResult(validKeys = valid, invalidKeys = invalid)
    }

    private suspend fun probeSingleKey(
        providerType: ProviderType,
        customBaseUrl: String?,
        apiKey: String,
    ): KeyCheckResult = withContext(Dispatchers.IO) {
        val trimmedBase = customBaseUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
        val reqBuilder = Request.Builder().get()

        when (providerType) {
            ProviderType.anthropic -> {
                val base = trimmedBase ?: "https://api.anthropic.com"
                val url = if (base.endsWith("/v1")) "$base/models" else "$base/v1/models"
                reqBuilder.url(url)
                    .header("x-api-key", apiKey)
                    .header("anthropic-version", "2023-06-01")
            }
            ProviderType.gemini -> {
                val base = trimmedBase ?: "https://generativelanguage.googleapis.com/v1beta"
                val url = "$base/models?key=$apiKey"
                reqBuilder.url(url)
            }
            ProviderType.openRouter -> {
                val base = trimmedBase ?: "https://openrouter.ai/api/v1"
                reqBuilder.url("$base/auth/key")
                    .header("Authorization", "Bearer $apiKey")
            }
            ProviderType.xAI -> {
                val base = trimmedBase ?: "https://api.x.ai/v1"
                val url = if (base.endsWith("/v1")) "$base/models" else "$base/v1/models"
                reqBuilder.url(url)
                    .header("Authorization", "Bearer $apiKey")
            }
            else -> {
                val base = trimmedBase ?: "https://api.openai.com/v1"
                val url = if (base.endsWith("/v1") || base.contains("/v1/")) "$base/models" else "$base/v1/models"
                reqBuilder.url(url)
                    .header("Authorization", "Bearer $apiKey")
            }
        }

        try {
            probeClient.newCall(reqBuilder.build()).execute().use { resp ->
                val code = resp.code
                // 200-299 = valid; 429 = rate-limited (key itself is valid!); 401/403/400 = invalid
                val isValid = code in 200..299 || code == 429
                val reason = when {
                    code in 200..299 -> "OK"
                    code == 429 -> "Valid (rate-limited)"
                    code == 401 -> "Unauthorized (invalid key)"
                    code == 403 -> "Forbidden (invalid or disabled key)"
                    else -> "HTTP $code"
                }
                KeyCheckResult(key = apiKey, valid = isValid, httpStatus = code, reason = reason)
            }
        } catch (e: Exception) {
            KeyCheckResult(
                key = apiKey,
                valid = false,
                httpStatus = 0,
                reason = e.message ?: "Network error",
            )
        }
    }

    /** Convenience helper for validating keys against an existing [ProviderInstance]. */
    suspend fun validateForInstance(instance: ProviderInstance, rawBulkText: String): BulkValidationResult {
        val parsed = parseBulkKeys(rawBulkText)
        if (parsed.isEmpty()) return BulkValidationResult(emptyList(), emptyList())
        return validateAndFilterKeys(instance.providerType, instance.effectiveBaseURL ?: instance.customBaseURL, parsed)
    }
}
