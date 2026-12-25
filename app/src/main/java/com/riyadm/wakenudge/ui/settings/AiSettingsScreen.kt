package com.riyadm.wakenudge.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.riyadm.wakenudge.R
import com.riyadm.wakenudge.ai.AiVisionClient
import com.riyadm.wakenudge.ui.components.SectionTitle
import com.riyadm.wakenudge.ui.components.SettingsGroup
import com.riyadm.wakenudge.ui.components.ValueRow
import kotlinx.coroutines.launch

private enum class AiField { BASE_URL, API_KEY, MODEL }

/**
 * P12: the OpenAI-compatible vision endpoint used by the Bed made and Brush teeth missions. Base URL, API key (masked
 * in the edit dialog and never shown back) and model live in [com.riyadm.wakenudge.domain.model.AppSettings]; a
 * "Test connection" button sends a tiny ping so a wrong URL, key or model is caught here instead of at alarm time.
 */
@Composable
fun AiSettingsScreen(onBack: () -> Unit, modifier: Modifier = Modifier, viewModel: SettingsViewModel = hiltViewModel()) {
    val s = viewModel.settings.collectAsStateWithLifecycle().value ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<AiField?>(null) }
    var testing by remember { mutableStateOf(false) }
    var testOk by remember { mutableStateOf(false) }
    var testMessage by remember { mutableStateOf<String?>(null) }
    val notSet = stringResource(R.string.settings_ai_not_set)
    val configured = s.aiBaseUrl.isNotBlank() && s.aiModel.isNotBlank()

    SettingsPage(
        title = stringResource(R.string.settings_ai_page),
        onBack = onBack,
        modifier = modifier,
        intro = stringResource(R.string.settings_ai_intro),
    ) {
        item {
            SectionTitle(stringResource(R.string.settings_ai_connection))
            SettingsGroup {
                item { shape ->
                    ValueRow(
                        title = stringResource(R.string.settings_ai_base_url),
                        subtitle = stringResource(R.string.settings_ai_base_url_hint),
                        value = s.aiBaseUrl.ifBlank { notSet },
                        icon = Icons.Outlined.Link,
                        shape = shape,
                        onClick = { editing = AiField.BASE_URL },
                    )
                }
                item { shape ->
                    ValueRow(
                        title = stringResource(R.string.settings_ai_api_key),
                        subtitle = stringResource(R.string.settings_ai_api_key_hint),
                        value = if (s.aiApiKey.isBlank()) notSet else stringResource(R.string.settings_ai_key_set),
                        icon = Icons.Outlined.Key,
                        shape = shape,
                        onClick = { editing = AiField.API_KEY },
                    )
                }
                item { shape ->
                    ValueRow(
                        title = stringResource(R.string.settings_ai_model),
                        subtitle = stringResource(R.string.settings_ai_model_hint),
                        value = s.aiModel.ifBlank { notSet },
                        icon = Icons.Outlined.SmartToy,
                        shape = shape,
                        onClick = { editing = AiField.MODEL },
                    )
                }
            }
        }
        item {
            Column(Modifier.fillMaxWidth().padding(top = 16.dp)) {
                Button(
                    onClick = {
                        val baseUrl = s.aiBaseUrl
                        val apiKey = s.aiApiKey
                        val model = s.aiModel
                        testing = true
                        testMessage = null
                        scope.launch {
                            val result = AiVisionClient.testConnection(baseUrl, apiKey, model)
                            testing = false
                            result.onSuccess { reply ->
                                testOk = true
                                testMessage = context.getString(
                                    R.string.settings_ai_test_ok,
                                    reply.ifBlank { context.getString(R.string.settings_ai_test_empty_reply) },
                                )
                            }.onFailure { e ->
                                testOk = false
                                testMessage = context.getString(
                                    R.string.settings_ai_test_failed,
                                    e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName,
                                )
                            }
                        }
                    },
                    enabled = !testing && configured,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (testing) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(stringResource(if (testing) R.string.settings_ai_testing else R.string.settings_ai_test))
                }
                val message = testMessage
                if (!configured) {
                    Text(
                        stringResource(R.string.settings_ai_test_need_config),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 8.dp, top = 8.dp),
                    )
                } else if (message != null) {
                    Text(
                        message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (testOk) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        modifier = Modifier.fillMaxWidth().padding(start = 8.dp, top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        }
        item {
            Text(
                stringResource(R.string.settings_ai_privacy),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 16.dp),
            )
        }
    }

    val field = editing
    if (field != null) {
        val titleRes = when (field) {
            AiField.BASE_URL -> R.string.settings_ai_edit_base_url
            AiField.API_KEY -> R.string.settings_ai_edit_api_key
            AiField.MODEL -> R.string.settings_ai_edit_model
        }
        val hintRes = when (field) {
            AiField.BASE_URL -> R.string.settings_ai_edit_hint_base_url
            AiField.API_KEY -> R.string.settings_ai_edit_hint_api_key
            AiField.MODEL -> R.string.settings_ai_edit_hint_model
        }
        val initial = when (field) {
            AiField.BASE_URL -> s.aiBaseUrl
            AiField.API_KEY -> s.aiApiKey
            AiField.MODEL -> s.aiModel
        }
        AiFieldDialog(
            title = stringResource(titleRes),
            hint = stringResource(hintRes),
            initial = initial,
            secret = field == AiField.API_KEY,
            onConfirm = { value ->
                when (field) {
                    AiField.BASE_URL -> viewModel.update { it.copy(aiBaseUrl = value) }
                    AiField.API_KEY -> viewModel.update { it.copy(aiApiKey = value) }
                    AiField.MODEL -> viewModel.update { it.copy(aiModel = value) }
                }
                testMessage = null
                editing = null
            },
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun AiFieldDialog(
    title: String,
    hint: String,
    initial: String,
    secret: Boolean,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = value,
                    onValueChange = { if (it.length <= 300 && '\n' !in it) value = it },
                    label = { Text(title) },
                    supportingText = { Text(hint) },
                    singleLine = true,
                    visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(value.trim()); onDismiss() }) { Text(stringResource(R.string.action_ok)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
