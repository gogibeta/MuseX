package io.github.nanomuse.instabox

import android.content.Context
import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Direct InstaBox (https://instabox.sh) Cloud Sandbox integration.
 * Replaces nanoMuse Cloud Hub: user pastes their InstaBox API key (`ibk_...`)
 * and every computer/sandbox command automatically wakes or auto-provisions
 * a full Linux sandbox (`agent-browser` template) on demand.
 */
object InstaBoxClient {
    const val DEFAULT_BASE_URL = "https://api.instabox.sh"
    const val DEFAULT_TEMPLATE = "agent-browser"
    const val DEFAULT_MACHINE_NAME = "nanomuse-sandbox"

    private const val PREFS = "nm_instabox"
    private const val KEY_API_KEY = "api_key"
    private const val KEY_BASE_URL = "base_url"
    private const val KEY_PREFERRED_ID = "preferred_machine_id"
    private const val KEY_AUTO_PROVISION = "auto_provision"

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    data class Machine(
        val id: String,
        val name: String,
        val state: String,
        val ready: Boolean,
        val templateId: String,
        val vcpus: Int,
        val memMiB: Int,
    )

    data class ExecResult(
        val stdout: String,
        val stderr: String,
        val exitCode: Int,
        val timedOut: Boolean,
        val machineId: String,
        val machineName: String,
    )

    class InstaBoxException(val status: Int, message: String) : IOException(message)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun apiKey(context: Context): String = prefs(context).getString(KEY_API_KEY, "")?.trim().orEmpty()

    fun setApiKey(context: Context, key: String) {
        prefs(context).edit().putString(KEY_API_KEY, key.trim()).apply()
    }

    fun isConfigured(context: Context): Boolean = apiKey(context).isNotEmpty()

    fun baseUrl(context: Context): String =
        prefs(context).getString(KEY_BASE_URL, DEFAULT_BASE_URL)?.trim()?.trimEnd('/')
            ?.takeIf { it.isNotEmpty() } ?: DEFAULT_BASE_URL

    fun setBaseUrl(context: Context, url: String) {
        val cleaned = url.trim().trimEnd('/').ifEmpty { DEFAULT_BASE_URL }
        prefs(context).edit().putString(KEY_BASE_URL, cleaned).apply()
    }

    fun preferredMachineId(context: Context): String? =
        prefs(context).getString(KEY_PREFERRED_ID, null)?.trim()?.takeIf { it.isNotEmpty() }

    fun setPreferredMachineId(context: Context, machineId: String?) {
        prefs(context).edit().putString(KEY_PREFERRED_ID, machineId?.trim().orEmpty()).apply()
    }

    fun autoProvision(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTO_PROVISION, true)

    fun setAutoProvision(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_PROVISION, enabled).apply()
    }

    private fun requireKey(context: Context): String {
        val key = apiKey(context)
        if (key.isEmpty()) {
            throw InstaBoxException(401, "InstaBox API key is not configured. Open Settings → Computer (InstaBox) and paste your ibk_... key.")
        }
        return key
    }

    private fun parseMachine(o: JSONObject): Machine {
        val runtime = o.optJSONObject("runtime")
        val template = o.optJSONObject("template")
        val spec = o.optJSONObject("spec")
        return Machine(
            id = o.optString("id"),
            name = o.optString("name").ifBlank { o.optString("id") },
            state = o.optString("state", "unknown"),
            ready = runtime?.optBoolean("ready", false) ?: false,
            templateId = template?.optString("id", DEFAULT_TEMPLATE) ?: DEFAULT_TEMPLATE,
            vcpus = spec?.optInt("vcpus", 0) ?: 0,
            memMiB = spec?.optInt("memMiB", 0) ?: 0,
        )
    }

    private fun requestJson(
        context: Context,
        method: String,
        path: String,
        body: JSONObject? = null,
        idempotent: Boolean = false,
    ): JSONObject {
        val key = requireKey(context)
        val url = baseUrl(context) + path
        val reqBuilder = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $key")
            .header("Accept", "application/json")
        if (idempotent) {
            reqBuilder.header("Idempotency-Key", "nm-${UUID.randomUUID()}")
        }
        when (method.uppercase()) {
            "GET" -> reqBuilder.get()
            "POST" -> reqBuilder.post((body?.toString() ?: "{}").toRequestBody(JSON_MEDIA))
            "DELETE" -> reqBuilder.delete()
            else -> reqBuilder.method(method, (body?.toString() ?: "{}").toRequestBody(JSON_MEDIA))
        }
        http.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val errMsg = runCatching {
                    JSONObject(raw).optJSONObject("error")?.optString("message")
                }.getOrNull()?.takeIf { it.isNotBlank() } ?: raw.take(300).ifBlank { "HTTP ${resp.code}" }
                throw InstaBoxException(resp.code, "InstaBox error (${resp.code}): $errMsg")
            }
            return if (raw.isBlank()) JSONObject() else JSONObject(raw)
        }
    }

    @Throws(IOException::class)
    fun listMachines(context: Context): List<Machine> {
        val root = requestJson(context, "GET", "/v1/machines")
        val arr = root.optJSONArray("machines") ?: JSONArray()
        return buildList {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { add(parseMachine(it)) }
            }
        }
    }

    @Throws(IOException::class)
    fun getMachine(context: Context, machineId: String): Machine =
        parseMachine(requestJson(context, "GET", "/v1/machines/$machineId"))

    @Throws(IOException::class)
    fun createMachine(
        context: Context,
        name: String = DEFAULT_MACHINE_NAME,
        template: String = DEFAULT_TEMPLATE,
    ): Machine {
        val body = JSONObject()
            .put("name", name)
            .put("templateId", template)
        val res = requestJson(context, "POST", "/v1/machines", body = body, idempotent = true)
        val machineObj = res.optJSONObject("machine") ?: res
        val id = machineObj.optString("id").ifBlank { res.optString("machineId") }
        if (id.isNotBlank()) {
            setPreferredMachineId(context, id)
            return waitUntilReady(context, id)
        }
        return parseMachine(machineObj)
    }

    @Throws(IOException::class)
    fun startMachine(context: Context, machineId: String): Machine {
        requestJson(context, "POST", "/v1/machines/$machineId/start", idempotent = true)
        return waitUntilReady(context, machineId)
    }

    @Throws(IOException::class)
    fun stopMachine(context: Context, machineId: String) {
        requestJson(context, "POST", "/v1/machines/$machineId/stop", idempotent = true)
    }

    @Throws(IOException::class)
    fun waitUntilReady(context: Context, machineId: String, maxWaitMs: Long = 90_000L): Machine {
        val deadline = System.currentTimeMillis() + maxWaitMs
        var last: Machine? = null
        while (true) {
            try {
                val current = getMachine(context, machineId)
                last = current
                if (current.state.equals("running", ignoreCase = true) && current.ready) {
                    return current
                }
            } catch (e: InstaBoxException) {
                if (e.statusCode != 404 || System.currentTimeMillis() >= deadline) throw e
            }
            if (System.currentTimeMillis() >= deadline) {
                return last ?: getMachine(context, machineId)
            }
            Thread.sleep(2_000L)
        }
    }

    /**
     * Resolves a ready InstaBox machine. If no machine exists yet and autoProvision is enabled,
     * automatically creates a new `agent-browser` sandbox and starts it.
     */
    @Throws(IOException::class)
    fun ensureReadyMachine(context: Context, targetNameOrId: String? = null): Machine {
        val machines = listMachines(context)
        val q = targetNameOrId?.trim()?.takeIf { it.isNotEmpty() }
        var chosen: Machine? = if (q != null) {
            machines.firstOrNull { it.id == q || it.name.equals(q, ignoreCase = true) }
                ?: machines.firstOrNull { it.name.contains(q, ignoreCase = true) }
        } else {
            val prefId = preferredMachineId(context)
            machines.firstOrNull { it.id == prefId }
                ?: machines.firstOrNull { it.state.equals("running", ignoreCase = true) }
                ?: machines.firstOrNull()
        }

        if (chosen == null) {
            if (!autoProvision(context)) {
                throw InstaBoxException(404, "No InstaBox sandbox found and auto-provisioning is disabled.")
            }
            val newName = q ?: DEFAULT_MACHINE_NAME
            return createMachine(context, name = newName)
        }

        if (!chosen.state.equals("running", ignoreCase = true) || !chosen.ready) {
            chosen = startMachine(context, chosen.id)
        }
        return chosen
    }

    private fun shellQuote(s: String): String = "'" + s.replace("'", "'\"'\"'") + "'"

    @Throws(IOException::class)
    fun exec(
        context: Context,
        command: String,
        cwd: String? = null,
        timeoutS: Int = 120,
        targetNameOrId: String? = null,
    ): ExecResult {
        val machine = ensureReadyMachine(context, targetNameOrId)
        val fullCmd = if (!cwd.isNullOrBlank()) {
            "cd ${shellQuote(cwd)} && $command"
        } else {
            command
        }
        val body = JSONObject()
            .put("cmd", fullCmd)
            .put("timeoutSeconds", timeoutS.coerceIn(5, 600))
        val res = requestJson(context, "POST", "/v1/machines/${machine.id}/exec", body = body)
        return ExecResult(
            stdout = res.optString("stdout"),
            stderr = res.optString("stderr"),
            exitCode = res.optInt("exitCode", 0),
            timedOut = res.optBoolean("timedOut", false),
            machineId = machine.id,
            machineName = machine.name,
        )
    }

    @Throws(IOException::class)
    fun readFileBytes(context: Context, remotePath: String, targetNameOrId: String? = null): ByteArray {
        val r = exec(context, "base64 -w 0 -- ${shellQuote(remotePath)}", targetNameOrId = targetNameOrId)
        if (r.exitCode != 0) {
            throw InstaBoxException(400, "Failed to read $remotePath: ${r.stderr.ifBlank { r.stdout }}")
        }
        return Base64.decode(r.stdout.trim(), Base64.DEFAULT)
    }

    @Throws(IOException::class)
    fun writeFileBytes(context: Context, remotePath: String, bytes: ByteArray, targetNameOrId: String? = null) {
        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        val cmd = "mkdir -p \"\$(dirname ${shellQuote(remotePath)})\" && printf '%s' ${shellQuote(b64)} | base64 -d > ${shellQuote(remotePath)}"
        val r = exec(context, cmd, targetNameOrId = targetNameOrId)
        if (r.exitCode != 0) {
            throw InstaBoxException(400, "Failed to write $remotePath: ${r.stderr.ifBlank { r.stdout }}")
        }
    }
}
