package com.example.mmtv.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.example.mmtv.model.MediaSource

@Composable
fun TvFavoritesDialog(viewModel: MediaViewModel) {
    var allChannels by remember { mutableStateOf<List<MediaSource>>(emptyList()) }
    var selectedIds by remember { mutableStateOf<List<Int>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }

    val firstFocus = remember { FocusRequester() }
    var initialFocus by remember { mutableStateOf(viewModel.isTvMode) }
    val listState = rememberLazyGridState()

    LaunchedEffect(Unit) {
        isLoading = true
        val channels = viewModel.getAllLiveChannelsForFavorites()
        allChannels = channels
        selectedIds = channels.filter { it.isFavorite }.sortedBy { it.favoriteDate }.map { it.id }
        isLoading = false
    }

    Dialog(
        onDismissRequest = viewModel::dismissTvFavoritesDialog,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        SelectionPanes(controls = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Star,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(28.dp)
                )
                Text(
                    text = "TV Favoritlista",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = Color.White
                )
            }

            Text(
                text = "${allChannels.size} kanaler totalt\n${selectedIds.size} valda favoriter",
                style = MaterialTheme.typography.bodyMedium,
                color = SettingsMuted
            )

            Spacer(modifier = Modifier.height(8.dp))

            var saveFocused by remember { mutableStateOf(false) }
            Button(
                enabled = !isLoading,
                onClick = { viewModel.saveLiveFavorites(allChannels, selectedIds) },
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { saveFocused = it.isFocused },
                shape = MaterialTheme.shapes.medium,
                border = if (saveFocused) BorderStroke(2.dp, SettingsFocus) else null,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (saveFocused) SettingsFocus else SettingsMint,
                    contentColor = SettingsBase
                )
            ) {
                Text("Spara favoriter (${selectedIds.size})", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }

            var cancelFocused by remember { mutableStateOf(false) }
            OutlinedButton(
                onClick = viewModel::dismissTvFavoritesDialog,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(firstFocus)
                    .onGloballyPositioned {
                        if (initialFocus && it.isAttached) {
                            initialFocus = false
                            firstFocus.requestFocus()
                        }
                    }
                    .onFocusChanged { cancelFocused = it.isFocused },
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(if (cancelFocused) 2.dp else 1.dp, if (cancelFocused) SettingsFocus else SettingsLine),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = if (cancelFocused) SettingsFocus.copy(alpha = .14f) else Color.Transparent,
                    contentColor = Color.White
                )
            ) {
                Text("Avbryt")
            }

            HorizontalDivider(
                color = SettingsMuted.copy(alpha = 0.3f),
                modifier = Modifier.padding(vertical = 4.dp)
            )

            Text(
                text = "Snabbval:",
                style = MaterialTheme.typography.labelMedium,
                color = SettingsMuted
            )

            var selectAllFocused by remember { mutableStateOf(false) }
            OutlinedButton(
                onClick = {
                    selectedIds = allChannels.map { it.id }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { selectAllFocused = it.isFocused },
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(if (selectAllFocused) 2.dp else 1.dp, if (selectAllFocused) SettingsFocus else SettingsLine),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = if (selectAllFocused) SettingsFocus.copy(alpha = .14f) else Color.Transparent,
                    contentColor = SettingsMuted
                )
            ) {
                Text("Markera alla")
            }

            var clearFocused by remember { mutableStateOf(false) }
            OutlinedButton(
                onClick = { selectedIds = emptyList() },
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { clearFocused = it.isFocused },
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(if (clearFocused) 2.dp else 1.dp, if (clearFocused) SettingsFocus else SettingsLine),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = if (clearFocused) SettingsFocus.copy(alpha = 0.12f) else Color.Transparent,
                    contentColor = SettingsMuted
                )
            ) {
                Text("Avmarkera alla")
            }
        }, choices = {
            Text(
                text = "Välj kanaler (${allChannels.size} kanaler):",
                style = MaterialTheme.typography.bodyMedium,
                color = SettingsMuted
            )

            if (isLoading) {
                Box(
                    modifier = Modifier
                        .fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 280.dp),
                    modifier = Modifier
                        .fillMaxSize(),
                    state = listState,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(bottom = 8.dp)
                ) {
                    if (allChannels.isEmpty()) {
                        item {
                            Text(
                                text = "Inga kanaler hittades.",
                                color = SettingsMuted,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    }

                    items(allChannels, key = { it.id }) { channel ->
                        val isChecked = channel.id in selectedIds
                        var isFocused by remember { mutableStateOf(false) }

                        Surface(
                            onClick = {
                                selectedIds = if (isChecked) {
                                    selectedIds.filterNot { it == channel.id }
                                } else {
                                    selectedIds + channel.id
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(56.dp)
                                .onFocusChanged { isFocused = it.isFocused },
                            shape = MaterialTheme.shapes.medium,
                            border = settingsBorder(isFocused),
                            color = if (isFocused) SettingsFocus.copy(alpha = .14f) else SettingsPanel
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (isChecked) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                                    contentDescription = if (isChecked) "Favorit" else "Ej favorit",
                                    tint = if (isChecked) SettingsMint else SettingsMuted,
                                    modifier = Modifier.size(24.dp)
                                )
                                Spacer(modifier = Modifier.width(12.dp))

                                if (!channel.icon.isNullOrBlank()) {
                                    AsyncImage(
                                        model = channel.icon,
                                        contentDescription = null,
                                        modifier = Modifier.size(36.dp),
                                        contentScale = ContentScale.Fit
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                }

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = channel.title ?: "Okänd kanal",
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 14.sp
                                        ),
                                        color = Color.White,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (!channel.categoryName.isNullOrBlank()) {
                                        Text(
                                            text = channel.categoryName,
                                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                            color = SettingsMuted,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        })
    }
}
