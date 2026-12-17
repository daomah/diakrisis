package org.diakrisis.app

import android.content.*
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.pager.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import androidx.work.WorkManager
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip19Bech32.entities.*
import java.time.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

class MainActivity : ComponentActivity() {
    private val model: ReadingModel by viewModels()

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch { applicationContext.reconcile() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { App(applicationContext, model) }
    }
}

@Composable
fun App(c: Context, model: ReadingModel) {
    val db = model.db
    val scope = rememberCoroutineScope()
    val state = model.shelf
    var tab by model.tab
    var pack by model.pack
    var open by model.article
    var setup by model.setup
    var submitting by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    val building = submitting || running
    var discoveryJob by remember { mutableStateOf<Job?>(null) }
    var profileJob by remember { mutableStateOf<Job?>(null) }
    var discovering by remember { mutableStateOf(false) }
    var importPhase by remember { mutableStateOf("") }
    val importing = importPhase.isNotEmpty()
    var importSuccess by rememberSaveable { mutableStateOf(false) }
    var importMessage by rememberSaveable { mutableStateOf("") }
    var stage by remember { mutableStateOf("") }
    val busy by model.busy
    var status by model.status
    var light by remember { mutableStateOf(c.prefs().getBoolean("light", false)) }
    var avatars by remember { mutableStateOf(c.prefs().getBoolean("avatars", false)) }
    suspend fun refresh() = model.refresh()
    fun runTask(reload: Boolean = false, block: suspend Store.() -> Unit) =
        model.submit(reload, block)
    fun discover() {
        if (discovering) return
        discoveryJob = scope.launch {
            discovering = true
            try {
                withContext(Dispatchers.IO) {
                    Relays(c, db).use {
                        it.discover { withContext(Dispatchers.Main) { refresh() } }
                    }
                }
                refresh()
            } catch (e: Exception) {
                ensureActive()
                status = "Couldn’t refresh packs. Try again from Packs."
            } finally {
                discovering = false
            }
        }
    }
    var pending by remember { mutableStateOf<ImportPreview?>(null) }
    pending?.let { preview ->
        val bulk = preview.list
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(if (bulk == null) "Trust their taste?" else "Import their follows?") },
            text = {
                Column {
                    Text(preview.label.ifBlank { NPub.create(preview.key) })
                    if (bulk == null) {
                        Text(
                            if (preview.active) "Found public activity in the past 30 days."
                            else
                                "No recent public picks found on these relays. This source may add nothing."
                        )
                        Text(
                            "Give their public picks immediate weight. Their follows stay separate. Remove trust in Library → Curators."
                        )
                    } else
                        Text(
                            "This list contains ${bulk.members().size} accounts. Up to ${bulk.members().count { it !in state?.follows.orEmpty() }} new follows will be added. This can change your reading mix."
                        )
                }
            },
            confirmButton = {
                Button({
                    pending = null
                    runTask(true) {
                        val message =
                            if (bulk == null) {
                                put(trust(preview.key, preview.label))
                                "Curator added. Their picks apply to your next list."
                            } else applySeed(bulk, preview.label).description()
                        withContext(Dispatchers.Main) {
                            status = message
                            if (state?.issue == null || tab == Screen.Setup) {
                                setup = "review"
                                tab = Screen.Reading
                            }
                        }
                    }
                }) {
                    Text(if (bulk == null) "Trust curator" else "Import all")
                }
            },
            dismissButton = { TextButton({ pending = null }) { Text("Cancel") } },
        )
    }
    fun seed(value: String, amber: Boolean = false, mode: ImportMode = ImportMode.Personal) {
        if (importing) return
        discoveryJob?.cancel()
        profileJob?.cancel()
        scope.launch {
            importPhase = if (amber) "Amber connected." else "Checking your public address…"
            importMessage = ""
            status = ""
            try {
                val identity =
                    withContext(Dispatchers.IO) {
                        if (amber) PublicIdentity(publicKey(value)) else c.identity(value)
                    }
                if (mode != ImportMode.Personal) {
                    importPhase =
                        if (mode == ImportMode.Trust) "Checking public picks…"
                        else "Checking follow list size…"
                    val label = value.trim().takeIf { "@" in it }.orEmpty()
                    pending =
                        withContext(Dispatchers.IO) {
                            Relays(c, db).use {
                                if (mode == ImportMode.Trust)
                                    ImportPreview(identity.key, label, it.curatorPreview(identity))
                                else
                                    ImportPreview(
                                        identity.key,
                                        label,
                                        list = it.seedEvent(identity),
                                    )
                            }
                        }
                    return@launch
                }
                importPhase = "Looking up your public follow list on relays…"
                val summary =
                    withContext(Dispatchers.IO) {
                        Relays(c, db).use {
                            it.importSeed(
                                identity,
                                when {
                                    amber -> "Amber"
                                    value.trim().removePrefix("nostr:").startsWith("npub1", true) ->
                                        ""
                                    else -> value.trim().lowercase()
                                },
                            )
                        }
                    }
                refresh()
                importSuccess = true
                importMessage = summary.description()
                if (model.shelf?.issue != null)
                    importMessage +=
                        " Your current reading list stays the same. New follows apply to the next one."
                setup = "review"
                tab = if (model.shelf?.issue == null) Screen.Reading else Screen.Setup
            } catch (e: ImportProblem) {
                importSuccess = false
                importMessage = e.message.orEmpty()
            } catch (e: Exception) {
                ensureActive()
                importSuccess = false
                importMessage = "Couldn’t finish the import. Check your connection and retry."
            } finally {
                importPhase = ""
            }
        }
    }
    val signer =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            try {
                seed(amberKey(it.resultCode, it.data), true)
            } catch (e: ImportProblem) {
                importSuccess = false
                importMessage = e.message.orEmpty()
            }
        }
    fun amber() {
        if (importing) return
        importMessage = ""
        try {
            try {
                signer.launch(amberIntent())
            } catch (e: ActivityNotFoundException) {
                signer.launch(amberIntent(offline = true))
            }
        } catch (e: Exception) {
            importSuccess = false
            importMessage =
                "Amber is unavailable. Check that Amber and Diakrisis are in the same Android profile, or enter your npub."
        }
    }
    fun build(testList: Boolean = false) {
        if (building) return
        importMessage = ""
        tab = Screen.Reading
        pack = null
        status = ""
        discoveryJob?.cancel()
        profileJob?.cancel()
        submitting = true
        stage = "Starting your reading list…"
        scope.launch {
            try {
                val manager = WorkManager.getInstance(c)
                val requested =
                    withContext(Dispatchers.IO) {
                        c.requestEdition(testList, state?.issue?.scheduled ?: 0L)
                    }
                // KEEP may have retained an already running build after a rotation.
                val rows =
                    manager.getWorkInfosForUniqueWorkFlow("requested").first { it.isNotEmpty() }
                val id = rows.firstOrNull { !it.state.isFinished }?.id ?: requested
                if (rows.any { it.id == id }) {
                    val result =
                        manager.getWorkInfoByIdFlow(id).first { it?.state?.isFinished == true }
                    if (
                        result?.state == androidx.work.WorkInfo.State.SUCCEEDED &&
                            model.shelf?.issue?.built !=
                                withContext(Dispatchers.IO) { db.current()?.built }
                    )
                        refresh()
                    if (result?.state != androidx.work.WorkInfo.State.SUCCEEDED)
                        status =
                            "No new cards yet. Check your connection and enabled follow sources in Settings."
                }
            } catch (e: Exception) {
                ensureActive()
                status = "Reading list couldn’t be built. Please try again."
            } finally {
                submitting = false
            }
        }
    }
    LaunchedEffect(Unit) {
        refresh()
        if (model.shelf?.issue == null && model.shelf?.packs?.isEmpty() == true) discover()
        val current = model.shelf
        if (
            current?.issue != null &&
                c.prefs().getLong("resolvedBuild", -1) != current.issue.built &&
                current.cards.any { card ->
                    current.events[card.id]?.let {
                        it.pubKey !in current.profiles || references(it.content).isNotEmpty()
                    } == true
                }
        ) {
            runTask(true) {
                Relays(c, this).use { it.enrich(current.cards) }
                c.prefs().edit { putLong("resolvedBuild", current.issue.built) }
            }
        }
    }
    LaunchedEffect(Unit) {
        var lastReady = 0L
        var hadActive = false
        WorkManager.getInstance(c).getWorkInfosByTagFlow(BuildEdition::class.java.name).collect {
            jobs ->
            val active =
                jobs.firstOrNull { "manual" in it.tags && !it.state.isFinished }
                    ?: jobs.firstOrNull {
                        it.state == androidx.work.WorkInfo.State.RUNNING &&
                            it.progress.getLong("ready", 0) == 0L
                    }
            running = active != null
            stage =
                active?.progress?.getString("stage")
                    ?: "Waiting for Android to start the job. Check battery level if delayed."
            val ready =
                jobs
                    .firstOrNull { !it.state.isFinished && it.progress.getLong("ready", 0) > 0 }
                    ?.progress
                    ?.getLong("ready", 0) ?: 0
            val hasActive = jobs.any {
                it.state == androidx.work.WorkInfo.State.RUNNING ||
                    ("manual" in it.tags && !it.state.isFinished)
            }
            if ((ready != 0L && ready != lastReady) || (hadActive && !hasActive)) refresh()
            lastReady = ready
            hadActive = hasActive
        }
    }
    val shelf = state
    val tabs = Screen.entries.filterNot { it == Screen.Setup }
    fun back() {
        when {
            open != null -> open = null
            pack != null -> pack = null
            tab != Screen.Reading -> tab = Screen.Reading
            else -> setup = "choose"
        }
    }
    BackHandler(
        open != null ||
            pack != null ||
            tab != Screen.Reading ||
            (shelf?.issue == null && setup != "choose")
    ) {
        back()
    }
    MaterialTheme(colorScheme = if (light && open == null) Ink.pascha else Ink.vigil) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (
                        open != null ||
                            pack != null ||
                            (shelf?.issue == null && tab != Screen.Reading)
                    )
                        TextButton({ back() }) { Text("‹ Back") }
                    Text(
                        "Diakrisis",
                        Modifier.weight(1f).padding(vertical = 14.dp),
                        style = MaterialTheme.typography.headlineMedium,
                        fontFamily = FontFamily.Serif,
                    )
                    if (busy > 0 || building || importing || (discovering && tab == Screen.Packs))
                        CircularProgressIndicator(Modifier.size(20.dp))
                }
                if (status.isNotEmpty()) Text(status)
                if (building) Text(stage)
                if (importing) Text(importPhase)
                if (importMessage.isNotEmpty()) {
                    ImportNotice(importSuccess, importMessage) { importMessage = "" }
                }
                if (discovering && tab == Screen.Packs) Text("Finding packs and sample notes…")
                if (shelf == null) return@Column
                fun act(event: Event, kind: Int, text: String = "", list: String = "Later") =
                    runTask {
                        save(
                            template(
                                event,
                                kind,
                                text,
                                shelf.issue?.scheduled ?: 0,
                                list,
                                hint(event.id).orEmpty(),
                            )
                        )
                    }
                fun follow(keys: List<String>, source: String, remove: Boolean = false) =
                    runTask(true) {
                        change(keys, source, remove)
                    }
                Column(Modifier.weight(1f)) {
                    val article = open
                    val group = pack
                    when {
                        article != null ->
                            Reader(
                                article,
                                shelf,
                                shelf.actions.filter { it.target == article.id && it.kind == 9802 },
                            ) { passage ->
                                runTask {
                                    val context =
                                        article.content.substring(
                                            (passage.start - 50).coerceAtLeast(0),
                                            (passage.end + 50).coerceAtMost(article.content.length),
                                        )
                                    val original =
                                        template(
                                            article,
                                            9802,
                                            passage.text,
                                            shelf.issue?.scheduled ?: 0,
                                        )
                                    val tags =
                                        org.json
                                            .JSONArray(original.tags)
                                            .put(org.json.JSONArray(listOf("context", context)))
                                    save(
                                        original.copy(
                                            tags = tags.toString(),
                                            quoteStart = passage.start,
                                            quoteEnd = passage.end,
                                        )
                                    )
                                }
                            }
                        group != null -> Members(group, shelf, avatars, ::follow)
                        tab == Screen.Packs ->
                            Packs(shelf, ::discover) { chosen ->
                                pack = chosen
                                profileJob?.cancel()
                                profileJob =
                                    runTask(true) {
                                        Relays(c, this).use {
                                            it.profiles(chosen.members() + chosen.pubKey)
                                        }
                                    }
                            }
                        tab == Screen.Settings ->
                            Settings(
                                c,
                                shelf.sources,
                                light,
                                avatars,
                                { light = it },
                                { avatars = it },
                                shelf.issue,
                                { build() },
                                { build(true) },
                                building,
                                { seed(it) },
                                ::amber,
                                {
                                    tab = Screen.Setup
                                    setup = "choose"
                                },
                                other = { value, mode -> seed(value, mode = mode) },
                                trusted = shelf.actions.trusted(),
                                emptyListIssue = shelf.cards.isEmpty(),
                                changing = busy > 0 || importing,
                                manage = { source, operation ->
                                    runTask(true) {
                                        val owner = publicKey(requireNotNull(source.owner))
                                        when (operation) {
                                            SourceOperation.Remove -> {
                                                val removed = removeSeed(owner)
                                                status =
                                                    "Source removed. $removed exclusive follows removed."
                                            }
                                            SourceOperation.Refresh -> {
                                                try {
                                                    val result =
                                                        Relays(c, this).use {
                                                            it.importSeed(
                                                                PublicIdentity(owner),
                                                                "",
                                                                refresh = true,
                                                            )
                                                        }
                                                    status =
                                                        "Source refreshed. ${result.found} public follows."
                                                } catch (e: ImportProblem) {
                                                    status = e.message.orEmpty()
                                                }
                                            }
                                        }
                                    }
                                },
                            )
                        tab == Screen.Library ->
                            Discernment(
                                shelf,
                                { open = it },
                                { action -> runTask { delete(action) } },
                                { action -> runTask { save(action) } },
                                ::follow,
                                { id, title -> runTask { renameList(id, title) } },
                            )
                        shelf.issue == null || tab == Screen.Setup ->
                            Welcome(
                                shelf,
                                setup,
                                {
                                    setup = it
                                    status = ""
                                },
                                {
                                    tab = Screen.Packs
                                    if (shelf.packs.isEmpty()) discover()
                                },
                                ::amber,
                                { seed(it) },
                                { if (shelf.issue == null) build() else tab = Screen.Reading },
                                building || importing,
                                { act(it, 7, "❤") },
                                { follow(listOf(it), "manual", false) },
                                other = { value, mode -> seed(value, mode = mode) },
                            )
                        else ->
                            Pages(
                                shelf,
                                { page -> model.reach(shelf.issue.built, page) },
                                { open = it },
                                ::act,
                                { action -> runTask { delete(action) } },
                                feedback = { action -> runTask { put(action) } },
                            )
                    }
                }
                if (
                    tab == Screen.Packs &&
                        shelf.issue == null &&
                        (shelf.follows.isNotEmpty() || shelf.packs.isNotEmpty())
                ) {
                    Button(
                        {
                            pack = null
                            tab = Screen.Reading
                            setup = "review"
                        },
                        Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "Continue · " +
                                if (shelf.follows.isEmpty()) "Use starter packs"
                                else "${shelf.follows.size} private follows"
                        )
                    }
                }
                if (open == null && shelf.issue != null) {
                    HorizontalDivider()
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        tabs.forEach { label ->
                            TextButton(
                                {
                                    importMessage = ""
                                    tab = label
                                    pack = null
                                },
                                contentPadding = PaddingValues(3.dp),
                            ) {
                                Text(
                                    label.name,
                                    fontSize = 13.sp,
                                    fontWeight =
                                        if (tab == label) FontWeight.Bold else FontWeight.Normal,
                                    color =
                                        if (tab == label) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun Heading(title: String) {
    Text(title, Modifier.padding(vertical = 10.dp), style = MaterialTheme.typography.titleLarge)
}

@Composable
fun ImportNotice(success: Boolean, message: String, dismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val accent = if (success) colors.primary else colors.error
    Surface(
        Modifier.fillMaxWidth().padding(bottom = 10.dp),
        shape = MaterialTheme.shapes.medium,
        color = accent.copy(alpha = 0.10f),
        contentColor = colors.onSurface,
        border = BorderStroke(1.dp, accent),
    ) {
        Column(Modifier.padding(horizontal = 14.dp).padding(bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (success) "Import complete" else "Import failed",
                    Modifier.weight(1f),
                    fontWeight = FontWeight.Bold,
                )
                TextButton(dismiss) { Text("Dismiss") }
            }
            Text(message, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
