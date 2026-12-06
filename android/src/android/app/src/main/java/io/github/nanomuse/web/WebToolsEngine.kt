package io.github.nanomuse.web

import android.content.Context
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

/**
 * Combined Free Web Search & Fetch engine (ported from Rakazo's `monid-web.ts`,
 * `keyless-http-web.ts`, and `combined-web.ts`):
 *
 * - **Monid Free** (`https://api.monid.ai/v1/run`, `provider: "tinyfish"`, `/free/search`
 *   and `/free/fetch`, `maxCost: 0`) when a Monid API key is configured.
 * - **Keyless HTTP / DuckDuckGo** (`https://html.duckduckgo.com/html/` + direct HTTP HTML
 *   extraction) always available with zero API key.
 * - **Combined mode**: Search merges Monid Free + DuckDuckGo (deduplicated, Monid first);
 *   Fetch prefers Monid Free Markdown extraction and falls back to Keyless HTTP on error.
 */
object WebToolsEngine {
    private const val MONID_RUN_URL = "https://api.monid.ai/v1/run"
    private const val MONID_RUNS_URL = "https://api.monid.ai/v1/runs"
    private const val DDG_HTML_URL = "https://html.duckduckgo.com/html/"
    private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private const val PREFS = "nm_web_tools"
    private const val KEY_MONID_API_KEY = "monid_api_key"
    private const val KEY_USE_MONID = "use_monid_free"

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val TERMINAL_STATUSES = setOf("COMPLETED", "FAILED", "BLOCKED", "STOPPED", "TIMED_OUT")

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    data class SearchHit(
        val url: String,
        val title: String,
        val snippet: String,
        val source: String,
    )

    data class FetchResult(
        val url: String,
        val title: String,
        val text: String,
        val source: String,
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun monidApiKey(context: Context): String =
        prefs(context).getString(KEY_MONID_API_KEY, "")?.trim().orEmpty()

    fun setMonidApiKey(context: Context, key: String) {
        prefs(context).edit().putString(KEY_MONID_API_KEY, key.trim()).apply()
    }

    fun isMonidEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_USE_MONID, true) && monidApiKey(context).isNotEmpty()

    fun setMonidEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_USE_MONID, enabled).apply()
    }

    // ── Combined Search (Monid Free + DuckDuckGo Keyless) ──────────────────

    fun search(context: Context, query: String, maxResults: Int = 8): List<SearchHit> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val limit = maxResults.coerceIn(1, 20)
        val merged = LinkedHashMap<String, SearchHit>()

        if (isMonidEnabled(context)) {
            runCatching { searchMonidFree(monidApiKey(context), q, limit) }
                .getOrNull()
                ?.forEach { hit -> merged.putIfAbsent(hit.url, hit) }
        }

        runCatching { searchDuckDuckGo(q, limit) }
            .getOrNull()
            ?.forEach { hit -> merged.putIfAbsent(hit.url, hit) }

        return merged.values.take(limit * 2).toList()
    }

    // ── Combined Fetch (Monid Free Markdown -> Keyless HTTP Fallback) ──────

    @Throws(IOException::class)
    fun fetch(context: Context, url: String, maxChars: Int = 16_000, offset: Int = 0): FetchResult {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) throw IOException("URL is required")
        val clampedMax = maxChars.coerceIn(500, 60_000)
        val clampedOffset = offset.coerceAtLeast(0)

        if (isMonidEnabled(context)) {
            val monidResult = runCatching { fetchMonidFree(monidApiKey(context), cleanUrl, clampedMax, clampedOffset) }.getOrNull()
            if (monidResult != null && monidResult.text.isNotBlank()) {
                return monidResult
            }
        }
        return fetchKeylessHttp(cleanUrl, clampedMax, clampedOffset)
    }

    // ── Monid Free API (maxCost = 0, TinyFish /free/search & /free/fetch) ──

    private fun runMonidFree(apiKey: String, endpoint: String, input: JSONObject): JSONObject {
        val payload = JSONObject()
            .put("provider", "tinyfish")
            .put("endpoint", endpoint)
            .put("input", input)
            .put("maxCost", 0)

        val req = Request.Builder()
            .url(MONID_RUN_URL)
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")
            .header("User-Agent", USER_AGENT)
            .build()

        var runObj: JSONObject = http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful && resp.code != 202) {
                throw IOException("Monid HTTP ${resp.code}: ${raw.take(250)}")
            }
            JSONObject(raw)
        }

        val runId = runObj.optString("runId")
        val deadline = System.currentTimeMillis() + 45_000L
        while (runObj.optString("status").uppercase() !in TERMINAL_STATUSES && runId.isNotBlank() && System.currentTimeMillis() < deadline) {
            Thread.sleep(1_000L)
            val pollReq = Request.Builder()
                .url("$MONID_RUNS_URL/$runId")
                .get()
                .header("Authorization", "Bearer $apiKey")
                .header("Accept", "application/json")
                .build()
            runObj = http.newCall(pollReq).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("Monid poll HTTP ${resp.code}")
                JSONObject(resp.body?.string().orEmpty())
            }
        }

        if (!runObj.optString("status").equals("COMPLETED", ignoreCase = true)) {
            throw IOException("Monid run status: ${runObj.optString("status")} ${runObj.optString("reason")}")
        }
        return runObj.optJSONObject("output") ?: JSONObject()
    }

    private fun searchMonidFree(apiKey: String, query: String, maxResults: Int): List<SearchHit> {
        val input = JSONObject().put("queryParams", JSONObject().put("query", query))
        val out = runMonidFree(apiKey, "/free/search", input)
        val arr = out.optJSONArray("results") ?: JSONArray()
        return buildList {
            for (i in 0 until minOf(arr.length(), maxResults)) {
                val item = arr.optJSONObject(i) ?: continue
                val url = item.optString("url").trim()
                if (!url.startsWith("http://") && !url.startsWith("https://")) continue
                add(
                    SearchHit(
                        url = url,
                        title = item.optString("title").ifBlank { url }.take(300),
                        snippet = item.optString("snippet").take(1_200),
                        source = "monid-free",
                    ),
                )
            }
        }
    }

    private fun fetchMonidFree(apiKey: String, url: String, maxChars: Int, offset: Int): FetchResult {
        val body = JSONObject().put("urls", JSONArray().put(url)).put("format", "markdown")
        val out = runMonidFree(apiKey, "/free/fetch", JSONObject().put("body", body))
        val page = out.optJSONArray("results")?.optJSONObject(0)
            ?: throw IOException("Monid returned no page content for $url")
        val text = page.optString("text")
        val sliced = if (offset < text.length) text.substring(offset).take(maxChars) else ""
        return FetchResult(
            url = page.optString("final_url").ifBlank { page.optString("url").ifBlank { url } },
            title = page.optString("title").ifBlank { "Untitled" }.take(300),
            text = sliced,
            source = "monid-free",
        )
    }

    // ── Keyless DuckDuckGo HTML Search & Direct HTTP Fetch ─────────────────

    private fun searchDuckDuckGo(query: String, maxResults: Int): List<SearchHit> {
        val form = FormBody.Builder().add("q", query).build()
        val req = Request.Builder()
            .url(DDG_HTML_URL)
            .post(form)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html")
            .build()
        val html = http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("DuckDuckGo HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
        val linkRegex = Regex("""<a[^>]+class="result__a"[^>]+href="([^"]+)"[^>]*>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val snippetRegex = Regex("""<a[^>]+class="result__snippet"[^>]*>(.*?)</a>|<div[^>]+class="result__snippet"[^>]*>(.*?)</div>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val links = linkRegex.findAll(html).toList()
        val snippets = snippetRegex.findAll(html).toList()

        return buildList {
            for (i in 0 until minOf(links.size, maxResults)) {
                val rawHref = links[i].groupValues[1]
                val resolvedUrl = resolveDdgRedirect(rawHref) ?: continue
                val title = stripHtml(links[i].groupValues[2]).ifBlank { resolvedUrl }
                val snippet = snippets.getOrNull(i)?.let {
                    stripHtml(it.groupValues[1].ifEmpty { it.groupValues[2] })
                }.orEmpty()
                add(SearchHit(url = resolvedUrl, title = title, snippet = snippet, source = "duckduckgo"))
            }
        }
    }

    private fun resolveDdgRedirect(rawHref: String): String? {
        val href = rawHref.replace("&amp;", "&")
        val uddgIdx = href.indexOf("uddg=")
        val url = if (uddgIdx >= 0) {
            val end = href.indexOf('&', uddgIdx)
            val encoded = if (end >= 0) href.substring(uddgIdx + 5, end) else href.substring(uddgIdx + 5)
            runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrNull().orEmpty()
        } else {
            href
        }
        return url.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    }

    private fun fetchKeylessHttp(url: String, maxChars: Int, offset: Int): FetchResult {
        val req = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.8")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} fetching $url")
            val body = resp.body?.string().orEmpty()
            val title = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                .find(body)?.groupValues?.getOrNull(1)?.let(::stripHtml)?.ifBlank { "Untitled" } ?: "Untitled"
            val cleaned = stripHtml(
                body.replace(Regex("""<(script|style|noscript|svg)[^>]*>.*?</\1>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " "),
            )
            val sliced = if (offset < cleaned.length) cleaned.substring(offset).take(maxChars) else ""
            return FetchResult(url = resp.request.url.toString(), title = title, text = sliced, source = "keyless-http")
        }
    }

    private fun stripHtml(s: String): String =
        s.replace(Regex("<[^>]+>"), " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
}
