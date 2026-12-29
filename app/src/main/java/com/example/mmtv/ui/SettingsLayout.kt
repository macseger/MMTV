package com.example.mmtv.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val SettingsBase = Color(0xFF141B24)
internal val SettingsPanel = Color(0xFF202830)
internal val SettingsFocus = Color(0xFF20C9F5)
internal val SettingsMint = Color(0xFF65D6C1)
internal val SettingsMuted = Color(0xFFAEBAC7)
internal val SettingsLine = Color.White.copy(alpha = 0.11f)
private val Warning = Color(0xFFFFC58C)
private val Shape = RoundedCornerShape(12.dp)
private val palette = darkColorScheme(
    primary = SettingsFocus, onPrimary = SettingsBase,
    secondary = SettingsMint, secondaryContainer = SettingsMint.copy(alpha = .2f),
    onSecondaryContainer = SettingsMint, background = SettingsBase,
    surface = SettingsPanel, surfaceContainerHigh = SettingsPanel,
    onSurface = Color.White, onSurfaceVariant = SettingsMuted,
    outline = SettingsMuted, error = Warning, surfaceTint = Color.Transparent
)

@Composable
internal fun SettingsTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = palette, content = content)
}

internal enum class SettingsPage(val title: String, val icon: ImageVector) {
    CONTENT("Innehåll", Icons.Default.VideoLibrary),
    SYNC("Synkronisering", Icons.Default.Sync),
    PLAYBACK("Uppspelning", Icons.Default.PlayCircle),
    PICTURE("Bild och videokvalitet", Icons.Default.Tv),
    SYSTEM("System och konto", Icons.Default.Settings),
    ABOUT("Om appen", Icons.Default.Info)
}

internal fun settingsBorder(focused: Boolean) =
    BorderStroke(if (focused) 2.dp else 1.dp, if (focused) SettingsFocus else SettingsLine)

internal fun Modifier.settingsFocusRing() = composed {
    var focused by remember { mutableStateOf(false) }
    onFocusChanged { focused = it.isFocused }
        .border(2.dp, if (focused) SettingsFocus else Color.Transparent, Shape)
}

@Composable
private fun PageButton(page: SettingsPage, selected: Boolean, wide: Boolean,
                       modifier: Modifier, select: () -> Unit, open: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Surface(
        modifier = modifier.semantics { this.selected = selected }.onFocusChanged {
            focused = it.isFocused
            if (wide && focused) select()
        },
        onClick = open,
        color = if (selected) SettingsMint.copy(alpha = .12f) else SettingsPanel,
        shape = Shape, border = settingsBorder(focused)
    ) {
        Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(page.icon, null, Modifier.size(20.dp),
                tint = if (focused) SettingsFocus else if (selected) SettingsMint else SettingsMuted)
            Text(page.title, color = if (selected) SettingsMint else Color.White,
                fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
internal fun SettingsLayout(tv: Boolean, content: @Composable (SettingsPage) -> Unit) {
    if (com.example.mmtv.BuildConfig.IS_DEV) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsPage.entries.forEach { section ->
                key(section) {
                    Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(section.icon, null, tint = SettingsFocus)
                        Text(section.title, color = Color.White, fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.titleLarge)
                    }
                    content(section)
                }
            }
        }
        return
    }
    var page by rememberSaveable { mutableStateOf(SettingsPage.CONTENT) }
    val pages = SettingsPage.entries
    val menu = remember { SettingsPage.entries.associateWith { FocusRequester() } }
    val pane = remember { FocusRequester() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = tv && maxWidth >= 660.dp
        var enter by remember(wide) { mutableStateOf(wide) }
        val panel: @Composable (Modifier) -> Unit = { modifier ->
            key(page) {
                Column(modifier
                    .onPreviewKeyEvent {
                        if (wide && it.key == Key.DirectionLeft && it.type == KeyEventType.KeyDown) {
                            menu.getValue(page).requestFocus()
                            true
                        } else false
                    }
                    .focusRequester(pane)
                    .verticalScroll(rememberScrollState()).padding(bottom = 36.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(page.title, color = Color.White, fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(vertical = 5.dp))
                    content(page)
                }
            }
        }
        if (wide) {
            Row(Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                Column(Modifier.width(232.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Inställningar", color = SettingsMuted, style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(start = 4.dp, top = 6.dp, bottom = 8.dp))
                    pages.forEach { item ->
                        val target = menu.getValue(item)
                        PageButton(item, page == item, true, Modifier.fillMaxWidth()
                            .focusRequester(target)
                            .focusProperties { right = pane }
                            .onGloballyPositioned {
                                if (enter && item == page && it.isAttached) {
                                    enter = false
                                    target.requestFocus()
                                }
                            },
                            select = { page = item },
                            open = { if (page == item) pane.requestFocus() else page = item })
                    }
                }
                panel(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    pages.forEach { item ->
                        PageButton(item, page == item, false, Modifier, {}, { page = item })
                    }
                }
                panel(Modifier.fillMaxWidth().weight(1f))
            }
        }
    }
}

@Composable
internal fun SectionHeader(title: String) {
    Text(title, color = SettingsMint, fontWeight = FontWeight.SemiBold,
        style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp, start = 2.dp))
}

@Composable
internal fun SettingsAction(
    title: String, modifier: Modifier = Modifier, subtitle: String, icon: ImageVector,
    value: String? = null, isDestructive: Boolean = false, isLoading: Boolean = false,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val accent = if (focused) SettingsFocus else if (isDestructive) Warning else SettingsMint
    Surface(onClick = onClick, modifier = modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused },
        color = SettingsPanel, border = settingsBorder(focused), shape = Shape) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (isLoading) CircularProgressIndicator(Modifier.size(22.dp), color = SettingsMint, strokeWidth = 2.dp)
            else Icon(icon, null, Modifier.size(22.dp), tint = accent)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, color = Color.White, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold)
                Text(subtitle, color = SettingsMuted, fontSize = 12.sp, lineHeight = 16.sp)
            }
            if (value != null) {
                Text(value, Modifier.background(accent.copy(alpha = .1f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 9.dp, vertical = 5.dp), color = accent,
                    fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
            } else Icon(Icons.AutoMirrored.Filled.ArrowForwardIos, null, Modifier.size(13.dp), tint = SettingsMuted)
        }
    }
}

@Composable
internal fun SelectionPanes(controls: @Composable ColumnScope.() -> Unit,
                            choices: @Composable ColumnScope.() -> Unit) {
    SettingsTheme {
        Surface(Modifier.fillMaxSize().padding(12.dp), color = SettingsBase,
            shape = RoundedCornerShape(18.dp), border = settingsBorder(false)) {
            BoxWithConstraints(Modifier.fillMaxSize().padding(12.dp)) {
                val controlPane: @Composable (Modifier) -> Unit = { modifier ->
                    Column(modifier.background(SettingsPanel, Shape)
                        .verticalScroll(rememberScrollState()).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp), content = controls)
                }
                if (maxWidth >= 600.dp) {
                    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        controlPane(Modifier.width(330.dp).fillMaxHeight())
                        Column(Modifier.weight(1f).fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(8.dp), content = choices)
                    }
                } else {
                    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        controlPane(Modifier.fillMaxWidth().weight(.43f))
                        Column(Modifier.fillMaxWidth().weight(.57f),
                            verticalArrangement = Arrangement.spacedBy(8.dp), content = choices)
                    }
                }
            }
        }
    }
}

internal fun Modifier.settingsDialogFrame() = border(1.dp, SettingsLine, RoundedCornerShape(28.dp))
