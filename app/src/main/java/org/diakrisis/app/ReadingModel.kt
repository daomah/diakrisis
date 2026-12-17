package org.diakrisis.app

import android.app.Application
import android.content.Context
import androidx.compose.runtime.*
import androidx.lifecycle.*
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip19Bech32.entities.NPub
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.*
import org.json.JSONObject

enum class Screen {
    Reading,
    Packs,
    Library,
    Settings,
    Setup,
}

data class Shelf(
    val events: Map<String, Event>,
    val follows: Set<String>,
    val actions: List<LocalAction>,
    val issue: Issue?,
    val cards: List<Card>,
    val packs: List<Event>,
    val profiles: Map<String, JSONObject>,
    val sources: Sources = Sources(),
    val finished: List<FinishedList> = emptyList(),
) {
    fun name(key: String) =
        listOf("display_name", "displayName", "name").firstNotNullOfOrNull { field ->
            profiles[key]
                ?.optString(field)
                ?.trim()
                ?.takeIf { it.isNotEmpty() && it != "null" && !it.startsWith("npub1", true) }
                ?.take(60)
        }
            ?: if (pubkeyPattern.matches(key))
                NPub.create(key).let { it.take(9) + "…" + it.takeLast(4) }
            else key.take(12)
}

fun Store.snapshot(c: Context): Shelf {
    val base =
        kept().decode() + packs() + if (current() == null) recent(40).decode() else emptyList()
    val refs = base.flatMap { references(it.content) }
    val related =
        related(
            refs.filterNot { it.profile }.map { it.hex } + base.flatMap { it.conversationIds() }
        )
    val posts = base + related
    val people =
        slots().mapNotNull { it.card.curator } +
            actions().trusted().toList() +
            posts.map { it.pubKey } +
            posts.filter { it.kind in packKinds }.flatMap { it.members() } +
            (refs + related.flatMap { references(it.content) }).filter { it.profile }.map { it.hex }
    val events = posts + authored(listOf(0), people)
    val latest = events.latest()
    val seeds = c.starters().map { it.aTag() }
    val rows = follows()
    return Shelf(
        events.associateBy { it.id },
        rows.map { it.pubkey }.toSet(),
        actions(),
        current(),
        slots().map { it.card },
        latest
            .filter { it.kind in packKinds && it.members().isNotEmpty() }
            .sortedByDescending { it.address in seeds },
        latest
            .filter { it.kind == 0 }
            .associate {
                it.pubKey to (runCatching { JSONObject(it.content) }.getOrNull() ?: JSONObject())
            },
        sources(c, rows, latest.filter { it.kind in packKinds }),
        finished(),
    )
}

class ReadingModel(private val app: Application) : AndroidViewModel(app) {
    val db = Library.open(app).store()
    var shelf by mutableStateOf<Shelf?>(null)
        private set

    val pack = mutableStateOf<Event?>(null)
    val article = mutableStateOf<Event?>(null)
    var tab = mutableStateOf(Screen.Reading)
    var setup = mutableStateOf("choose")
    var status = mutableStateOf("")
    var busy = mutableIntStateOf(0)
    private val lock = Mutex()

    init {
        viewModelScope.launch {
            combine(db.watchFollows(), db.watchActions()) { follows, actions ->
                    follows.toSet() to actions
                }
                .collect { (follows, actions) ->
                    lock.withLock {
                        shelf = shelf?.copy(follows = follows, actions = actions)
                    }
                }
        }
        viewModelScope.launch {
            db.watchCards().distinctUntilChanged().collect { ids ->
                if (shelf?.cards?.map { it.id } != ids) refresh()
            }
        }
    }

    suspend fun refresh() = lock.withLock {
        shelf = withContext(Dispatchers.IO) { db.snapshot(app) }
    }

    fun reach(built: Long, page: Int) {
        viewModelScope.launch {
            lock.withLock {
                val atEnd = page > 0 && page == shelf?.cards?.size
                val history =
                    withContext(Dispatchers.IO) {
                        db.reach(built, page)
                        if (atEnd) db.finished() else null
                    }
                val latest = shelf
                if (latest?.issue?.built == built)
                    shelf =
                        latest.copy(
                            issue = latest.issue.copy(position = page),
                            finished = history ?: latest.finished,
                        )
            }
        }
    }

    fun submit(reload: Boolean, block: suspend Store.() -> Unit) = viewModelScope.launch {
        busy.intValue++
        status.value = ""
        try {
            withContext(Dispatchers.IO) { db.block() }
            if (reload) refresh()
        } catch (e: Exception) {
            ensureActive()
            status.value = "Couldn’t complete that request. Your local library is available."
        } finally {
            busy.intValue--
        }
    }
}
