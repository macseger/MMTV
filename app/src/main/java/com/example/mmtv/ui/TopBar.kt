package com.example.mmtv.ui

import com.example.mmtv.R
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun TopBar(
    onNavigate: (String) -> Unit,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onLiveTvClick: () -> Unit = { onNavigate("live") },
    modifier: Modifier = Modifier,
    homeModifier: Modifier = Modifier,
    liveTvFocusRequester: FocusRequester? = null,
    onRefreshTv: (() -> Unit)? = null
) {
    var focusedItem by remember { mutableStateOf<String?>(null) }
    
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        Color.Black.copy(alpha = 0.9f),
                        Color.Black.copy(alpha = 0.5f),
                        Color.Transparent
                    )
                )
            )
            .padding(horizontal = 48.dp, vertical = 16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            // Navigation Items
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(24.dp)
            ) {
                // App Logo or Name
                Image(
                    painter = painterResource(id = R.drawable.mmtv_logo_wide),
                    contentDescription = "MMTV",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .width(110.dp)
                        .height(36.dp)
                        .padding(end = 16.dp)
                )

                TopBarItem("SÖK", Icons.Default.Search, focusedItem == "search") {
                    focusedItem = "search"
                    onNavigate("search")
                }
                TopBarItem(
                    title = "HEM", 
                    icon = Icons.Default.Home, 
                    isFocusedManually = focusedItem == "home",
                    modifier = homeModifier
                ) {
                    focusedItem = "home"
                    onNavigate("home")
                }
                TopBarItem(
                    title = "LIVE TV", 
                    icon = Icons.Default.LiveTv, 
                    isFocusedManually = focusedItem == "live",
                    modifier = if (liveTvFocusRequester != null) Modifier.focusRequester(liveTvFocusRequester) else Modifier
                ) {
                    focusedItem = "live"
                    onLiveTvClick()
                }
                TopBarItem("CATCH-UP", Icons.Default.History, focusedItem == "catchup") {
                    focusedItem = "catchup"
                    onNavigate("catchup")
                }
                TopBarItem("PPV TV", Icons.Default.Sports, focusedItem == "ppv") {
                    focusedItem = "ppv"
                    onNavigate("ppv")
                }
                TopBarItem("FILMER", Icons.Default.Movie, focusedItem == "movies") {
                    focusedItem = "movies"
                    onNavigate("movies")
                }
                TopBarItem("SERIER", Icons.Default.Tv, focusedItem == "series") {
                    focusedItem = "series"
                    onNavigate("series")
                }
            }

            // The two unweighted groups keep their original positions and measure first.
            if (onRefreshTv != null) {
                BoxWithConstraints(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    val label = "Uppdatera Live-TV"
                    val style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.Bold, fontSize = 10.sp
                    )
                    val width = rememberTextMeasurer().measure(label, style, maxLines = 1).size.width
                    val required = with(LocalDensity.current) { maxOf(width, 34.dp.roundToPx()) + 2 * 2.dp.roundToPx() }
                    if (constraints.maxWidth >= required) {
                        TopBarItem(
                            title = label,
                            icon = Icons.Default.Sync,
                            isFocusedManually = false,
                            focusOnlyLabel = true,
                            onClick = onRefreshTv
                        )
                    }
                }
            }

            // Settings/Profile on the right
            TopBarItem("INSTÄLLNINGAR", Icons.Default.Settings, focusedItem == "settings") {
                focusedItem = "settings"
                onNavigate("settings")
            }
        }
    }
}

@Composable
private fun TopBarItem(
    title: String,
    icon: ImageVector,
    isFocusedManually: Boolean,
    focusOnlyLabel: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var isFocused by remember { mutableStateOf(false) }
    val accent = if (focusOnlyLabel) Color(0xFF20C9F5) else MaterialTheme.colorScheme.primary
    val contentColor = if (isFocused || isFocusedManually) {
        accent
    } else {
        Color.White.copy(alpha = 0.7f)
    }

    Column(
        modifier = modifier
            .onFocusChanged { isFocused = it.isFocused }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = if (focusOnlyLabel) 2.dp else 8.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = icon,
            contentDescription = title,
            modifier = Modifier.size(24.dp),
            tint = contentColor
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (isFocused || focusOnlyLabel) FontWeight.Bold else FontWeight.Normal,
                fontSize = 10.sp
            ),
            color = if (focusOnlyLabel && !isFocused) Color.Transparent else contentColor
        )
        
        // Indicator for active/focused state
        Box(
            modifier = Modifier
                .padding(top = 4.dp)
                .width(34.dp)
                .height(4.dp)
                .background(
                    if (isFocused) accent else Color.Transparent,
                    RoundedCornerShape(50)
                )
        )
    }
}
