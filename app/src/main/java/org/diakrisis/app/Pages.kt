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
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip19Bech32.entities.*
import java.time.*
import kotlinx.coroutines.*

@Composable
fun Pages(
    s: Shelf,
    reach: (Int) -> Unit,
    open: (Event) -> Unit,
    act: (Event, Int, String, String) -> Unit,
    remove: (LocalAction) -> Unit,
    feedback: (LocalAction) -> Unit = {},
) {
    val issue = requireNotNull(s.issue)
    val autoImages = androidx.compose.ui.platform.LocalContext.current.autoImages()
    key(issue.scheduled, issue.built) {
        val pager =
            rememberPagerState(initialPage = issue.position.coerceAtMost(s.cards.size)) {
                s.cards.size + 1
            }
        LaunchedEffect(pager) { snapshotFlow { pager.settledPage }.collect { reach(it) } }
        HorizontalPager(pager, Modifier.fillMaxSize(), verticalAlignment = Alignment.Top) { page ->
            if (page == s.cards.size) {
                val recap =
                    s.actions.filter {
                        it.editionId == issue.scheduled &&
                            s.cards.any { card -> card.id == it.target }
                    }
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Heading("You're caught up")
                    recap
                        .groupBy { it.target }
                        .forEach { (target, actions) ->
                            val note = s.events[target] ?: return@forEach
                            val labels =
                                actions
                                    .mapNotNull {
                                        when (it.kind) {
                                            7 -> "Reacted " + it.content
                                            9802 -> "Highlighted"
                                            30003 -> "Saved to " + it.listName()
                                            6,
                                            16 -> "Would boost"
                                            else -> null
                                        }
                                    }
                                    .distinct()
                            if (labels.isNotEmpty()) {
                                HorizontalDivider(Modifier.padding(vertical = 14.dp))
                                Text(
                                    labels.joinToString("  ·  "),
                                    color =
                                        if (MaterialTheme.colorScheme.background == Ink.abyss)
                                            Ink.halo
                                        else Ink.midnight,
                                )
                                ProfileName(s, note.pubKey, Modifier.padding(vertical = 5.dp))
                                ContentGate(note) {
                                    Text(
                                        s.readable(note.title.ifBlank { note.content }),
                                        maxLines = 4,
                                        overflow =
                                            androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    )
                                    actions
                                        .filter { it.kind == 9802 }
                                        .forEach {
                                            Text(
                                                "“" + it.content + "”",
                                                fontStyle = FontStyle.Italic,
                                            )
                                        }
                                }
                            }
                        }
                }
            } else {
                val card = s.cards[page]
                val event = s.events[card.id]
                if (event == null) {
                    Column(Modifier.padding(24.dp)) {
                        Heading("This item is unavailable")
                        Text("The saved copy is missing. Swipe left to continue.")
                    }
                    return@HorizontalPager
                }
                var why by remember { mutableStateOf(false) }

                val actions = s.actions.filter { it.target == card.id }
                MaterialTheme(colorScheme = Ink.vigil) {
                    Surface(
                        Modifier.fillMaxSize(),
                        shape = MaterialTheme.shapes.large,
                        color = Ink.void,
                    ) {
                        Column(
                            Modifier.padding(18.dp).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                "${page+1} / ${s.cards.size}" +
                                    (if (card.window) "  ·  Window" else "") +
                                    if (card.rolled) "  ·  Carried over" else "",
                                color = Ink.theotokos,
                            )
                            ProfileName(s, event.pubKey)
                            ContentGate(event) {
                                if (event.kind == 30023) {
                                    Heading(event.title)
                                    Text(
                                        s.readable(event.tag("summary").ifBlank { event.content })
                                            .take(250)
                                    )
                                    Button({ open(event) }) { Text("Read article") }
                                } else {
                                    Conversation(event, s)
                                    NoteBody(
                                        event.content,
                                        s,
                                        autoImages &&
                                            page == pager.settledPage &&
                                            !event.sensitive(),
                                        declaredImages(event.tags),
                                    )
                                }
                                if (event.kind == 1)
                                    LinkPreviews(
                                        event.content,
                                        page == pager.settledPage,
                                        event.sensitive(),
                                        declaredImages(event.tags),
                                    )
                                NoteActions(event, actions, remove, act)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton({ why = !why }) { Text("Why this is here") }
                                Spacer(Modifier.weight(1f))
                                FeedbackButton(event, card, s, feedback, remove)
                            }
                            if (why) {
                                ProfileName(s, event.pubKey)
                                if (card.rolled)
                                    Text(
                                        "You didn’t reach this card in the last reading list. It carries over once."
                                    )
                                val legacy = "From your follows or a starter pack."
                                if (card.why.startsWith(legacy)) {
                                    val source = s.sources.describe(event.pubKey)
                                    Text(
                                        if (source.isBlank()) "The original source wasn’t recorded."
                                        else "Current follow source · $source"
                                    )
                                    Text(
                                        "Published " +
                                            Instant.ofEpochSecond(event.createdAt)
                                                .atZone(ZoneId.systemDefault())
                                                .format(
                                                    java.time.format.DateTimeFormatter.ofPattern(
                                                        "MMM d, yyyy HH:mm"
                                                    )
                                                )
                                    )
                                }
                                val reason = card.why.removePrefix(legacy).trim()
                                if (reason.isNotBlank()) Text(reason)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun NoteActions(
    event: Event,
    actions: List<LocalAction>,
    remove: (LocalAction) -> Unit,
    act: (Event, Int, String, String) -> Unit,
) {
    var choose by remember(event.id) { mutableStateOf(false) }
    var list by remember(event.id) { mutableStateOf("Later") }
    val saves = actions.filter { it.kind == 30003 }
    val saved = saves.map { it.listName() }
    val reaction = actions.firstOrNull { it.kind == 7 }
    val boost = actions.firstOrNull { it.kind == 6 || it.kind == 16 }
    HorizontalDivider()
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Act(if (reaction == null) "React ♥" else "Undo " + reaction.content, reaction != null) {
            if (reaction == null) act(event, 7, "❤", "") else remove(reaction)
        }
        Act(if (saved.isEmpty()) "Save to list" else "Saved", saved.isNotEmpty()) {
            choose = !choose
        }
        Act(if (boost == null) "Would boost" else "Undo boost", boost != null) {
            if (boost == null) act(event, if (event.kind == 1) 6 else 16, "", "") else remove(boost)
        }
    }
    saves.forEach { item ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Saved to " + item.listName(), Modifier.weight(1f))
            TextButton({ remove(item) }) { Text("Undo save") }
        }
    }
    if (choose) {
        OutlinedTextField(
            list,
            { list = it },
            Modifier.fillMaxWidth(),
            label = { Text("Private list name") },
            singleLine = true,
        )
        Row {
            Button(
                {
                    act(event, 30003, "", list.trim())
                    choose = false
                },
                enabled = list.isNotBlank() && list.trim() !in saved,
            ) {
                Text("Save")
            }
            TextButton({ choose = false }) { Text("Cancel") }
        }
    }
    Text(
        "Private in Library. Would boost keeps a shortlist without reposting.",
        style = MaterialTheme.typography.bodySmall,
    )
}

fun feedbackLabel(a: LocalAction, s: Shelf): String =
    when (a.source) {
        Reason.Author.name -> "Less from " + s.name(a.content)
        Reason.Curator.name -> "Less recommended by " + s.name(a.content)
        Reason.Topic.name -> "Less about " + a.content
        Reason.Seen.name -> "Already seen"
        else -> "Fewer similar posts"
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedbackButton(
    event: Event,
    card: Card,
    s: Shelf,
    save: (LocalAction) -> Unit,
    remove: (LocalAction) -> Unit,
) {
    val existing = s.actions.find { it.kind == LESS && it.target == event.id }
    var show by remember(event.id) { mutableStateOf(false) }
    if (existing != null) {
        TextButton({ remove(existing) }) { Text("Undo feedback") }
        return
    }
    TextButton({ show = true }) { Text("👎 Fewer") }
    if (show)
        ModalBottomSheet(onDismissRequest = { show = false }) {
            Column(Modifier.padding(horizontal = 20.dp).verticalScroll(rememberScrollState())) {
                Heading("What should appear less often?")
                Text("Private to this device. Applies to future lists. Undo in Library → Feedback.")
                fun choose(reason: Reason, value: String = "") {
                    save(less(event.id, reason, value))
                    show = false
                }
                if (!event.sensitive()) {
                    val terms =
                        remember(event.id) {
                            (event.values("t").take(12).map { it.lowercase().take(32) } +
                                    topics(event.content))
                                .filter { it.isNotBlank() }
                                .distinct()
                                .take(6)
                        }
                    if (terms.size >= 2 || templateShape(event.content) != null)
                        TextButton({ choose(Reason.Format) }) { Text("Posts like this") }
                    if (terms.isNotEmpty()) {
                        Text("This topic")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            terms.forEach { term ->
                                AssistChip({ choose(Reason.Topic, term) }, { Text(term) })
                            }
                        }
                    }
                }
                TextButton({ choose(Reason.Author, event.pubKey) }) {
                    Text("This author · " + s.name(event.pubKey))
                }
                card.curator?.let { key ->
                    TextButton({ choose(Reason.Curator, key) }) {
                        Text("This curator · " + s.name(key))
                    }
                }
                TextButton({ choose(Reason.Seen) }) { Text("I’ve seen this already") }
                TextButton({ show = false }) { Text("Cancel") }
            }
        }
}
