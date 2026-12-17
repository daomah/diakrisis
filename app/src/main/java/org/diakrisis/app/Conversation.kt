package org.diakrisis.app

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip10Notes.TextNoteEvent
import kotlinx.coroutines.*

// NIP-10 marked root and parent take priority. Legacy positional e tags may be citations.
fun Event.conversationIds(): List<String> {
    if (kind != 1 || tags.none { it.firstOrNull() == "e" }) return emptyList()
    val note = this as? TextNoteEvent ?: TextNoteEvent(id, pubKey, createdAt, tags, content, sig)
    val refs =
        note
            .markedReplyTos()
            .ifEmpty {
                val citations =
                    references(content).filterNot { it.profile }.map { it.hex }.toSet() +
                        values("q")
                note.unmarkedReplyTos().filterNot { it in citations }
            }
            .filter { it != id && pubkeyPattern.matches(it) }
    return listOfNotNull(refs.firstOrNull(), refs.lastOrNull()).distinct()
}

fun Event.standalone() = kind == 30023 || (kind == 1 && conversationIds().isEmpty())

@Composable
fun Conversation(note: Event, s: Shelf) {
    val ids = remember(note.id) { note.conversationIds() }
    if (ids.isEmpty()) return
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var expanded by remember(note.id) { mutableStateOf(false) }
    var loading by remember(note.id) { mutableStateOf(false) }
    var fetched by remember(note.id) { mutableStateOf(emptyMap<String, Event>()) }
    val missing = ids.filterNot { it in s.events || it in fetched }
    fun expand() {
        expanded = true
        if (missing.isEmpty() || loading) return
        scope.launch {
            loading = true
            try {
                val results =
                    withContext(Dispatchers.IO) {
                        Relays(context, Library.open(context).store()).use {
                            it.conversation(missing)
                        }
                    }
                fetched = fetched + results.associateBy { it.id }
            } catch (e: Exception) {
                ensureActive()
            } finally {
                loading = false
            }
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TextButton({ if (expanded) expanded = false else expand() }) {
            Text(if (expanded) "Hide conversation" else "Reply · Show conversation")
        }
        if (expanded) {
            ids.forEachIndexed { i, key ->
                val related = s.events[key] ?: fetched[key]
                if (related != null) {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            ProfileName(
                                s,
                                related.pubKey,
                                prefix =
                                    if (i == 0 && ids.size > 1) "Thread started by "
                                    else "In reply to ",
                                color = MaterialTheme.colorScheme.primary,
                            )
                            ContentGate(related) { Text(profileText(s, related.content)) }
                        }
                    }
                }
            }
            if (loading) Text("Loading conversation…")
            else if (missing.isNotEmpty())
                TextButton({ expand() }) { Text("Missing context · Retry") }
        }
    }
}
