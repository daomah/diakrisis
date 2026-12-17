package org.diakrisis.app

import android.content.*
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.work.WorkManager
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip19Bech32.entities.*
import java.time.*
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { App(this) }
    }
}

data class Shelf(
    val events: Map<String, Event>,
    val follows: Set<String>,
    val actions: List<LocalAction>,
    val issue: Issue?,
    val cards: List<Card>,
    val packs: List<Event>,
    val profiles: Map<String, JSONObject>,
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
        posts.map { it.pubKey } +
            posts.filter { it.kind in packKinds }.flatMap { it.members() } +
            (refs + related.flatMap { references(it.content) }).filter { it.profile }.map { it.hex }
    val events = posts + authored(listOf(0), people)
    val latest = events.latest()
    val seeds = c.starters().map { it.aTag() }
    return Shelf(
        events.associateBy { it.id },
        follows().map { it.pubkey }.toSet(),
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
    )
}

@Composable
fun App(c: Context) {
    val db = remember { Library.open(c).store() }
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<Shelf?>(null) }
    var tab by rememberSaveable { mutableStateOf("Reading") }
    var pack by remember { mutableStateOf<Event?>(null) }
    var open by remember { mutableStateOf<Event?>(null) }
    var setup by rememberSaveable { mutableStateOf("choose") }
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
    var busy by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("") }
    var light by remember { mutableStateOf(c.prefs().getBoolean("light", false)) }
    var avatars by remember { mutableStateOf(c.prefs().getBoolean("avatars", false)) }
    val refreshLock = remember { Mutex() }
    suspend fun refresh() = refreshLock.withLock {
        state = withContext(Dispatchers.IO) { db.snapshot(c) }
    }
    fun runTask(block: suspend Store.() -> Unit): Job {
        return scope.launch {
            busy++
            status = ""
            try {
                withContext(Dispatchers.IO) { db.block() }
            } catch (e: Exception) {
                ensureActive()
                status = "Couldn’t complete that request. Your local library is available."
            } finally {
                busy--
            }
            refresh()
        }
    }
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
    fun seed(value: String, amber: Boolean = false) {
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
                importPhase = "Looking up your public follow list on relays…"
                val summary =
                    withContext(Dispatchers.IO) {
                        Relays(c, db).use { it.importSeed(identity) }
                    }
                refresh()
                importSuccess = true
                importMessage = summary.description()
                if (state?.issue != null)
                    importMessage +=
                        " Your current reading list stays the same. New follows apply to the next one."
                setup = "review"
                tab = if (state?.issue == null) "Reading" else "Setup"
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
    fun build() {
        if (building) return
        importMessage = ""
        tab = "Reading"
        pack = null
        status = ""
        discoveryJob?.cancel()
        profileJob?.cancel()
        submitting = true
        stage = "Starting your reading list…"
        scope.launch {
            try {
                val manager = WorkManager.getInstance(c)
                val requested = withContext(Dispatchers.IO) { c.requestEdition() }
                // KEEP may have retained an already running build after a rotation.
                val rows =
                    manager.getWorkInfosForUniqueWorkFlow("requested").first { it.isNotEmpty() }
                val id = rows.firstOrNull { !it.state.isFinished }?.id ?: requested
                if (rows.any { it.id == id }) {
                    val result =
                        manager.getWorkInfoByIdFlow(id).first { it?.state?.isFinished == true }
                    if (
                        result?.state == androidx.work.WorkInfo.State.SUCCEEDED &&
                            state?.issue?.scheduled !=
                                withContext(Dispatchers.IO) { db.current()?.scheduled }
                    )
                        refresh()
                    if (result?.state != androidx.work.WorkInfo.State.SUCCEEDED)
                        status =
                            "No new cards yet. Check your connection or follow more people, then try again."
                }
            } catch (e: Exception) {
                ensureActive()
                status = "Reading list couldn’t be built. Please try again."
            } finally {
                submitting = false
            }
        }
    }
    LaunchedEffect(Unit) { c.reconcile() }
    LaunchedEffect(Unit) {
        refresh()
        if (state?.issue == null && state?.packs?.isEmpty() == true) discover()
        val current = state
        if (
            current?.issue != null &&
                c.prefs().getLong("resolvedIssue", -1) != current.issue.scheduled &&
                current.cards.any { card ->
                    current.events[card.id]?.let {
                        it.pubKey !in current.profiles || references(it.content).isNotEmpty()
                    } == true
                }
        ) {
            runTask {
                Relays(c, this).use { it.enrich(current.cards) }
                c.prefs().edit { putLong("resolvedIssue", current.issue.scheduled) }
            }
        }
    }
    LaunchedEffect(Unit) {
        var lastReady = 0L
        var hadActive = false
        WorkManager.getInstance(c).getWorkInfosByTagFlow(BuildEdition::class.java.name).collect {
            jobs ->
            val active = jobs.firstOrNull { "manual" in it.tags && !it.state.isFinished }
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
    val tabs = listOf("Reading", "Packs", "Library", "Settings")
    fun back() {
        when {
            open != null -> open = null
            pack != null -> pack = null
            tab != "Reading" -> tab = "Reading"
            else -> setup = "choose"
        }
    }
    BackHandler(
        open != null ||
            pack != null ||
            tab != "Reading" ||
            (shelf?.issue == null && setup != "choose")
    ) {
        back()
    }
    MaterialTheme(colorScheme = if (light && open == null) Ink.pascha else Ink.vigil) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (open != null || pack != null || (shelf?.issue == null && tab != "Reading"))
                        TextButton({ back() }) { Text("‹ Back") }
                    Text(
                        "Diakrisis",
                        Modifier.weight(1f).padding(vertical = 14.dp),
                        style = MaterialTheme.typography.headlineMedium,
                        fontFamily = FontFamily.Serif,
                    )
                    if (busy > 0 || building || importing || (discovering && tab == "Packs"))
                        CircularProgressIndicator(Modifier.size(20.dp))
                }
                if (status.isNotEmpty()) Text(status)
                if (building) Text(stage)
                if (importing) Text(importPhase)
                if (importMessage.isNotEmpty()) {
                    ImportNotice(importSuccess, importMessage) { importMessage = "" }
                }
                if (discovering && tab == "Packs") Text("Finding packs and sample notes…")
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
                fun follow(keys: List<String>, source: String, remove: Boolean = false) = runTask {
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
                        tab == "Packs" ->
                            Packs(shelf, ::discover) { chosen ->
                                pack = chosen
                                profileJob?.cancel()
                                profileJob = runTask {
                                    Relays(c, this).use {
                                        it.profiles(chosen.members() + chosen.pubKey)
                                    }
                                }
                            }
                        tab == "Settings" ->
                            Settings(
                                c,
                                light,
                                avatars,
                                { light = it },
                                { avatars = it },
                                shelf.issue?.scheduled,
                                ::build,
                                { seed(it) },
                                ::amber,
                                {
                                    tab = "Setup"
                                    setup = "choose"
                                },
                            )
                        tab == "Library" ->
                            Discernment(
                                shelf,
                                { open = it },
                                { action -> runTask { delete(action) } },
                                { action -> runTask { save(action) } },
                                ::follow,
                                { id, title -> runTask { renameList(id, title) } },
                            )
                        shelf.issue == null || tab == "Setup" ->
                            Welcome(
                                shelf,
                                setup,
                                {
                                    setup = it
                                    status = ""
                                },
                                {
                                    tab = "Packs"
                                    if (shelf.packs.isEmpty()) discover()
                                },
                                ::amber,
                                { seed(it) },
                                { if (shelf.issue == null) build() else tab = "Reading" },
                                building || importing,
                                { act(it, 7, "❤") },
                                { follow(listOf(it), "manual", false) },
                            )
                        else ->
                            Pages(
                                shelf,
                                { page ->
                                    val scheduled = shelf.issue.scheduled
                                    scope.launch {
                                        refreshLock.withLock {
                                            withContext(Dispatchers.IO) {
                                                db.reach(scheduled, page)
                                            }
                                            val latest = state
                                            if (latest?.issue?.scheduled == scheduled)
                                                state =
                                                    latest.copy(
                                                        issue = latest.issue.copy(position = page)
                                                    )
                                        }
                                    }
                                },
                                { open = it },
                                ::act,
                                { action -> runTask { delete(action) } },
                            )
                    }
                }
                if (
                    tab == "Packs" &&
                        shelf.issue == null &&
                        (shelf.follows.isNotEmpty() || shelf.packs.isNotEmpty())
                ) {
                    Button(
                        {
                            pack = null
                            tab = "Reading"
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
                                    label,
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

@Composable
fun Welcome(
    s: Shelf,
    step: String,
    go: (String) -> Unit,
    packs: () -> Unit,
    amber: () -> Unit,
    seed: (String) -> Unit,
    build: () -> Unit,
    busy: Boolean,
    react: (Event) -> Unit,
    follow: (String) -> Unit,
) {
    var address by remember { mutableStateOf("") }
    key(step) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                if (step == "review") "2   /   YOUR READING LIST" else "1   /   YOUR SOURCES",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            if (step == "review") {
                Heading("Ready to read?")
                ImagePreference()
                Text(
                    if (s.follows.isEmpty()) "We'll start with voices from the featured packs."
                    else "Your reading list will draw from ${s.follows.size} private follows."
                )
                Text(
                    "Swipe left to turn the page. Each reading list ends with a recap of what you kept."
                )
                Button(
                    build,
                    Modifier.fillMaxWidth(),
                    enabled =
                        !busy &&
                            (s.follows.isNotEmpty() || s.packs.isNotEmpty() || s.issue != null),
                ) {
                    Text(
                        if (s.issue != null) "Return to current reading list"
                        else "Build my first reading list"
                    )
                }
                OutlinedButton(packs, Modifier.fillMaxWidth()) { Text("Browse follow packs") }
                TextButton({ go("choose") }) { Text("Change sources") }
            } else if (step == "npub") {
                Heading("Import your follows")
                Text(
                    "We'll read your public follow list once. Changes you make here stay on this device."
                )
                OutlinedTextField(
                    address,
                    { if (!it.contains("nsec", true)) address = it },
                    Modifier.fillMaxWidth(),
                    label = { Text("npub or NIP-05") },
                    singleLine = true,
                )
                Button(
                    { seed(address.trim()) },
                    Modifier.fillMaxWidth(),
                    enabled = !busy && address.isNotBlank(),
                ) {
                    Text("Import follows")
                }
                TextButton({ go("choose") }) { Text("Other ways to start") }
            } else {
                Heading("Who would you like to read?")
                Text(
                    "Diakrisis collects notes and articles into short reading lists. Start with a pack or bring your existing Nostr follows."
                )
                OutlinedButton(packs, Modifier.fillMaxWidth()) {
                    Text("Explore packs without an account")
                }
                Button(amber, Modifier.fillMaxWidth(), enabled = !busy) { Text("Use Amber") }
                Button({ go("npub") }, Modifier.fillMaxWidth(), enabled = !busy) {
                    Text("Use my npub or NIP-05")
                }
                Text(
                    "Amber shares only your public key. Nothing is signed or posted. Your saves and reactions stay on this device.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (s.follows.isNotEmpty())
                    TextButton({ go("review") }) {
                        Text("Continue with ${s.follows.size} private follows")
                    }
                val samples =
                    s.events.values
                        .filter { it.kind == 1 && !it.sensitive() && it.standalone() }
                        .sortedByDescending { it.createdAt }
                        .take(3)
                if (samples.isNotEmpty()) Heading("Sample notes")
                samples.forEach { note ->
                    Text(linkedText(s.readable(note.content)), maxLines = 5)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (s.actions.none { it.target == note.id })
                            Act("React privately") { react(note) }
                        if (note.pubKey !in s.follows)
                            TextButton({ follow(note.pubKey) }) { Text("Follow privately") }
                    }
                }
            }
        }
    }
}

@Composable
fun Packs(s: Shelf, discover: () -> Unit, choose: (Event) -> Unit) {
    var term by remember { mutableStateOf("") }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Heading("Follow packs")
        TextButton(discover) { Text("Refresh") }
    }
    OutlinedTextField(
        term,
        { term = it },
        Modifier.fillMaxWidth(),
        label = { Text("Title or description") },
    )
    LazyColumn {
        if (s.packs.isEmpty())
            item {
                Text(
                    "No packs here yet. If discovery finishes without results, check your connection and refresh."
                )
            }
        items(
            s.packs.filter { (it.title + " " + it.tag("description")).contains(term, true) },
            key = { it.id },
        ) { e ->
            Column(Modifier.fillMaxWidth().clickable { choose(e) }.padding(vertical = 14.dp)) {
                Text(e.title, style = MaterialTheme.typography.titleMedium)
                Text(e.tag("description"), maxLines = 3)
                Text(
                    "By ${s.name(e.pubKey)} · ${e.members().size} voices",
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            HorizontalDivider()
        }
    }
}

@Composable
fun Members(e: Event, s: Shelf, avatars: Boolean, change: (List<String>, String, Boolean) -> Unit) {
    val source =
        NAddress.createOrNull(e.kind, e.pubKey, e.tag("d"), null)?.let { "pack:$it" } ?: "manual"
    LazyColumn {
        item {
            Heading(e.title)
            Text(e.tag("description"))
            Text("By ${s.name(e.pubKey)}")
            Text("Follows stay on this device.", style = MaterialTheme.typography.bodyMedium)
            if (e.members().all { it in s.follows }) Text("Following everyone in this pack")
            else Act("Follow all privately") { change(e.members(), source, false) }
        }
        items(e.members(), key = { it }) { key ->
            val profile = s.profiles[key]
            Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                val photo = profile?.optString("picture").orEmpty()
                if (avatars && photo.startsWith("https://"))
                    RemoteImage(photo, Modifier.size(44.dp))
                else
                    Text(
                        key.take(2).uppercase(),
                        Modifier.background(Ink.steel).padding(8.dp),
                        color = Ink.lamb,
                    )
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Text(s.name(key), fontWeight = FontWeight.Bold)
                    Text(s.readable(profile?.optString("about").orEmpty()), maxLines = 3)
                }
                if (key in s.follows)
                    TextButton({ change(listOf(key), source, true) }) { Text("Unfollow") }
                else Act("Follow") { change(listOf(key), source, false) }
            }
        }
    }
}

@Composable
fun Pages(
    s: Shelf,
    reach: (Int) -> Unit,
    open: (Event) -> Unit,
    act: (Event, Int, String, String) -> Unit,
    remove: (LocalAction) -> Unit,
) {
    val issue = requireNotNull(s.issue)
    val autoImages = androidx.compose.ui.platform.LocalContext.current.autoImages()
    key(issue.scheduled) {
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
                                Text(
                                    s.name(note.pubKey),
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(vertical = 5.dp),
                                )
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
                            Text(s.name(event.pubKey), fontWeight = FontWeight.Bold)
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
                                    )
                                }
                                NoteActions(event, actions, remove, act)
                            }
                            TextButton({ why = !why }) { Text("Why this is here") }
                            if (why) Text(card.why)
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
        listOf("Later", "Lists", "Highlights", "Would boost", "Reactions", "Follows", "Completed")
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
                else -> it.kind == 30000
            }
        }
    Heading("Library")
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        categories.forEach { name ->
            FilterChip(category == name, { category = name }, { Text(name) })
        }
    }
    val count = if (category == "Follows") s.follows.size else filtered.size
    Text(if (count == 1) "1 private entry" else "$count private entries")
    LazyColumn {
        if (category == "Follows") {
            items(s.follows.toList()) { key ->
                TextButton({ change(listOf(key), "manual", true) }) {
                    Text("Unfollow ${s.name(key)}")
                }
            }
        }
        if (filtered.isEmpty() && count == 0)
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
                    Text(s.name(note.pubKey), fontWeight = FontWeight.Bold)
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
fun Settings(
    c: Context,
    light: Boolean,
    avatars: Boolean,
    setLight: (Boolean) -> Unit,
    setAvatars: (Boolean) -> Unit,
    current: Long?,
    build: () -> Unit,
    seed: (String) -> Unit,
    amber: () -> Unit,
    setup: () -> Unit,
) {
    val p = c.prefs()
    var size by remember { mutableStateOf(p.getInt("size", 25).toString()) }
    var times by remember { mutableStateOf(p.getString("times", "07:00,19:00")!!) }
    var days by remember { mutableStateOf(p.getInt("days", 30).toString()) }
    var urls by remember { mutableStateOf(p.getString("relays", defaults)!!) }
    var identity by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    Column(
        Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedButton(setup) { Text("Revisit reading setup") }
        Heading("Reading schedule")
        Text("Each reading list is a fixed set of notes and articles.")
        if (current != null) {
            Text("Building early uses your next scheduled reading list.")
            Button(build, enabled = current <= now()) { Text("Build next reading list early") }
        }
        OutlinedTextField(size, { size = it }, label = { Text("Cards per reading list") })
        OutlinedTextField(times, { times = it }, label = { Text("Local times · HH:mm,HH:mm") })
        OutlinedTextField(days, { days = it }, label = { Text("Cache days") })
        OutlinedTextField(
            urls,
            { urls = it },
            label = { Text("Fallback relays · space separated") },
        )
        Button({
            message =
                runCatching {
                        val schedule =
                            times
                                .split(",")
                                .map {
                                    LocalTime.parse(
                                        it.trim(),
                                        DateTimeFormatter.ofPattern("HH:mm")
                                            .withResolverStyle(
                                                java.time.format.ResolverStyle.STRICT
                                            ),
                                    )
                                }
                                .distinct()
                                .sorted()
                        require(
                            size.toInt() > 0 &&
                                days.toInt() > 0 &&
                                urls.split(" ").all { it.isRelay() }
                        )
                        p.edit {
                            putInt("size", size.toInt())
                                .putString("times", schedule.joinToString(","))
                                .putInt("days", days.toInt())
                                .putString("relays", urls)
                        }
                        if (current != null) c.plan()
                        "Settings saved"
                    }
                    .getOrDefault("Check the times, positive numbers and wss:// relays.")
        }) {
            Text("Apply settings")
        }
        Text(message)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Pascha · light theme", Modifier.weight(1f))
            Switch(
                light,
                {
                    p.edit { putBoolean("light", it) }
                    setLight(it)
                },
            )
        }
        ImagePreference()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Load avatars from external hosts", Modifier.weight(1f))
            Switch(
                avatars,
                {
                    p.edit { putBoolean("avatars", it) }
                    setAvatars(it)
                },
            )
        }
        if (current != null && current == p.getLong("measuredSlot", -1)) {
            Heading("Last reading list build")
            Text(p.getString("buildDetails", "").orEmpty())
        }
        Heading("Import follows")
        Text("Read-only seed. Your local changes remain private.")
        OutlinedTextField(
            identity,
            { if (!it.contains("nsec", true)) identity = it },
            label = { Text("npub or NIP-05") },
        )
        Button({ seed(identity) }, enabled = identity.isNotBlank()) { Text("Import") }
        TextButton(amber) { Text("Identify with Amber") }
    }
}
