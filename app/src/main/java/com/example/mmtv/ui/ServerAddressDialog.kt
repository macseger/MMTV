package com.example.mmtv.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.mmtv.api.*
import com.example.mmtv.model.MediaType
import kotlinx.coroutines.*

internal typealias ChangeServer = suspend (String, (String) -> Unit, ChooseCategories) -> Unit

private fun changeError(error: Exception): String {
    val code = ProviderStop.from(error)?.status ?: (error as? retrofit2.HttpException)?.code()
    return when {
        error is ChangeRejected -> error.messageForUser
        code == 401 || code == 403 -> "Servern nekade åtkomst. Kontrollera adressen."
        code == 429 || code == 503 -> "Servern begränsar anropen. Försök igen senare."
        code != null && code in 300..399 -> "Servern omdirigerade anropet. Ange rätt slutadress direkt."
        error is java.io.InterruptedIOException -> "Servern svarade inte i tid."
        error is javax.net.ssl.SSLException -> "Den säkra anslutningen kunde inte verifieras."
        else -> "Serverbytet misslyckades. Kontrollera adressen och anslutningen."
    }
}

@Composable
internal fun ServerAddressDialog(
    host: String,
    change: ChangeServer,
    dismiss: () -> Unit
) {
    var draft by remember { mutableStateOf("") }
    var destination by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var pending by remember { mutableStateOf<List<CategoryPlan>?>(null) }
    var selection by remember { mutableStateOf<CompletableDeferred<Map<MediaType, Map<String, String>>>?>(null) }
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val input = remember { FocusRequester() }
    val action = remember { FocusRequester() }
    val cancel = remember { FocusRequester() }
    val target = destination
    val busy = status != null

    fun close() {
        job?.cancel()
        dismiss()
    }
    fun review() {
        keyboard?.hide()
        val normalized = ServerChange.normalize(draft)
        error = when {
            normalized == null -> "Ange http:// eller https:// och en giltig adress utan inloggningsuppgifter, frågetecken eller fragment."
            normalized == ApiClient.normalizeHost(host) -> "Adressen är redan aktiv."
            else -> null
        }
        if (error == null) destination = normalized
    }

    pending?.let { plans ->
        CategoryReplacementDialog(plans, ::close) { choices ->
            selection?.complete(choices)
        }
        return
    }

    AlertDialog(
        modifier = Modifier.settingsDialogFrame(),
        onDismissRequest = { close() },
        title = { Text("Byt serveradress") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Nuvarande server\n$host")
                if (target == null) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it; error = null },
                        modifier = Modifier.fillMaxWidth().focusRequester(input).focusProperties { down = action },
                        singleLine = true,
                        label = { Text("Ny serveradress") },
                        placeholder = { Text("https://server.example") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { review() })
                    )
                } else {
                    Text("Ny server\n$target", style = MaterialTheme.typography.titleMedium)
                    if (target.startsWith("http://")) {
                        Text("Varning! HTTP skickar användarnamn och lösenord okrypterat. Använd HTTPS om möjligt.",
                            color = MaterialTheme.colorScheme.error)
                    }
                    if (!busy) {
                        Text("Kontrollera hela adressen. Skicka bara dina sparade inloggningsuppgifter till din egen leverantör.")
                        Text("Efter godkänd inloggning stoppas uppspelningen och valda kategorier hämtas. Osäkra träffar stannar i den gamla kontodatan.")
                    }
                }
                status?.let {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(it)
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (!busy) Button(modifier = Modifier.settingsFocusRing().focusRequester(action).focusProperties {
                left = cancel
                if (target == null) up = input
            }, onClick = {
                if (target == null) review()
                else if (job?.isActive != true) {
                    job = scope.launch {
                        try {
                            change(target, { status = it }) { plans ->
                                val reply = CompletableDeferred<Map<MediaType, Map<String, String>>>()
                                selection = reply
                                pending = plans
                                try {
                                    reply.await().also { status = "Hämtar valda kategorier…" }
                                } finally {
                                    pending = null
                                    selection = null
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            status = null
                            destination = null
                            error = changeError(e) + " Den gamla adressen är kvar."
                        }
                    }
                }
            }) { Text(if (target == null) "Granska" else "Verifiera och byt") }
        },
        dismissButton = {
            TextButton(onClick = { close() }, modifier = Modifier.settingsFocusRing().focusRequester(cancel).focusProperties {
                if (!busy) right = action
                if (target == null) up = input
            }) { Text("Avbryt") }
            LaunchedEffect(target, busy) {
                withFrameNanos { }
                if (target == null) input.requestFocus() else cancel.requestFocus()
            }
        }
    )
}
