package com.example.mmtv.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.mmtv.R

private val panel = Color(0xFF151B20)

@Composable
internal fun MobileLogin(vm: MediaViewModel, login: (String, String, String, String?) -> Unit) {
    var server by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    var agent by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf(false) }
    if (editing) AgentDialog(agent.orEmpty(), { editing = false }) { agent = it }
    val focus = LocalFocusManager.current
    val submit = {
        focus.clearFocus()
        visible = false
        if (!vm.loggingIn) login(server, user, password, agent)
    }
    val next = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Down) })
    val field = Modifier.fillMaxWidth()
    BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
        val compact = maxHeight < 500.dp
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Image(painterResource(R.drawable.mmtv_logo_wide), "MMTV",
                Modifier.width(190.dp).height(if (compact) 44.dp else 80.dp))
            Spacer(Modifier.height(if (compact) 8.dp else 20.dp))
            Column(
                Modifier.widthIn(max = 410.dp).fillMaxWidth().background(panel, RoundedCornerShape(22.dp)).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(server, { server = it }, field, singleLine = true,
                    label = { Text("Serveradress") }, keyboardActions = next,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = ImeAction.Next))
                OutlinedTextField(user, { user = it }, field, singleLine = true,
                    label = { Text("Användarnamn") }, keyboardActions = next,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next))
                OutlinedTextField(password, { password = it }, field, singleLine = true,
                    label = { Text("Lösenord") },
                    visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton({ visible = !visible }) {
                            Icon(if (visible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                if (visible) "Dölj lösenord" else "Visa lösenord")
                        }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }))
                vm.loginError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Button(submit, field.height(50.dp), enabled = !vm.loggingIn, shape = RoundedCornerShape(14.dp)) {
                    if (vm.loggingIn) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    else Text("Logga in", color = Color.Black)
                }
                TextButton({ editing = true }, Modifier.align(Alignment.CenterHorizontally)) {
                    Text(if (agent.isNullOrBlank()) "Avancerat – User-Agent" else "Avancerat – Anpassad User-Agent")
                }
            }
        }
    }
}

@Composable
internal fun MobileHeader(route: String?, navigate: (String) -> Unit, refresh: () -> Unit, play: () -> Unit) {
    Row(Modifier.fillMaxWidth().background(Color.Black).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Image(painterResource(R.drawable.mmtv_logo_wide), "MMTV",
            Modifier.weight(1f).height(48.dp).clickable { navigate("home") }.padding(vertical = 6.dp),
            alignment = Alignment.CenterStart)
        if (route == "home") IconButton(refresh) { Icon(Icons.Default.Sync, "Uppdatera Live-TV") }
        if (route == "live") IconButton(play) { Icon(Icons.Default.PlayArrow, "Spela Live-TV") }
        IconButton({ navigate("search") }) { Icon(Icons.Default.Search, "Sök") }
        IconButton({ navigate("settings") }) { Icon(Icons.Default.Settings, "Inställningar") }
    }
}

private val tabs = listOf(
    Triple("home", "Hem", Icons.Default.Home),
    Triple("live", "Live-TV", Icons.Default.LiveTv),
    Triple("movies", "Filmer", Icons.Default.Movie),
    Triple("series", "Serier", Icons.Default.VideoLibrary),
    Triple("favorites", "Favoriter", Icons.Default.Favorite)
)

@Composable
internal fun MobileTabs(route: String?, navigate: (String) -> Unit, home: FocusRequester) {
    Row(Modifier.fillMaxWidth().background(panel).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))) {
        tabs.forEach { (dest, name, icon) ->
            val selected = route == dest
            val tint = if (selected) MaterialTheme.colorScheme.primary else Color.LightGray
            BoxWithConstraints(Modifier.weight(1f).then(if (dest == "home") Modifier.focusRequester(home) else Modifier)
                .clickable { navigate(dest) }, contentAlignment = Alignment.Center) {
                val wide = maxWidth >= 112.dp * androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)
                val labelFits = maxWidth >= 56.dp * androidx.compose.ui.platform.LocalDensity.current.fontScale
                val content: @Composable () -> Unit = {
                    Icon(icon, if (labelFits) null else name, tint = tint, modifier = Modifier.size(22.dp))
                    if (labelFits) Text(name, color = tint, fontSize = 11.sp, lineHeight = 15.sp, maxLines = 1)
                }
                if (wide) Row(Modifier.height(48.dp), Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    Alignment.CenterVertically) { content() }
                else Column(Modifier.height(58.dp), Arrangement.Center, Alignment.CenterHorizontally) { content() }
            }
        }
    }
}
