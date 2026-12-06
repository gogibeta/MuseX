package io.github.nanomuse.reach

import android.content.Context
import com.openminis.app.logging.AppLogger
import com.openminis.app.sandbox.NativeOffloadHandler
import com.openminis.app.sandbox.NativeOffloadRequest
import com.openminis.app.sandbox.NativeOffloadResult
import io.github.nanomuse.guard.GateOutcome
import io.github.nanomuse.guard.RiskAssessment
import io.github.nanomuse.guard.RiskClass
import io.github.nanomuse.guard.RiskGate
import io.github.nanomuse.guard.ShellGuard
import io.github.nanomuse.instabox.InstaBoxClient
import io.github.nanomuse.media.MediaOffloadHandler
import io.github.nanomuse.sandbox.SandboxPaths
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * `nanomuse-pc` — drives the user's InstaBox (`instabox.sh`) cloud Linux computer directly
 * using their pasted InstaBox API key (`ibk_...`).
 *
 * If no sandbox exists yet and auto-provisioning is enabled, the first command automatically
 * creates and boots an `agent-browser` Linux sandbox on InstaBox.
 *
 * Subcommands:
 *   nanomuse-pc status
 *   nanomuse-pc create [--name <name>] [--template <template>]
 *   nanomuse-pc start [--on <machine>]
 *   nanomuse-pc stop [--on <machine>]
 *   nanomuse-pc run "<command>" [--on <machine>] [--cwd <dir>] [--timeout <s>]
 *   nanomuse-pc ls [<path>] [--on <machine>]
 *   nanomuse-pc get <remote-path> [--name <file>] [--on <machine>]
 *   nanomuse-pc put <local-path> <remote-path> [--on <machine>]
 */
class ReachOffloadHandler(private val context: Context) : NativeOffloadHandler {

    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = MediaOffloadHandler.Args(request.argv.drop(1))
        val sub = args.positional.firstOrNull()
        if (sub == null || sub == "help" || sub == "--help" || sub == "-h") {
            return NativeOffloadResult(0, HELP)
        }
        if (!InstaBoxClient.isConfigured(context)) {
            return refused(
                "instabox_unconfigured",
                "InstaBox API key is not configured yet. Open Settings → Computer (InstaBox) and paste your ibk_... API key.",
            )
        }
        return try {
            when (sub) {
                "status", "devices", "list" -> ok(status())
                "create", "provision" -> create(args)
                "start", "wake" -> start(args)
                "stop", "suspend" -> stop(args)
                "run", "exec" -> run(args, request.sessionId)
                "ls" -> ls(args)
                "get" -> get(args)
                "put" -> put(args, request.sessionId)
                else -> NativeOffloadResult(2, "nanomuse-pc: unknown subcommand '$sub'\n$HELP")
            }
        } catch (e: InstaBoxClient.InstaBoxException) {
            failed(sub, e.message ?: "InstaBox error ${e.status}")
        } catch (e: Exception) {
            AppLogger.warning(TAG, "InstaBox $sub failed: ${e.message}")
            failed(sub, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun status(): JSONObject {
        val machines = InstaBoxClient.listMachines(context)
        val arr = JSONArray()
        machines.forEach { m ->
            arr.put(
                JSONObject()
                    .put("id", m.id)
                    .put("name", m.name)
                    .put("state", m.state)
                    .put("ready", m.ready)
                    .put("template", m.templateId)
                    .put("vcpus", m.vcpus)
                    .put("mem_mib", m.memMiB)
                    .put("via", "instabox"),
            )
        }
        return JSONObject()
            .put("provider", "instabox.sh")
            .put("configured", true)
            .put("auto_provision", InstaBoxClient.autoProvision(context))
            .put("preferred_machine_id", InstaBoxClient.preferredMachineId(context) ?: JSONObject.NULL)
            .put("machines", arr)
            .put("computers", arr)
    }

    private fun create(args: MediaOffloadHandler.Args): NativeOffloadResult {
        val name = args.get("name") ?: InstaBoxClient.DEFAULT_MACHINE_NAME
        val template = args.get("template") ?: InstaBoxClient.DEFAULT_TEMPLATE
        val m = InstaBoxClient.createMachine(context, name = name, template = template)
        return ok(
            JSONObject()
                .put("id", m.id)
                .put("name", m.name)
                .put("state", m.state)
                .put("ready", m.ready)
                .put("template", m.templateId),
        )
    }

    private fun start(args: MediaOffloadHandler.Args): NativeOffloadResult {
        val m = InstaBoxClient.ensureReadyMachine(context, args.get("on"))
        return ok(JSONObject().put("id", m.id).put("name", m.name).put("state", m.state).put("ready", m.ready))
    }

    private fun stop(args: MediaOffloadHandler.Args): NativeOffloadResult {
        val target = args.get("on")
        val machines = InstaBoxClient.listMachines(context)
        val chosen = if (!target.isNullOrBlank()) {
            machines.firstOrNull { it.id == target || it.name.equals(target, true) }
        } else {
            val pref = InstaBoxClient.preferredMachineId(context)
            machines.firstOrNull { it.id == pref } ?: machines.firstOrNull()
        } ?: return refused("no_machine", "No InstaBox machine found to stop.")
        InstaBoxClient.stopMachine(context, chosen.id)
        return ok(JSONObject().put("id", chosen.id).put("name", chosen.name).put("stopped", true))
    }

    private fun run(args: MediaOffloadHandler.Args, sessionId: String?): NativeOffloadResult {
        val command = args.positional.drop(1).joinToString(" ").trim()
        if (command.isEmpty()) return NativeOffloadResult(2, "nanomuse-pc run: missing command")
        val cwd = args.get("cwd")
        val timeout = args.get("timeout")?.toIntOrNull() ?: 120
        val on = args.get("on")

        val assessment = ShellGuard.assess(command)
        if (assessment.riskClass != RiskClass.SAFE && !sessionId.isNullOrBlank()) {
            val outcome = runBlocking { RiskGate.checkShell(sessionId, command) }
            if (outcome is GateOutcome.Denied) {
                return refused("denied", "Command was not approved by the user.")
            }
        }

        val res = InstaBoxClient.exec(context, command, cwd = cwd, timeoutS = timeout, targetNameOrId = on)
        return ok(
            JSONObject()
                .put("machine_id", res.machineId)
                .put("machine", res.machineName)
                .put("exit_code", res.exitCode)
                .put("timed_out", res.timedOut)
                .put("stdout", res.stdout)
                .put("stderr", res.stderr),
        )
    }

    private fun ls(args: MediaOffloadHandler.Args): NativeOffloadResult {
        val path = args.positional.getOrNull(1)?.takeIf { it.isNotBlank() } ?: "."
        val safePath = "'" + path.replace("'", "'\"'\"'") + "'"
        val res = InstaBoxClient.exec(context, "ls -la -- $safePath", targetNameOrId = args.get("on"))
        return ok(
            JSONObject()
                .put("machine", res.machineName)
                .put("path", path)
                .put("exit_code", res.exitCode)
                .put("output", res.stdout)
                .put("stderr", res.stderr),
        )
    }

    private fun get(args: MediaOffloadHandler.Args): NativeOffloadResult {
        val remote = args.positional.getOrNull(1) ?: return NativeOffloadResult(2, "nanomuse-pc get: missing <remote-path>")
        val bytes = InstaBoxClient.readFileBytes(context, remote, targetNameOrId = args.get("on"))
        val outName = args.get("name")?.takeIf { it.isNotBlank() } ?: File(remote).name.ifBlank { "download.bin" }
        val outDir = File(context.filesDir, "instabox-downloads").apply { mkdirs() }
        val outFile = File(outDir, outName)
        outFile.writeBytes(bytes)
        return ok(
            JSONObject()
                .put("remote_path", remote)
                .put("local_path", outFile.absolutePath)
                .put("bytes", bytes.size),
        )
    }

    private fun put(args: MediaOffloadHandler.Args, sessionId: String?): NativeOffloadResult {
        val local = args.positional.getOrNull(1) ?: return NativeOffloadResult(2, "nanomuse-pc put: missing <local-path>")
        val remote = args.positional.getOrNull(2) ?: return NativeOffloadResult(2, "nanomuse-pc put: missing <remote-path>")
        val hostFile = SandboxPaths.host(context, local, sessionId) ?: File(local)
        if (!hostFile.isFile) return refused("not_found", "Local file not found: $local")
        val bytes = hostFile.readBytes()
        InstaBoxClient.writeFileBytes(context, remote, bytes, targetNameOrId = args.get("on"))
        return ok(JSONObject().put("local_path", local).put("remote_path", remote).put("bytes", bytes.size))
    }

    private fun ok(obj: JSONObject) = NativeOffloadResult(0, obj.put("ok", true).toString())
    private fun refused(code: String, msg: String) =
        NativeOffloadResult(1, JSONObject().put("ok", false).put("error", code).put("message", msg).toString())
    private fun failed(sub: String, msg: String) =
        NativeOffloadResult(1, JSONObject().put("ok", false).put("action", sub).put("message", msg).toString())

    companion object {
        private const val TAG = "ReachOffload"
        private const val HELP = """nanomuse-pc — InstaBox (instabox.sh) Cloud Computer CLI
Usage:
  nanomuse-pc status
  nanomuse-pc create [--name <name>] [--template <agent-browser>]
  nanomuse-pc start [--on <machine>]
  nanomuse-pc stop [--on <machine>]
  nanomuse-pc run "<command>" [--on <machine>] [--cwd <dir>] [--timeout <s>]
  nanomuse-pc ls [<path>] [--on <machine>]
  nanomuse-pc get <remote-path> [--name <file>] [--on <machine>]
  nanomuse-pc put <local-path> <remote-path> [--on <machine>]
"""
    }
}
