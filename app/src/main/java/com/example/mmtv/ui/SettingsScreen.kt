package com.example.mmtv.ui

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.input.key.onPreviewKeyEvent
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.mmtv.api.SessionManager
import com.example.mmtv.api.ProviderAgent
import com.example.mmtv.BuildConfig
import com.example.mmtv.R
import com.example.mmtv.model.MetadataSource

@Composable
internal fun SettingsScreen(
    videoDiagnostics: VideoDiagnostics,
    username: String,
    host: String,
    autoPlayEnabled: Boolean,
    useLocalPicons: Boolean,
    useExternalEpg: Boolean,
    useTunneling: Boolean,
    showPlaybackDetails: Boolean,
    metadataSource: MetadataSource,
    onMetadataSourceChanged: (MetadataSource) -> Unit,
    onTogglePlaybackDetails: (Boolean) -> Unit,
    isTvMode: Boolean,
    isUpdating: Boolean,
    isSyncCategoryDialogOpen: Boolean,
    isContentLoading: Boolean,
    isCheckingForAppUpdate: Boolean,
    isAppUpToDate: Boolean,
    appUpdateVersion: String?,
    appUpdateError: String?,
    onCheckForUpdate: () -> Unit,
    onStartUpdate: () -> Unit,
    session: SessionManager,
    onChangeServer: ChangeServer,
    onLogout: () -> Unit,
    syncText: String,
    onRetry: (() -> Unit)?,
    onRefreshLibrary: () -> Unit,
    onSelectSyncCategories: () -> Unit,
    onOpenTvFavorites: () -> Unit = {},
    onRefreshTv: () -> Unit,
    onRefreshEpg: () -> Unit,
    onToggleLocalPicons: (Boolean) -> Unit,
    onOptimizeLibrary: () -> Unit,
    onClearFavorites: () -> Unit,
    onClearHistory: () -> Unit,
    onToggleAutoPlay: (Boolean) -> Unit,
    onToggleExternalEpg: (Boolean) -> Unit,
    onToggleTunneling: (Boolean) -> Unit,
    onToggleTvMode: (Boolean) -> Unit
) {
    SettingsTheme {
        var editingServer by remember { mutableStateOf(false) }
        val serverFocus = remember { FocusRequester() }
        val scope = rememberCoroutineScope()
        if (editingServer) {
            ServerAddressDialog(host, onChangeServer) {
                editingServer = false
                scope.launch {
                    withFrameNanos { }
                    if (isTvMode) serverFocus.requestFocus()
                }
            }
        }
        var editingAgent by remember { mutableStateOf(false) }
        var agent by remember { mutableStateOf(session.userAgent()) }
        if (editingAgent) {
            AgentDialog(agent, { editingAgent = false }, settings = true) {
                session.saveUserAgent(it)
                agent = session.userAgent()
            }
        }
        val configuration = LocalConfiguration.current
        val isTelevisionDevice =
            (configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
        val categoryFocusRequester = remember { FocusRequester() }
        var needsCategoryFocus by remember { mutableStateOf(false) }
        var restoringCategoryFocus by remember { mutableStateOf(false) }
        LaunchedEffect(isSyncCategoryDialogOpen, isContentLoading) {
            if (isSyncCategoryDialogOpen) {
                needsCategoryFocus = true
            } else if (needsCategoryFocus && !isContentLoading) {
                restoringCategoryFocus = true
                // Consume trailing/repeated remote events while the dialog window closes.
                delay(350)
                needsCategoryFocus = false
                restoringCategoryFocus = false
            }
        }

        var showConfirmDialog by remember { mutableStateOf(false) }
        var confirmTitle by remember { mutableIntStateOf(0) }
        var confirmMessage by remember { mutableIntStateOf(0) }
        var onConfirmAction by remember { mutableStateOf({}) }

        fun requestConfirm(titleRes: Int, messageRes: Int, action: () -> Unit) {
            confirmTitle = titleRes
            confirmMessage = messageRes
            onConfirmAction = action
            showConfirmDialog = true
        }

        Box(modifier = Modifier
            .fillMaxSize()
            .background(SettingsBase)
            .onPreviewKeyEvent { event ->
                val key = event.nativeKeyEvent
                val repeatedConfirm = key.repeatCount > 0 && key.keyCode in listOf(
                    android.view.KeyEvent.KEYCODE_DPAD_CENTER,
                    android.view.KeyEvent.KEYCODE_ENTER,
                    android.view.KeyEvent.KEYCODE_NUMPAD_ENTER
                )
                isSyncCategoryDialogOpen || isContentLoading || needsCategoryFocus || restoringCategoryFocus || repeatedConfirm
            }
        ) {
            SettingsLayout(isTvMode || isTelevisionDevice) { page ->
                when (page) {
                    SettingsPage.CONTENT -> {
                        LaunchedEffect(restoringCategoryFocus) {
                            if (restoringCategoryFocus && (isTvMode || isTelevisionDevice)) {
                                categoryFocusRequester.requestFocus()
                            }
                        }
                        SettingsAction(
                            title = "Välj kategorier att synka",
                            modifier = Modifier.focusRequester(categoryFocusRequester),
                            subtitle = "Välj TV, filmer och serier. Bara dina val hämtas vid uppdatering.",
                            icon = Icons.Default.Checklist,
                            isLoading = isUpdating,
                            onClick = onSelectSyncCategories
                        )
                        SettingsAction(
                            title = "Redigera TV-favoriter",
                            subtitle = "Välj vilka TV-kanaler som ska finnas i din favoritlista.",
                            icon = Icons.Default.Star,
                            onClick = onOpenTvFavorites
                        )
                        SettingsAction(
                            title = "Använd lokala picons",
                            subtitle = "Prioritera kanallogotyper från appens picons.zip.",
                            icon = Icons.Default.Image,
                            isLoading = isUpdating,
                            value = if (useLocalPicons) stringResource(R.string.on) else stringResource(R.string.off),
                            onClick = { onToggleLocalPicons(!useLocalPicons) }
                        )
                        SectionHeader("Metadata för filmer och serier")
                        SettingsAction(
                            title = "TMDB",
                            subtitle = "Hämta film- och serieinformation från TMDB. Behåll leverantörens uppgifter vid osäker träff.",
                            icon = Icons.Default.Language,
                            value = if (metadataSource == MetadataSource.TMDB) "VALD" else null,
                            onClick = { onMetadataSourceChanged(MetadataSource.TMDB) }
                        )
                        SettingsAction(
                            title = "Leverantör",
                            subtitle = "Använder informationen från din IPTV-leverantör.",
                            icon = Icons.Default.Dns,
                            value = if (metadataSource == MetadataSource.PROVIDER) "VALD" else null,
                            onClick = { onMetadataSourceChanged(MetadataSource.PROVIDER) }
                        )
                        SectionHeader("Bibliotek och historik")
                        SettingsAction(
                            title = stringResource(R.string.optimize_library),
                            subtitle = stringResource(R.string.optimize_library_sub),
                            icon = Icons.Default.AutoFixHigh,
                            isLoading = isUpdating,
                            onClick = onOptimizeLibrary
                        )
                        SettingsAction(
                            title = stringResource(R.string.delete_favorites),
                            subtitle = stringResource(R.string.delete_favorites_sub),
                            icon = Icons.Default.DeleteForever,
                            isDestructive = true,
                            onClick = {
                                requestConfirm(
                                    R.string.confirm_title,
                                    R.string.confirm_delete_favorites,
                                    onClearFavorites
                                )
                            }
                        )
                        SettingsAction(
                            title = stringResource(R.string.clear_history),
                            subtitle = stringResource(R.string.clear_history_sub),
                            icon = Icons.Default.History,
                            isDestructive = true,
                            onClick = {
                                requestConfirm(
                                    R.string.confirm_title,
                                    R.string.confirm_clear_history,
                                    onClearHistory
                                )
                            }
                        )
                    }
                    SettingsPage.SYNC -> {
                        SettingsAction(
                            title = stringResource(R.string.sync_only_live),
                            subtitle = "Uppdatera valda TV-kanaler.",
                            icon = Icons.Default.LiveTv,
                            onClick = onRefreshTv
                        )
                        SettingsAction(
                            title = stringResource(R.string.refresh_library),
                            subtitle = stringResource(R.string.refresh_library_sub),
                            icon = Icons.Default.Movie,
                            onClick = onRefreshLibrary
                        )
                        SettingsAction(
                            title = stringResource(R.string.refresh_epg),
                            subtitle = stringResource(R.string.refresh_epg_sub),
                            icon = Icons.Default.DateRange,
                            onClick = onRefreshEpg
                        )
                        SettingsAction(
                            title = stringResource(R.string.external_se_epg),
                            subtitle = stringResource(R.string.external_se_epg_sub),
                            icon = Icons.Default.Language,
                            value = if (useExternalEpg) stringResource(R.string.on) else stringResource(R.string.off),
                            onClick = { onToggleExternalEpg(!useExternalEpg) }
                        )
                        if (syncText.isNotBlank()) {
                            SectionHeader("Synkstatus")
                            Text(syncText, color = SettingsMuted)
                            if (onRetry != null) {
                                Button(onClick = onRetry, modifier = Modifier.settingsFocusRing()) { Text("Testa igen") }
                            }
                        }
                    }
                    SettingsPage.PLAYBACK -> {
                        SettingsAction(
                            title = stringResource(R.string.autoplay_next),
                            subtitle = stringResource(R.string.autoplay_next_sub),
                            icon = if (autoPlayEnabled) Icons.Default.PlayCircleFilled else Icons.Default.PlayCircleOutline,
                            value = if (autoPlayEnabled) stringResource(R.string.on) else stringResource(R.string.off),
                            onClick = { onToggleAutoPlay(!autoPlayEnabled) }
                        )
                        if (BuildConfig.IS_DEV) {
                            var pause by remember(session) { mutableStateOf(session.pauseForControls) }
                            SettingsAction(
                                title = "Pausa vid visning av spelarkontroller",
                                subtitle = "Pausa filmer och serier när du öppnar kontrollerna.",
                                icon = Icons.Default.Pause,
                                value = stringResource(if (pause) R.string.on else R.string.off),
                                onClick = {
                                    pause = !pause
                                    session.pauseForControls = pause
                                }
                            )
                        }
                        SettingsAction(
                            title = "Tunneluppspelning",
                            subtitle = "Låt kompatibel hårdvara synkronisera ljud och bild.",
                            icon = Icons.Default.Bolt,
                            value = if (useTunneling) stringResource(R.string.on) else stringResource(R.string.off),
                            onClick = { onToggleTunneling(!useTunneling) }
                        )
                        SettingsAction(
                            title = "Visa detaljerad videouppspelning",
                            subtitle = "Visa alltid kvalitet, FPS och nätverkshastighet. Annars visas rutan i 8 sekunder när uppspelningen börjar.",
                            icon = Icons.Default.Info,
                            value = if (showPlaybackDetails) stringResource(R.string.on) else stringResource(R.string.off),
                            onClick = { onTogglePlaybackDetails(!showPlaybackDetails) }
                        )
                    }
                    SettingsPage.PICTURE -> VideoDiagnosticsPanel(videoDiagnostics)
                    SettingsPage.SYSTEM -> {
                        SettingsAction(
                            title = if (isTvMode) "TV-läge" else "Telefon-läge",
                            subtitle = if (isTvMode) "Anpassat för fjärrkontroll" else "Anpassat för pekskärm",
                            icon = if (isTvMode) Icons.Default.Tv else Icons.Default.Smartphone,
                            value = if (isTvMode) "TV" else "MOBIL",
                            onClick = { onToggleTvMode(!isTvMode) }
                        )
                        if (!BuildConfig.IS_DEV) {
                            val title = when {
                                appUpdateVersion != null -> "Uppdatering tillgänglig: $appUpdateVersion"
                                isAppUpToDate -> "Du har senaste versionen"
                                appUpdateError != null -> appUpdateError
                                else -> "Sök efter uppdatering"
                            }
                            val subtitle = when {
                                appUpdateVersion != null -> "Klicka för att ladda ner och installera"
                                isAppUpToDate -> "Ingen nyare version hittades"
                                appUpdateError != null -> "Tryck för att försöka igen"
                                else -> "Kontrollera om det finns en ny version av MMTV"
                            }

                            SettingsAction(
                                title = title,
                                subtitle = subtitle,
                                icon = if (appUpdateVersion != null) Icons.Default.SystemUpdate else Icons.Default.Update,
                                isLoading = isCheckingForAppUpdate,
                                onClick = {
                                    if (appUpdateVersion != null) onStartUpdate() else onCheckForUpdate()
                                }
                            )
                        }
                        SettingsAction(
                            title = "Byt serveradress",
                            subtitle = host,
                            modifier = Modifier.focusRequester(serverFocus),
                            icon = Icons.Default.Dns,
                            onClick = { editingServer = true }
                        )
                        SettingsAction(
                            title = "Avancerat – User-Agent",
                            subtitle = agent,
                            icon = Icons.Default.Settings,
                            onClick = { editingAgent = true }
                        )
                        SettingsAction(
                            title = stringResource(R.string.logout_user, username),
                            subtitle = stringResource(R.string.logout_sub, host),
                            icon = Icons.AutoMirrored.Filled.Logout,
                            isDestructive = true,
                            onClick = {
                                requestConfirm(
                                    R.string.confirm_title,
                                    R.string.confirm_logout,
                                    onLogout
                                )
                            }
                        )
                    }
                    SettingsPage.ABOUT -> {
                        Surface(
                            modifier = Modifier.settingsFocusRing().focusable()
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            color = SettingsPanel,
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Column(modifier = Modifier.padding(20.dp)) {
                                Text(
                                    "${stringResource(R.string.app_name)} ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    stringResource(R.string.about_text),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    stringResource(R.string.donation_text),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = SettingsMuted
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Email, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("marcus.segerljung@gmail.com", style = MaterialTheme.typography.bodySmall, color = Color.White)
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Favorite, null, tint = SettingsMint, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(stringResource(R.string.swish_prefix) + "0790-16 15 14", style = MaterialTheme.typography.bodySmall, color = Color.White, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }

            if (showConfirmDialog) {
                AlertDialog(
                    modifier = Modifier.settingsDialogFrame(),
                    onDismissRequest = { showConfirmDialog = false },
                    title = { Text(stringResource(confirmTitle), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Black) },
                    text = { Text(stringResource(confirmMessage), color = Color.White, style = MaterialTheme.typography.bodyLarge) },
                    containerColor = SettingsPanel,
                    shape = RoundedCornerShape(28.dp),
                    confirmButton = {
                        var isFocused by remember { mutableStateOf(false) }
                        Button(
                            onClick = {
                                onConfirmAction()
                                showConfirmDialog = false
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isFocused) SettingsFocus else SettingsBase,
                                contentColor = if (isFocused) SettingsBase else Color.White
                            ),
                            modifier = Modifier.settingsFocusRing().onFocusChanged { isFocused = it.isFocused }
                        ) {
                            Text(stringResource(R.string.confirm_yes), fontWeight = FontWeight.Bold)
                        }
                    },
                    dismissButton = {
                        var isFocused by remember { mutableStateOf(false) }
                        TextButton(
                            onClick = { showConfirmDialog = false },
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = if (isFocused) MaterialTheme.colorScheme.primary else SettingsMuted
                            ),
                            modifier = Modifier.settingsFocusRing().onFocusChanged { isFocused = it.isFocused }
                        ) {
                            Text(stringResource(R.string.confirm_no), fontWeight = FontWeight.Bold)
                        }
                    }
                )
            }
        }
    }
}

@Composable
internal fun AgentDialog(initial: String, dismiss: () -> Unit, settings: Boolean = false, save: (String) -> Unit) {
    var draft by remember { mutableStateOf(initial.takeUnless { it == ProviderAgent.default }.orEmpty()) }
    AlertDialog(
        modifier = if (settings) Modifier.settingsDialogFrame() else Modifier,
        onDismissRequest = { dismiss() },
        title = { Text("User-Agent för detta konto") },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                singleLine = true,
                isError = !ProviderAgent.valid(draft),
                supportingText = {
                    Text(if (ProviderAgent.valid(draft)) "Lämna tomt för standardvärdet ${ProviderAgent.default}"
                        else "Använd högst 256 skrivbara ASCII-tecken")
                }
            )
        },
        confirmButton = {
            Button(modifier = if (settings) Modifier.settingsFocusRing() else Modifier, enabled = ProviderAgent.valid(draft), onClick = {
                save(draft.trim())
                dismiss()
            }) { Text("Spara") }
        },
        dismissButton = { TextButton(modifier = if (settings) Modifier.settingsFocusRing() else Modifier, onClick = { dismiss() }) { Text("Avbryt") } }
    )
}
