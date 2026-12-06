package io.github.nanomuse.ui.models

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openminis.app.data.model.ProviderInstance
import com.openminis.app.data.repository.ProviderRepository
import com.openminis.app.ui.settings.SettingsSection
import io.github.nanomuse.models.ApiKeyPool
import kotlinx.coroutines.launch

/**
 * Multi-key pool editor for a single provider instance:
 * - Bulk paste multiple API keys (newline, comma, or space separated).
 * - Automatically validates all pasted keys in parallel and removes invalid ones during adding.
 * - Shows all active keys (masked) that rotate and run concurrently across N chats.
 */
@Composable
fun MultiKeyPoolSection(
    instance: ProviderInstance,
    primaryKey: String,
    providerRepository: ProviderRepository,
    onPrimaryKeyChanged: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var keys by remember(instance.id, primaryKey) {
        mutableStateOf(ApiKeyPool.getKeys(context, instance.id, primaryKey))
    }
    var bulkInput by remember(instance.id) { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var statusMsg by remember { mutableStateOf<String?>(null) }

    SettingsSection(
        header = "Multi-Key Pool (${keys.size} active)",
        footer = "All keys work together concurrently: N active chats distribute across keys automatically, and busy/failing keys fail over instantly.",
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = bulkInput,
                onValueChange = { bulkInput = it },
                label = { Text("Bulk paste API keys (one per line or comma-separated)") },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    enabled = !checking && bulkInput.isNotBlank(),
                    onClick = {
                        val parsed = ApiKeyPool.parseBulkKeys(bulkInput)
                        if (parsed.isEmpty()) {
                            statusMsg = "No valid-looking keys found in pasted text."
                            return@Button
                        }
                        checking = true
                        statusMsg = "Validating ${parsed.size} key(s) and removing invalid ones…"
                        scope.launch {
                            val result = ApiKeyPool.validateAndFilterKeys(
                                providerType = instance.providerType,
                                customBaseUrl = instance.effectiveBaseURL ?: instance.customBaseURL,
                                candidateKeys = parsed,
                            )
                            checking = false
                            if (result.validKeys.isNotEmpty()) {
                                val merged = ApiKeyPool.addKeys(context, instance.id, result.validKeys, primaryKey)
                                keys = merged
                                if (primaryKey.isBlank()) {
                                    val first = merged.first()
                                    providerRepository.saveApiKey(instance.id, first)
                                    onPrimaryKeyChanged(first)
                                }
                                bulkInput = ""
                            }
                            statusMsg = "Kept ${result.validKeys.size} valid key(s) · Removed ${result.invalidKeys.size} invalid key(s)."
                        }
                    },
                ) {
                    Text(if (checking) "Validating…" else "Validate & Add Keys")
                }
                OutlinedButton(
                    enabled = !checking && bulkInput.isNotBlank(),
                    onClick = {
                        val parsed = ApiKeyPool.parseBulkKeys(bulkInput)
                        if (parsed.isNotEmpty()) {
                            val merged = ApiKeyPool.addKeys(context, instance.id, parsed, primaryKey)
                            keys = merged
                            if (primaryKey.isBlank()) {
                                val first = merged.first()
                                providerRepository.saveApiKey(instance.id, first)
                                onPrimaryKeyChanged(first)
                            }
                            bulkInput = ""
                            statusMsg = "Added ${parsed.size} key(s) without probing."
                        }
                    },
                ) {
                    Text("Add Raw")
                }
            }

            statusMsg?.let { msg ->
                Text(msg, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
            }

            if (keys.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    keys.forEachIndexed { idx, key ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "#${idx + 1}  ${ApiKeyPool.maskKey(key)}",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            TextButton(
                                onClick = {
                                    val remaining = ApiKeyPool.removeKey(context, instance.id, key)
                                    keys = remaining
                                    if (key == primaryKey) {
                                        val nextPrimary = remaining.firstOrNull().orEmpty()
                                        providerRepository.saveApiKey(instance.id, nextPrimary)
                                        onPrimaryKeyChanged(nextPrimary)
                                    }
                                },
                            ) {
                                Text("Remove", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
    }
}
