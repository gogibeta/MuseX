package io.github.nanomuse.web

import android.content.Context
import com.openminis.app.sandbox.NativeOffloadHandler
import com.openminis.app.sandbox.NativeOffloadRequest
import com.openminis.app.sandbox.NativeOffloadResult
import io.github.nanomuse.decisions.DecisionEngine
import io.github.nanomuse.media.MediaOffloadHandler
import org.json.JSONArray
import org.json.JSONObject

/**
 * Native offload handlers for:
 * - `nanomuse-web`: Combined Free Monid + DuckDuckGo search & fetch
 * - `nanomuse-apify`: Apify actor listing, running, and dataset retrieval
 * - `nanomuse-decide`: JEV / DREX SystemOne decision queries
 */
class WebOffloadHandler(private val context: Context) : NativeOffloadHandler {
    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = MediaOffloadHandler.Args(request.argv.drop(1))
        val sub = args.positional.firstOrNull()
        if (sub == null || sub == "help" || sub == "--help") return NativeOffloadResult(0, HELP)
        return try {
            when (sub) {
                "search" -> {
                    val query = args.positional.drop(1).joinToString(" ").trim()
                    if (query.isEmpty()) return NativeOffloadResult(2, "nanomuse-web search: missing query")
                    val limit = args.get("limit")?.toIntOrNull() ?: 8
                    val hits = WebToolsEngine.search(context, query, limit)
                    val arr = JSONArray()
                    hits.forEach { h ->
                        arr.put(JSONObject().put("url", h.url).put("title", h.title).put("snippet", h.snippet).put("source", h.source))
                    }
                    NativeOffloadResult(0, JSONObject().put("ok", true).put("count", hits.size).put("results", arr).toString())
                }
                "fetch" -> {
                    val url = args.positional.getOrNull(1)?.trim().orEmpty()
                    if (url.isEmpty()) return NativeOffloadResult(2, "nanomuse-web fetch: missing URL")
                    val maxChars = args.get("max_chars")?.toIntOrNull() ?: 16_000
                    val offset = args.get("offset")?.toIntOrNull() ?: 0
                    val res = WebToolsEngine.fetch(context, url, maxChars, offset)
                    NativeOffloadResult(
                        0,
                        JSONObject()
                            .put("ok", true)
                            .put("url", res.url)
                            .put("title", res.title)
                            .put("source", res.source)
                            .put("text", res.text)
                            .toString(),
                    )
                }
                else -> NativeOffloadResult(2, "nanomuse-web: unknown subcommand '$sub'\n$HELP")
            }
        } catch (e: Exception) {
            NativeOffloadResult(1, JSONObject().put("ok", false).put("error", e.message ?: e.javaClass.simpleName).toString())
        }
    }

    companion object {
        private const val HELP = """nanomuse-web — Combined Free Monid + DuckDuckGo Search & Fetch
Usage:
  nanomuse-web search "<query>" [--limit 8]
  nanomuse-web fetch <url> [--max_chars 16000] [--offset 0]
"""
    }
}

class ApifyOffloadHandler(private val context: Context) : NativeOffloadHandler {
    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = MediaOffloadHandler.Args(request.argv.drop(1))
        val sub = args.positional.firstOrNull()
        if (sub == null || sub == "help" || sub == "--help") return NativeOffloadResult(0, HELP)
        return try {
            when (sub) {
                "list" -> {
                    val q = args.get("search")
                    val limit = args.get("limit")?.toIntOrNull() ?: 20
                    val res = ApifyClient.listActors(context, q, limit)
                    NativeOffloadResult(0, res.put("ok", true).toString())
                }
                "run" -> {
                    val actor = args.positional.getOrNull(1) ?: return NativeOffloadResult(2, "nanomuse-apify run: missing <actor>")
                    val input = args.get("input") ?: "{}"
                    val timeout = args.get("timeout")?.toIntOrNull() ?: 120
                    val items = ApifyClient.runActor(context, actor, input, timeout)
                    NativeOffloadResult(0, items)
                }
                "dataset" -> {
                    val id = args.positional.getOrNull(1) ?: return NativeOffloadResult(2, "nanomuse-apify dataset: missing <dataset-id>")
                    val limit = args.get("limit")?.toIntOrNull() ?: 50
                    NativeOffloadResult(0, ApifyClient.getDataset(context, id, limit))
                }
                else -> NativeOffloadResult(2, "nanomuse-apify: unknown subcommand '$sub'\n$HELP")
            }
        } catch (e: Exception) {
            NativeOffloadResult(1, JSONObject().put("ok", false).put("error", e.message ?: e.javaClass.simpleName).toString())
        }
    }

    companion object {
        private const val HELP = """nanomuse-apify — Apify Actors & Datasets CLI
Usage:
  nanomuse-apify list [--search <query>] [--limit 20]
  nanomuse-apify run <username/actor> [--input '{"key":"val"}'] [--timeout 120]
  nanomuse-apify dataset <dataset-id> [--limit 50]
"""
    }
}

class DecisionOffloadHandler(private val context: Context) : NativeOffloadHandler {
    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = MediaOffloadHandler.Args(request.argv.drop(1))
        val sub = args.positional.firstOrNull()
        if (sub == null || sub == "help" || sub == "--help") return NativeOffloadResult(0, HELP)
        return try {
            when (sub) {
                "status" -> {
                    val p = DecisionEngine.selectedProvider(context)
                    NativeOffloadResult(
                        0,
                        JSONObject()
                            .put("ok", true)
                            .put("provider", p.id)
                            .put("base_url", DecisionEngine.baseUrl(context, p))
                            .put("model", DecisionEngine.model(context, p))
                            .toString(),
                    )
                }
                "ask" -> {
                    val prompt = args.positional.drop(1).joinToString(" ").trim()
                    val choices = (args.get("choices") ?: "yes,no").split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    if (prompt.isEmpty()) return NativeOffloadResult(2, "nanomuse-decide ask: missing prompt")
                    val res = DecisionEngine.decide(context, prompt, choices)
                    NativeOffloadResult(0, res.put("ok", true).toString())
                }
                else -> NativeOffloadResult(2, "nanomuse-decide: unknown subcommand '$sub'\n$HELP")
            }
        } catch (e: Exception) {
            NativeOffloadResult(1, JSONObject().put("ok", false).put("error", e.message ?: e.javaClass.simpleName).toString())
        }
    }

    companion object {
        private const val HELP = """nanomuse-decide — JEV / DREX Decision Engine CLI
Usage:
  nanomuse-decide status
  nanomuse-decide ask "<prompt>" [--choices "yes,no"]
"""
    }
}
