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
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.mmtv.model.MediaType

@Composable
fun SyncCategoryDialog(viewModel: MediaViewModel) {
    var type by remember { mutableStateOf(MediaType.LIVE) }
    var selection by remember { mutableStateOf(MediaType.entries.associateWith { viewModel.selectedSyncCategories(it) }) }

    val firstFocus = remember { FocusRequester() }
    var initialFocus by remember { mutableStateOf(viewModel.isTvMode) }
    val listState = rememberLazyGridState()

    LaunchedEffect(type) {
        listState.scrollToItem(0)
    }

    val options = remember(viewModel.syncCategoryOptions, type) {
        viewModel.syncCategoryOptions[type].orEmpty().filter {
            !it.categoryId.isNullOrBlank()
        }
    }

    val ready = !viewModel.isLoadingSyncCategories && viewModel.syncSelectionError == null

    Dialog(
        onDismissRequest = viewModel::dismissSyncSelection,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        SelectionPanes(controls = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Checklist,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(28.dp)
                )
                Text(
                    text = "Välj kategorier",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = Color.White
                )
            }

            Text(
                text = "${options.size} kategorier · ${selection.values.sumOf { it.size }} valda totalt",
                style = MaterialTheme.typography.bodyMedium,
                color = SettingsMuted
            )

            // Flikar för medietyper (TV, Filmer, Serier)
            Text(
                text = "Välj sektion:",
                style = MaterialTheme.typography.labelMedium,
                color = SettingsMuted
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MediaType.entries.forEach { tab ->
                    var tabFocused by remember { mutableStateOf(false) }
                    val isSelected = tab == type
                    val count = selection[tab].orEmpty().size

                    FilterChip(
                        selected = isSelected,
                        onClick = { type = tab },
                        modifier = Modifier
                            .weight(1f)
                            .then(if (tab == MediaType.LIVE) Modifier.focusRequester(firstFocus)
                                .onGloballyPositioned {
                                    if (initialFocus && it.isAttached) {
                                        initialFocus = false
                                        firstFocus.requestFocus()
                                    }
                                } else Modifier)
                            .onFocusChanged { tabFocused = it.isFocused },
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = isSelected,
                            borderColor = if (tabFocused) SettingsFocus else SettingsLine,
                            selectedBorderColor = if (tabFocused) SettingsFocus else SettingsMint,
                            selectedBorderWidth = if (tabFocused) 2.dp else 1.dp,
                            borderWidth = if (tabFocused) 2.dp else 1.dp
                        ),
                        label = {
                            Text(
                                text = when (tab) {
                                    MediaType.LIVE -> "TV"
                                    MediaType.MOVIE -> "Film"
                                    MediaType.SERIES -> "Serie"
                                } + " ($count)",
                                fontSize = 12.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            var saveFocused by remember { mutableStateOf(false) }
            Button(
                enabled = ready && selection.values.any { it.isNotEmpty() },
                onClick = { viewModel.saveSyncSelection(selection) },
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { saveFocused = it.isFocused },
                shape = MaterialTheme.shapes.medium,
                border = if (saveFocused) BorderStroke(2.dp, SettingsFocus) else null,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (saveFocused) SettingsFocus else SettingsMint,
                    contentColor = SettingsBase,
                    disabledContainerColor = SettingsBase,
                    disabledContentColor = SettingsMuted
                )
            ) {
                Text("Spara och synka", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }

            if (!viewModel.requiresSyncSelection) {
                var cancelFocused by remember { mutableStateOf(false) }
                OutlinedButton(
                    onClick = viewModel::dismissSyncSelection,
                    modifier = Modifier
                        .fillMaxWidth()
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
            }

            HorizontalDivider(
                color = SettingsMuted.copy(alpha = 0.3f),
                modifier = Modifier.padding(vertical = 4.dp)
            )

            Text(
                text = "Snabbval för ${when(type) { MediaType.LIVE -> "TV"; MediaType.MOVIE -> "Film"; MediaType.SERIES -> "Serie" }}:",
                style = MaterialTheme.typography.labelMedium,
                color = SettingsMuted
            )

            var selectAllFocused by remember { mutableStateOf(false) }
            OutlinedButton(
                enabled = ready,
                onClick = {
                    val allTypeIds = viewModel.syncCategoryOptions[type].orEmpty().mapNotNull { it.categoryId }.toSet()
                    selection = selection + (type to allTypeIds)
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
                Text("Markera alla i sektion")
            }

            var clearFocused by remember { mutableStateOf(false) }
            OutlinedButton(
                enabled = ready,
                onClick = {
                    selection = selection + (type to emptySet())
                },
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
                Text("Rensa sektion")
            }
        }, choices = {
            Text(
                text = "Välj kategorier för ${when (type) { MediaType.LIVE -> "TV-Kanaler"; MediaType.MOVIE -> "Filmer"; MediaType.SERIES -> "Serier" }} (${options.size} finns):",
                style = MaterialTheme.typography.bodyMedium,
                color = SettingsMuted
            )

            if (viewModel.isLoadingSyncCategories) {
                Box(
                    modifier = Modifier
                        .fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        Text("Hämtar kategorier från servern...", color = SettingsMuted)
                    }
                }
            } else if (viewModel.syncSelectionError != null) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = viewModel.syncSelectionError ?: "Kunde inte hämta kategorier.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Button(onClick = viewModel::openSyncSelection) {
                            Text("Försök igen")
                        }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 300.dp),
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(bottom = 8.dp)
                ) {
                    if (ready && options.isEmpty()) {
                        item {
                            Text(
                                text = "Inga kategorier hittades.",
                                color = SettingsMuted,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    }

                    items(options, key = { it.categoryId!! }) { category ->
                        val id = category.categoryId!!
                        val isChecked = id in selection[type].orEmpty()
                        var isFocused by remember { mutableStateOf(false) }

                        Surface(
                            onClick = {
                                val current = selection[type].orEmpty()
                                selection = selection + (type to if (isChecked) current - id else current + id)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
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
                                    contentDescription = if (isChecked) "Vald" else "Inte vald",
                                    tint = if (isChecked) SettingsMint else SettingsMuted,
                                    modifier = Modifier.size(24.dp)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = category.title ?: id,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                    color = Color.White,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        })
    }
}
