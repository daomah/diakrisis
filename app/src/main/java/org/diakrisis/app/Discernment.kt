package org.diakrisis.app

import android.content.*
import androidx.activity.compose.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.pager.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import androidx.core.content.edit
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip19Bech32.entities.*
import java.time.*
import kotlinx.coroutines.*

@Composable
fun Discernment(
    s: Shelf,
    open: (Event) -> Unit,
    delete: (LocalAction) -> Unit,
    save: (LocalAction) -> Unit,
    change: (List<String>, String, Boolean) -> Unit,
    rename: (String, String) -> Unit = { _, _ -> },
) {
    val categories =
        listOf(
            "Later",
            "Completed",
            "Lists",
            "Highlights",
            "Would boost",
            "Reactions",
            "Follows",
            "Curators",
            "Feedback",
        )
    var category by remember { mutableStateOf("Later") }
    val filtered =
        s.actions.filter {
            when (category) {
                "Later" -> it.kind == 30003 && it.listName() == "Later" && !it.completed
                "Completed" -> it.kind == 30003 && it.completed && it.listName() == "Later"
                "Lists" -> it.kind == 30003 && it.listName() != "Later"
                "Highlights" -> it.kind == 9802
                "Would boost" -> it.kind == 6 || it.kind == 16
                "Reactions" -> it.kind == 7
                "Curators" -> it.kind == TRUST
                "Feedback" -> it.kind == LESS
                else -> it.kind == 30000
            }
        }
    Heading("Library")
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        categories.forEach { name ->
            FilterChip(category == name, { category = name }, { Text(name) })
        }
    }
    var selected by remember { mutableStateOf<Source?>(null) }
    val active = selected?.takeIf { it in s.sources.members }
    val visible = s.sources.members[active]?.intersect(s.follows) ?: s.follows
    if (category == "Follows" && s.sources.members.isNotEmpty()) {
        Text("Filter by follow source")
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            FilterChip(active == null, { selected = null }, { Text("All") })
            s.sources.members.forEach { (source, keys) ->
                FilterChip(
                    active == source,
                    { selected = source },
                    { Text(source.title + " · " + keys.size) },
                )
            }
        }
    }
    val count = if (category == "Follows") visible.size else filtered.size
    if (category != "Completed")
        Text(if (count == 1) "1 private entry" else "$count private entries")
    LazyColumn {
        if (category == "Completed") {
            item {
                Heading("Finished reading lists")
                if (s.finished.isEmpty())
                    Text(
                        "Lists appear here when you reach “You’re caught up.” Earlier versions didn’t keep past lists."
                    )
            }
            items(s.finished, key = { it.built }) { FinishedRow(it, s, open) }
            item {
                Heading("Done in Later")
                if (filtered.isEmpty()) Text("Items you mark Done in Later appear here.")
            }
        }
        if (category == "Follows") {
            items(visible.toList(), key = { it }) { key ->
                Text(s.sources.describe(key), style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ProfileName(s, key, Modifier.weight(1f))
                    TextButton({ change(listOf(key), "manual", true) }) { Text("Unfollow") }
                }
            }
        }
        if (category != "Completed" && filtered.isEmpty() && count == 0)
            item {
                Text(
                    when (category) {
                        "Later" -> "Your reading queue is empty."
                        "Lists" -> "Save to a named list to see it here. Later has its own tab."
                        else -> "No entries yet."
                    }
                )
            }
        items(filtered, key = { it.localId }) { a ->
            val note = s.events[a.target]
            if (a.kind == TRUST || a.kind == LESS) {
                HorizontalDivider()
                if (a.kind == TRUST) {
                    ProfileName(s, a.target)
                    if (a.content.isNotBlank()) Text(a.content)
                } else {
                    Text(feedbackLabel(a, s))
                    if (note != null) ContentGate(note) { Text(s.readable(note.content).take(160)) }
                }
                TextButton({ delete(a) }) {
                    Text(if (a.kind == TRUST) "Remove trust" else "Undo feedback")
                }
                return@items
            }
            var edit by remember { mutableStateOf(false) }
            var text by
                remember(a) { mutableStateOf(if (a.kind == 30003) a.listName() else a.content) }
            HorizontalDivider()
            if (a.kind == 30000) Text(a.source + " · " + a.target.take(16))
            if (category == "Lists") Text(a.listName(), fontWeight = FontWeight.Bold)
            ContentGate(note) {
                if (a.kind == 9802 || a.kind == 7)
                    Text(a.content, style = MaterialTheme.typography.titleMedium)
                if (note != null) {
                    ProfileName(s, note.pubKey)
                    Conversation(note, s)
                    if (note.kind == 1) NoteBody(note.content, s)
                    else Text(s.readable(note.title.ifBlank { note.content }), maxLines = 6)
                }
                Row {
                    if (note?.kind == 30023) TextButton({ open(note) }) { Text("Read") }
                    if (a.kind in listOf(30003, 9802, 7))
                        TextButton({ edit = !edit }) { Text("Edit") }
                    if (a.kind == 30000)
                        TextButton({
                            change(a.target.split(","), "manual", a.source.startsWith("add:"))
                        }) {
                            Text("Reverse")
                        }
                }
                if (edit) {
                    OutlinedTextField(text, { text = it })
                    if (category == "Lists")
                        TextButton(
                            {
                                rename(a.listId(), text.trim())
                                edit = false
                            },
                            enabled = text.isNotBlank() && text.trim() != "Later",
                        ) {
                            Text("Rename entire list")
                        }
                    Button(
                        {
                            if (a.kind == 30003) {
                                save(a.named(text.trim()).copy(completed = false))
                            } else save(a.copy(content = text, quoteStart = null, quoteEnd = null))
                            edit = false
                        },
                        enabled = text.isNotBlank(),
                    ) {
                        Text("Apply")
                    }
                }
            }
            Row {
                if (category == "Later" || category == "Completed")
                    TextButton({ save(a.copy(completed = !a.completed)) }) {
                        Text(if (a.completed) "Restore" else "Done")
                    }
                TextButton({ delete(a) }) { Text("Delete") }
            }
        }
    }
}

@Composable
private fun FinishedRow(list: FinishedList, s: Shelf, open: (Event) -> Unit) {
    val c = androidx.compose.ui.platform.LocalContext.current
    var expanded by remember(list.built) { mutableStateOf(false) }
    val ids = remember(list.ids) { list.ids.split(",") }
    val label = if (list.testList) "Test list" else "Reading list"
    HorizontalDivider()
    TextButton({ expanded = !expanded }) {
        Text("${if(expanded) "▾" else "▸"} $label · ${localStamp(list.built)} · ${ids.size} cards")
    }
    if (expanded) {
        val available by
            produceState<Map<String, Event>?>(null, list.built) {
                value =
                    withContext(Dispatchers.IO) {
                        Library.open(c).store().related(ids).associateBy { it.id }
                    }
            }
        val posts = available
        if (posts == null) Text("Reading local copies…")
        else {
            if (posts.size < ids.size) Text("Some cards are no longer cached.")
            ids.forEachIndexed { index, id ->
                val note = posts[id] ?: return@forEachIndexed
                key(id) {
                    ProfileName(s, note.pubKey, prefix = "${index+1}. ")
                    ContentGate(note) {
                        if (note.kind == 30023)
                            TextButton({ open(note) }) {
                                Text(note.title.ifBlank { "Read article" })
                            }
                        else Text(s.readable(note.content), Modifier.padding(bottom = 12.dp))
                    }
                }
            }
        }
    }
}
