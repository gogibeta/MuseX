package io.github.nanomuse.decisions

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * JEV / DREX Decision Engine integration (ported from Rakazo's `http-decisions.ts`).
 *
 * Users can select JEV or DREX (or Off), keep the pre-filled default base URL
 * (`https://api.typesafe.ai` for JEV, `https://console.nace.ai` for DREX) or override
 * it with any custom gateway URL (e.g., `https://100milionseek.top`), set an optional
 * API key, and fetch live models from `/v1/models`.
 */
object DecisionEngine {
    const val DEFAULT_JEV_BASE_URL = "https://api.typesafe.ai"
    const val DEFAULT_DREX_BASE_URL = "https://console.nace.ai"

    private const val PREFS = "nm_decisions"
    private const val KEY_PROVIDER = "provider"
    private const val KEY_BASE_URL_JEV = "base_url.jev"
    private const val KEY_BASE_URL_DREX = "base_url.drex"
    private const val KEY_API_KEY_JEV = "api_key.jev"
    private const val KEY_API_KEY_DREX = "api_key.drex"
    private const val KEY_MODEL_JEV = "model.jev"
    private const val KEY_MODEL_DREX = "model.drex"

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    enum class Provider(val id: String, val label: String, val defaultBaseUrl: String, val defaultModel: String) {
        OFF("off", "Off", "", ""),
        JEV("jev", "JEV (TypeSafe)", DEFAULT_JEV_BASE_URL, "jev-latest"),
        DREX("drex", "DREX (Nace)", DEFAULT_DREX_BASE_URL, "drex-latest");

        companion object {
            fun fromId(raw: String?): Provider =
                entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: OFF
        }
    }

    data class ModelInfo(val id: String, val label: String)

    val FALLBACK_JEV_MODELS = listOf(
        ModelInfo("jev-latest", "Jev Latest (auto)"),
        ModelInfo("jev-1.14.0", "Jev 1.14.0"),
        ModelInfo("jev-1.13-free", "Jev 1.13 Free"),
        ModelInfo("jev-1.13.0", "Jev 1.13.0"),
    )

    val FALLBACK_DREX_MODELS = listOf(
        ModelInfo("drex-latest", "Drex Latest (drex-max-v1.2)"),
        ModelInfo("drex-max-v1.2", "Drex Max v1.2 (262K multimodal)"),
        ModelInfo("drex-max-finance", "Drex Max Finance (262K)"),
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun selectedProvider(context: Context): Provider =
        Provider.fromId(prefs(context).getString(KEY_PROVIDER, Provider.OFF.id))

    fun setSelectedProvider(context: Context, provider: Provider) {
        prefs(context).edit().putString(KEY_PROVIDER, provider.id).apply()
    }

    fun normalizeBaseUrl(provider: Provider, raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return provider.defaultBaseUrl
        return trimmed
            .replace(Regex("/+$"), "")
            .replace(Regex("/v1/systemone$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("/v1/models$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("/v1$", RegexOption.IGNORE_CASE), "")
    }

    fun baseUrl(context: Context, provider: Provider = selectedProvider(context)): String {
        val key = when (provider) {
            Provider.JEV -> KEY_BASE_URL_JEV
            Provider.DREX -> KEY_BASE_URL_DREX
            Provider.OFF -> return ""
        }
        return normalizeBaseUrl(provider, prefs(context).getString(key, provider.defaultBaseUrl))
    }

    fun setBaseUrl(context: Context, provider: Provider, url: String) {
        val key = when (provider) {
            Provider.JEV -> KEY_BASE_URL_JEV
            Provider.DREX -> KEY_BASE_URL_DREX
            Provider.OFF -> return
        }
        prefs(context).edit().putString(key, normalizeBaseUrl(provider, url)).apply()
    }

    fun apiKey(context: Context, provider: Provider = selectedProvider(context)): String {
        val key = when (provider) {
            Provider.JEV -> KEY_API_KEY_JEV
            Provider.DREX -> KEY_API_KEY_DREX
            Provider.OFF -> return ""
        }
        return prefs(context).getString(key, "")?.trim().orEmpty()
    }

    fun setApiKey(context: Context, provider: Provider, apiKey: String) {
        val key = when (provider) {
            Provider.JEV -> KEY_API_KEY_JEV
            Provider.DREX -> KEY_API_KEY_DREX
            Provider.OFF -> return
        }
        prefs(context).edit().putString(key, apiKey.trim()).apply()
    }

    fun model(context: Context, provider: Provider = selectedProvider(context)): String {
        val key = when (provider) {
            Provider.JEV -> KEY_MODEL_JEV
            Provider.DREX -> KEY_MODEL_DREX
            Provider.OFF -> return ""
        }
        return prefs(context).getString(key, provider.defaultModel)?.trim()
            ?.takeIf { it.isNotEmpty() } ?: provider.defaultModel
    }

    fun setModel(context: Context, provider: Provider, modelId: String) {
        val key = when (provider) {
            Provider.JEV -> KEY_MODEL_JEV
            Provider.DREX -> KEY_MODEL_DREX
            Provider.OFF -> return
        }
        prefs(context).edit().putString(key, modelId.trim().ifEmpty { provider.defaultModel }).apply()
    }

    fun fallbackModels(provider: Provider): List<ModelInfo> = when (provider) {
        Provider.JEV -> FALLBACK_JEV_MODELS
        Provider.DREX -> FALLBACK_DREX_MODELS
        Provider.OFF -> emptyList()
    }

    /** Fetches available models from `GET <baseUrl>/v1/models`, falling back to known defaults. */
    fun fetchModels(context: Context, provider: Provider = selectedProvider(context)): Pair<List<ModelInfo>, Boolean> {
        if (provider == Provider.OFF) return emptyList<ModelInfo>() to false
        val url = "${baseUrl(context, provider)}/v1/models"
        val key = apiKey(context, provider)
        val reqBuilder = Request.Builder().url(url).get().header("Accept", "application/json")
        if (key.isNotEmpty()) reqBuilder.header("Authorization", "Bearer $key")
        return try {
            http.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return fallbackModels(provider) to false
                val raw = resp.body?.string().orEmpty()
                val arr: JSONArray? = when {
                    raw.trim().startsWith("[") -> JSONArray(raw)
                    else -> {
                        val root = JSONObject(raw)
                        root.optJSONArray("data") ?: root.optJSONArray("models")
                    }
                }
                val parsed = mutableListOf<ModelInfo>()
                val seen = HashSet<String>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        val id = item.optString("id").ifBlank { item.optString("name") }.trim()
                        if (id.isEmpty() || !seen.add(id)) continue
                        val desc = item.optString("description").trim()
                        val label = if (desc.isNotEmpty()) "$id — ${desc.take(60)}" else id
                        parsed.add(ModelInfo(id, label))
                    }
                }
                if (parsed.isNotEmpty()) parsed to true else fallbackModels(provider) to false
            }
        } catch (_: Exception) {
            fallbackModels(provider) to false
        }
    }

    /**
     * Runs a structured SystemOne decision request against the active JEV or DREX endpoint
     * (`POST <baseUrl>/v1/systemone`).
     */
    @Throws(IOException::class)
    fun decide(
        context: Context,
        prompt: String,
        choices: List<String>,
        questionKey: String = "decision",
    ): JSONObject {
        val provider = selectedProvider(context)
        if (provider == Provider.OFF) {
            throw IOException("JEV / DREX decision engine is disabled. Enable it in Settings → Integrations.")
        }
        val url = "${baseUrl(context, provider)}/v1/systemone"
        val key = apiKey(context, provider)
        val modelId = model(context, provider)

        val criteria = JSONObject()
        choices.forEach { c -> criteria.put(c, c) }
        val qObj = JSONObject().put(
            questionKey,
            JSONObject()
                .put("type", "choice")
                .put("instructions", prompt)
                .put("criteria", criteria),
        )
        val body = JSONObject()
            .put("model", modelId)
            .put("state", JSONObject().put("prompt", prompt))
            .put("questions", qObj)

        val reqBuilder = Request.Builder()
            .url(url)
            .post(body.toString().toRequestBody(JSON_MEDIA))
            .header("Accept", "application/json")
        if (key.isNotEmpty()) reqBuilder.header("Authorization", "Bearer $key")

        http.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("${provider.label} HTTP ${resp.code}: ${raw.take(300)}")
            }
            return JSONObject(raw)
        }
    }
}
