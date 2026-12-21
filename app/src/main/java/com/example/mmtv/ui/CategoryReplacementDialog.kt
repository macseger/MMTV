package com.example.mmtv.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import com.example.mmtv.api.CategoryPlan
import com.example.mmtv.model.MediaType

private val MediaType.section: String
    get() = when (this) {
        MediaType.LIVE -> "TV"
        MediaType.MOVIE -> "Film"
        MediaType.SERIES -> "Serier"
    }

@Composable
internal fun CategoryReplacementDialog(
    plans: List<CategoryPlan>,
    cancel: () -> Unit,
    confirm: (Map<MediaType, Map<String, String>>) -> Unit
) {
    val steps = remember(plans) { plans.flatMap { plan -> plan.missing.keys.map { plan to it } } }
    val choices = remember(plans) { mutableStateMapOf<Pair<MediaType, String>, String>() }
    var index by remember(plans) { mutableIntStateOf(0) }
    val review = index == steps.size
    val first = remember { FocusRequester() }
    val approve = remember { FocusRequester() }
    AlertDialog(
        modifier = Modifier.settingsDialogFrame(),
        onDismissRequest = cancel,
        title = { Text(if (review) "Granska ersättningar" else "Ersätt kategori · ${index + 1} av ${steps.size}") },
        text = {
            key(index) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (review) {
                        Text("Kontrollera valen. Tryck på en rad för att ändra den. Den gamla servern är fortfarande aktiv.")
                        LazyColumn(Modifier.heightIn(max = 280.dp)) {
                            itemsIndexed(steps) { row, (plan, id) ->
                                val selected = choices.getValue(plan.type to id)
                                TextButton(onClick = { index = row }, modifier = Modifier.fillMaxWidth().settingsFocusRing()) {
                                    Text("${plan.type.section} · ${plan.missing[id]} → ${plan.unused[selected]} ($selected)")
                                }
                            }
                        }
                    } else {
                        val (plan, id) = steps[index]
                        val key = plan.type to id
                        val available = remember(index) {
                            val used = choices.filterKeys { it.first == plan.type && it != key }.values.toSet()
                            plan.unused.filterKeys { it !in used }.entries.sortedBy { it.value.lowercase() }
                        }
                        Text("${plan.type.section} · ${plan.missing[id]} ($id)", style = MaterialTheme.typography.titleMedium)
                        Text("Ingen säker matchning hittades. Välj motsvarande kategori på den nya servern.")
                        LazyColumn(Modifier.heightIn(max = 280.dp)) {
                            itemsIndexed(available, key = { _, option -> option.key }) { row, option ->
                                OutlinedButton(
                                    onClick = {
                                        choices[key] = option.key
                                        index = if (choices.size == steps.size) steps.size else index + 1
                                    },
                                    modifier = Modifier.fillMaxWidth().settingsFocusRing().then(
                                        if (row == 0) Modifier.focusRequester(first) else Modifier
                                    )
                                ) {
                                    Text("${option.value} (${option.key})")
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (review) {
                Button(modifier = Modifier.settingsFocusRing().focusRequester(approve), onClick = {
                    confirm(plans.associate { plan ->
                        plan.type to plan.missing.keys.associateWith { choices.getValue(plan.type to it) }
                    })
                }) { Text("Bekräfta och fortsätt") }
            } else if (index > 0) {
                TextButton(modifier = Modifier.settingsFocusRing(), onClick = { index-- }) { Text("Föregående") }
            }
            LaunchedEffect(index) {
                withFrameNanos { }
                if (review) approve.requestFocus() else first.requestFocus()
            }
        },
        dismissButton = { TextButton(modifier = Modifier.settingsFocusRing(), onClick = cancel) { Text("Avbryt") } }
    )
}
