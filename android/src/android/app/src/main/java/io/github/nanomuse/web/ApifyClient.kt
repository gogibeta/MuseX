package io.github.nanomuse.web

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Apify REST API v2 integration (ported from Rakazo's `apify-tools.ts`).
 *
 * Allows pasting an Apify API token (`apify_api_...`) to list user/store actors,
 * run any actor synchronously (`username/actor` -> `username~actor`), and fetch
 * dataset items.
 */
object ApifyClient {
    private const val API_BASE = "https://api.apify.com/v2"
    private const val PREFS = "nm_apify"
    private const val KEY_TOKEN = "api_token"
    private const val MAX_OUTPUT_CHARS = 24_000
    private val SAFE_ACTOR_RX = Regex("^[A-Za-z0-9._~-]+$")
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun apiToken(context: Context): String = prefs(context).getString(KEY_TOKEN, "")?.trim().orEmpty()

    fun setApiToken(context: Context, token: String) {
        prefs(context).edit().putString(KEY_TOKEN, token.trim()).apply()
    }

    fun isConfigured(context: Context): Boolean = apiToken(context).isNotEmpty()

    fun normalizeActorId(raw: String): String {
        val cleaned = raw.trim().removePrefix("@").replace('/', '~')
        if (cleaned.contains("..") || !SAFE_ACTOR_RX.matches(cleaned)) return ""
        return cleaned
    }

    private fun requireToken(context: Context): String {
        val t = apiToken(context)
        if (t.isEmpty()) throw IOException("Apify API token is not set. Add it in Settings → Integrations.")
        return t
    }

    @Throws(IOException::class)
    fun listActors(context: Context, search: String? = null, limit: Int = 20): JSONObject {
        val token = requireToken(context)
        val clamped = limit.coerceIn(1, 50)
        val url = if (!search.isNullOrBlank()) {
            "$API_BASE/store?search=${URLEncoder.encode(search.trim(), "UTF-8")}&limit=$clamped"
        } else {
            "$API_BASE/acts?my=true&limit=$clamped"
        }
        val req = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .build()
        http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("Apify HTTP ${resp.code}: ${raw.take(300)}")
            val items = JSONObject(raw).optJSONObject("data")?.optJSONArray("items") ?: JSONArray()
            val out = JSONArray()
            for (i in 0 until items.length()) {
                val it = items.optJSONObject(i) ?: continue
                val username = it.optString("username")
                val name = it.optString("name")
                val fullId = if (username.isNotBlank() && name.isNotBlank()) "$username/$name" else it.optString("id")
                out.put(
                    JSONObject()
                        .put("id", it.optString("id"))
                        .put("actor", fullId)
                        .put("title", it.optString("title").ifBlank { name })
                        .put("description", it.optString("description").take(200)),
                )
            }
            return JSONObject().put("count", out.length()).put("actors", out)
        }
    }

    @Throws(IOException::class)
    fun runActor(context: Context, actorId: String, inputJson: String = "{}", timeoutS: Int = 120): String {
        val token = requireToken(context)
        val norm = normalizeActorId(actorId)
        if (norm.isEmpty()) throw IOException("Invalid Apify actor ID: $actorId")
        val url = "$API_BASE/acts/${URLEncoder.encode(norm, "UTF-8")}/run-sync-get-dataset-items?timeout=${timeoutS.coerceIn(10, 300)}"
        val req = Request.Builder()
            .url(url)
            .post(inputJson.ifBlank { "{}" }.toRequestBody(JSON_MEDIA))
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .build()
        http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("Apify run failed (${resp.code}): ${raw.take(300)}")
            return raw.take(MAX_OUTPUT_CHARS)
        }
    }

    @Throws(IOException::class)
    fun getDataset(context: Context, datasetId: String, limit: Int = 50): String {
        val token = requireToken(context)
        val id = datasetId.trim()
        if (id.isEmpty() || !SAFE_ACTOR_RX.matches(id)) throw IOException("Invalid dataset ID: $datasetId")
        val url = "$API_BASE/datasets/${URLEncoder.encode(id, "UTF-8")}/items?limit=${limit.coerceIn(1, 200)}"
        val req = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .build()
        http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("Apify dataset failed (${resp.code}): ${raw.take(300)}")
            return raw.take(MAX_OUTPUT_CHARS)
        }
    }
}
