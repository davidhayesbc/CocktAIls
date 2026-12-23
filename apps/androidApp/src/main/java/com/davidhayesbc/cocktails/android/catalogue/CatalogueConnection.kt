package com.davidhayesbc.cocktails.android.catalogue

import android.text.format.DateUtils
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

private const val CREATE_TOKEN = "https://github.com/settings/personal-access-tokens/new?name=CocktAIls+recipes&actions=read"

@Composable
internal fun CatalogueConnection(
    state: UpdateState, installed: Boolean, sync: (String?, Boolean) -> Unit,
    setDaily: (Boolean) -> Unit, disconnect: () -> Unit,
) {
    val browser = LocalUriHandler.current
    var setup by remember { mutableStateOf(!state.connected) }
    var daily by remember { mutableStateOf(!state.connected || state.daily) }
    // Never put the cleartext token in saved instance state.
    var token by remember { mutableStateOf("") }
    var noBrowser by remember { mutableStateOf(false) }
    if (state.status != null) {
        val success = state.status == SyncStatus.CURRENT || state.status == SyncStatus.INSTALLED
        Text(state.status.message, color = if (success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
        Text("Last checked · " + DateUtils.getRelativeTimeSpanString(state.lastAttempt),
            style = MaterialTheme.typography.bodySmall)
    }
    if (setup) {
        Text("Connect to the private catalogue", style = MaterialTheme.typography.titleMedium)
        Text("Create a fine-grained GitHub token. Choose Only select repositories, select CockTAIlsData and give Actions read-only access. Paste it below. Your phone encrypts it with Android Keystore.")
        OutlinedButton(onClick = {
            noBrowser = runCatching { browser.openUri(CREATE_TOKEN) }.isFailure
        }) { Text("Create token on GitHub") }
        if (noBrowser) Text("Open GitHub Settings → Developer settings → Personal access tokens in your browser.")
        OutlinedTextField(
            value = token, onValueChange = { token = it.take(4096) }, singleLine = true,
            label = { Text("Fine-grained token") },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth().testTag("catalogue-token"),
        )
        DailyUpdates(daily) { daily = it }
        Button(onClick = { sync(token, daily); token = "" }, enabled = token.isNotBlank(),
            modifier = Modifier.testTag("catalogue-connect")) { Text("Connect and download") }
        if (state.connected) TextButton(onClick = { token = ""; setup = false }) { Text("Cancel") }
    } else {
        Button(onClick = { sync(null, state.daily) }, modifier = Modifier.testTag("catalogue-check")) {
            Text(if (installed) "Check and update now" else "Download catalogue")
        }
        DailyUpdates(state.daily, setDaily)
        Row {
            TextButton(onClick = { setup = true }) { Text("Replace token") }
            TextButton(onClick = disconnect) { Text("Disconnect") }
        }
        Text("Disconnect removes the saved token and stops updates. Your offline catalogue stays on this phone.",
            style = MaterialTheme.typography.bodySmall)
    }
    HorizontalDivider()
}

@Composable
private fun DailyUpdates(enabled: Boolean, change: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text("Update daily", style = MaterialTheme.typography.titleMedium)
            Text("Check and download changes automatically when online, including on mobile data. Your bar and pantry stay on this device.",
                style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = enabled, onCheckedChange = change, modifier = Modifier.testTag("catalogue-daily"))
    }
}
