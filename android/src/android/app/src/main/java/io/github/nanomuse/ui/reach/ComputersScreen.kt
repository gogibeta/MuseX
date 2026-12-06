package io.github.nanomuse.ui.reach

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openminis.app.ui.settings.SettingsScaffold
import com.openminis.app.ui.settings.SettingsSection
import io.github.nanomuse.instabox.InstaBoxClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val ROUTE_COMPUTERS = "nanomuse/computers"
const val DESKTOP_DOWNLOAD_URL = "https://instabox.sh"

/**
 * Settings → Computer (InstaBox): configure your InstaBox (`instabox.sh`) API key,
 * inspect/select your cloud Linux sandboxes, and enable zero-setup auto-provisioning.
 */
@Composable
fun ComputersScreen(onBack: () -> Unit, onOpenAccount: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var apiKey by remember { mutableStateOf(InstaBoxClient.apiKey(context)) }
    var autoProvision by remember { mutableStateOf(InstaBoxClient.autoProvision(context)) }
    var preferredId by remember { mutableStateOf(InstaBoxClient.preferredMachineId(context).orEmpty()) }
    var machines by remember { mutableStateOf<List<InstaBoxClient.Machine>>(emptyList()) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    SettingsScaffold(title = "Computer (InstaBox)", onBack = onBack) {
        Text(
            text = "Paste your InstaBox (instabox.sh) API key. Even if you haven't created a sandbox yet, the built-in InstaBox skill automatically provisions a full Linux computer on demand.",
            fontSize = 14.sp,
            lineHeight = 20.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        )

        SettingsSection(header = "InstaBox API Key") {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("InstaBox API Key (ibk_...)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Auto-provision sandbox", fontWeight = FontWeight.Medium)
                        Text(
                            "Automatically create an agent-browser VM if none exists",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = autoProvision,
                        onCheckedChange = {
                            autoProvision = it
                            InstaBoxClient.setAutoProvision(context, it)
                        },
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        enabled = !busy && apiKey.isNotBlank(),
                        onClick = {
                            InstaBoxClient.setApiKey(context, apiKey)
                            busy = true
                            statusText = "Checking InstaBox machines…"
                            scope.launch {
                                val result = withContext(Dispatchers.IO) {
                                    runCatching { InstaBoxClient.listMachines(context) }
                                }
                                busy = false
                                result.onSuccess { list ->
                                    machines = list
                                    statusText = if (list.isEmpty()) {
                                        "Key valid. No sandboxes yet — one will be auto-created on first command (or tap Create Sandbox)."
                                    } else {
                                        "Connected: ${list.size} sandbox(es) found."
                                    }
                                }.onFailure { err ->
                                    statusText = err.message ?: "Failed to connect to InstaBox."
                                }
                            }
                        },
                    ) {
                        Text(if (busy) "Working…" else "Save & Verify")
                    }
                    OutlinedButton(
                        enabled = !busy && apiKey.isNotBlank(),
                        onClick = {
                            InstaBoxClient.setApiKey(context, apiKey)
                            busy = true
                            statusText = "Creating new InstaBox sandbox…"
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    runCatching {
                                        val m = InstaBoxClient.createMachine(context)
                                        val all = InstaBoxClient.listMachines(context)
                                        m to all
                                    }
                                }
                                busy = false
                                res.onSuccess { (created, all) ->
                                    machines = all
                                    preferredId = created.id
                                    statusText = "Sandbox '${created.name}' is ${created.state}."
                                }.onFailure { err ->
                                    statusText = err.message ?: "Could not create sandbox."
                                }
                            }
                        },
                    ) {
                        Text("Create Sandbox")
                    }
                }
                OutlinedButton(
                    enabled = !busy && apiKey.isNotBlank(),
                    onClick = {
                        InstaBoxClient.setApiKey(context, apiKey)
                        busy = true
                        statusText = "Auto-provisioning/running uname -a on InstaBox…"
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                runCatching {
                                    val execRes = InstaBoxClient.exec(context, "uname -a")
                                    val list = InstaBoxClient.listMachines(context)
                                    execRes to list
                                }
                            }
                            busy = false
                            res.onSuccess { (execRes, list) ->
                                machines = list
                                preferredId = execRes.machineId
                                statusText = "OK [${execRes.machineName}]: ${execRes.stdout.trim()}"
                            }.onFailure { err ->
                                statusText = "Exec failed: ${err.message}"
                            }
                        }
                    },
                ) {
                    Text("Test Auto-Provision & Exec")
                }
                statusText?.let { msg ->
                    Text(
                        text = msg,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        if (machines.isNotEmpty()) {
            SettingsSection(header = "Your InstaBox Sandboxes") {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    machines.forEach { m ->
                        val selected = m.id == preferredId || (preferredId.isEmpty() && machines.firstOrNull()?.id == m.id)
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            tonalElevation = if (selected) 3.dp else 1.dp,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(m.name, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "${m.state} · ${m.templateId} · ${m.vcpus} vCPU / ${m.memMiB} MiB",
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                OutlinedButton(
                                    onClick = {
                                        preferredId = m.id
                                        InstaBoxClient.setPreferredMachineId(context, m.id)
                                        statusText = "Default sandbox set to ${m.name}."
                                    },
                                ) {
                                    Text(if (selected) "Selected" else "Use")
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
