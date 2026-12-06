package io.github.nanomuse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import io.github.nanomuse.decisions.DecisionEngine
import io.github.nanomuse.models.ApiKeyPool
import io.github.nanomuse.web.ApifyClient
import io.github.nanomuse.web.WebToolsEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Unified BYOK Integrations & Failover screen:
 * 1. Automatic Cross-Provider Failover toggle
 * 2. JEV / DREX Decision Engine (selectable provider + customizable Base URL with defaults + API key + live models)
 * 3. Web Search & Fetch (Free Monid + Keyless DuckDuckGo combination)
 * 4. Apify API Token integration
 */
@Composable
fun IntegrationsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var autoFailover by remember { mutableStateOf(ApiKeyPool.isAutoProviderFailoverEnabled(context)) }

    var decisionProvider by remember { mutableStateOf(DecisionEngine.selectedProvider(context)) }
    var decisionBaseUrl by remember(decisionProvider) { mutableStateOf(DecisionEngine.baseUrl(context, decisionProvider)) }
    var decisionApiKey by remember(decisionProvider) { mutableStateOf(DecisionEngine.apiKey(context, decisionProvider)) }
    var decisionModel by remember(decisionProvider) { mutableStateOf(DecisionEngine.model(context, decisionProvider)) }
    var decisionStatus by remember { mutableStateOf<String?>(null) }

    var monidKey by remember { mutableStateOf(WebToolsEngine.monidApiKey(context)) }
    var monidEnabled by remember { mutableStateOf(WebToolsEngine.isMonidEnabled(context) || monidKey.isEmpty()) }
    var apifyToken by remember { mutableStateOf(ApifyClient.apiToken(context)) }
    var webStatus by remember { mutableStateOf<String?>(null) }

    SettingsScaffold(title = "Integrations & Failover", onBack = onBack) {
        // 1. Cross-provider automatic failover
        SettingsSection(header = "Provider Reliability") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Automatic Provider Failover", fontWeight = FontWeight.Medium)
                    Text(
                        "If all keys of the active provider fail, automatically switch to your next configured healthy provider.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = autoFailover,
                    onCheckedChange = {
                        autoFailover = it
                        ApiKeyPool.setAutoProviderFailoverEnabled(context, it)
                    },
                )
            }
        }

        // 2. JEV / DREX Decision Integration
        SettingsSection(header = "JEV / DREX Decision Engine") {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Select JEV or DREX for fast SystemOne decisions & context pruning. Default base URLs are pre-filled and fully customizable.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DecisionEngine.Provider.entries.forEach { p ->
                        FilterChip(
                            selected = decisionProvider == p,
                            onClick = {
                                decisionProvider = p
                                DecisionEngine.setSelectedProvider(context, p)
                                decisionBaseUrl = DecisionEngine.baseUrl(context, p)
                                decisionApiKey = DecisionEngine.apiKey(context, p)
                                decisionModel = DecisionEngine.model(context, p)
                                decisionStatus = null
                            },
                            label = { Text(p.label) },
                        )
                    }
                }
                if (decisionProvider != DecisionEngine.Provider.OFF) {
                    OutlinedTextField(
                        value = decisionBaseUrl,
                        onValueChange = { decisionBaseUrl = it },
                        label = { Text("Base URL (default: ${decisionProvider.defaultBaseUrl})") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = decisionApiKey,
                        onValueChange = { decisionApiKey = it },
                        label = { Text("API Key (optional for free gateways)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = decisionModel,
                        onValueChange = { decisionModel = it },
                        label = { Text("Model ID (default: ${decisionProvider.defaultModel})") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = {
                                DecisionEngine.setBaseUrl(context, decisionProvider, decisionBaseUrl)
                                DecisionEngine.setApiKey(context, decisionProvider, decisionApiKey)
                                DecisionEngine.setModel(context, decisionProvider, decisionModel)
                                decisionStatus = "Saved ${decisionProvider.label} settings."
                            },
                        ) {
                            Text("Save")
                        }
                        OutlinedButton(
                            onClick = {
                                DecisionEngine.setBaseUrl(context, decisionProvider, decisionBaseUrl)
                                DecisionEngine.setApiKey(context, decisionProvider, decisionApiKey)
                                decisionStatus = "Fetching models…"
                                scope.launch {
                                    val (models, live) = withContext(Dispatchers.IO) {
                                        DecisionEngine.fetchModels(context, decisionProvider)
                                    }
                                    if (models.isNotEmpty() && decisionModel.isBlank()) {
                                        decisionModel = models.first().id
                                    }
                                    decisionStatus = if (live) {
                                        "Live: ${models.size} model(s) loaded (${models.take(3).joinToString { it.id }})"
                                    } else {
                                        "Using defaults (${models.joinToString { it.id }})"
                                    }
                                }
                            },
                        ) {
                            Text("Test & Load Models")
                        }
                    }
                    decisionStatus?.let {
                        Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }

        // 3. Free Monid + DuckDuckGo Search & Fetch + Apify
        SettingsSection(header = "Web Search, Fetch & Apify") {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Keyless DuckDuckGo search + HTTP fetch works automatically. Add a Monid key to combine Free Monid (maxCost=0) with DuckDuckGo, and add an Apify token for actors & datasets.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = monidKey,
                    onValueChange = { monidKey = it },
                    label = { Text("Monid API Key (Free TinyFish search & fetch)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Combine Free Monid with DuckDuckGo", fontSize = 13.sp)
                    Switch(
                        checked = monidEnabled,
                        onCheckedChange = {
                            monidEnabled = it
                            WebToolsEngine.setMonidEnabled(context, it)
                        },
                    )
                }
                OutlinedTextField(
                    value = apifyToken,
                    onValueChange = { apifyToken = it },
                    label = { Text("Apify API Token (apify_api_...)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        WebToolsEngine.setMonidApiKey(context, monidKey)
                        WebToolsEngine.setMonidEnabled(context, monidEnabled)
                        ApifyClient.setApiToken(context, apifyToken)
                        webStatus = "Saved Web Search & Apify keys."
                    },
                ) {
                    Text("Save Web & Apify Settings")
                }
                webStatus?.let {
                    Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                }
            }
        }

        Spacer(Modifier.height(24.dp))
    }
}
