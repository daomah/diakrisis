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
import androidx.compose.ui.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.work.WorkManager
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip19Bech32.bech32.Bech32
import com.vitorpamplona.quartz.nip19Bech32.entities.*
import java.time.*
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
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
        profiles[key]?.optString("name")?.takeIf { it.isNotBlank() } ?: key.take(12)
}

fun Store.snapshot(c: Context): Shelf {
    val events = events().mapNotNull { Event.fromJsonOrNull(it.json) }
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

fun Context.identity(input: String): String {
    val key = input.trim()
    if (key.startsWith("npub1"))
        return requireNotNull(Bech32.decodeBytesOrNull(key, "npub")?.let { NPub.parse(it)?.hex })
    require(key.matches(Regex("[A-Za-z0-9._-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")))
    val (name, host) = key.split("@")
    val cached = prefs().getString(key, null)
    if (cached != null && now() - prefs().getLong("time:$key", 0) < 86400) return cached
    val data = remoteBytes("https://$host/.well-known/nostr.json?name=$name", 256000)
    val hex = JSONObject(String(data)).getJSONObject("names").getString(name)
    require(pubkeyPattern.matches(hex))
    prefs().edit { putString(key, hex).putLong("time:$key", now()) }
    return hex
}

@Composable
fun App(c: Context) {
    val db = remember { Library.open(c).store() }
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<Shelf?>(null) }
    var tab by remember { mutableStateOf("Edition") }
    var pack by remember { mutableStateOf<Event?>(null) }
    var open by remember { mutableStateOf<Event?>(null) }
    var busy by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("") }
    var light by remember { mutableStateOf(c.prefs().getBoolean("light", false)) }
    var avatars by remember { mutableStateOf(c.prefs().getBoolean("avatars", false)) }
    suspend fun refresh() {
        state = withContext(Dispatchers.IO) { db.snapshot(c) }
    }
    fun runTask(block: suspend Store.() -> Unit) {
        scope.launch {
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
    fun discover() = runTask { Relays(c, this).use { it.discover() } }
    fun seed(value: String, amber: Boolean = false) = runTask {
        if (amber) require(pubkeyPattern.matches(value) || value.startsWith("npub1"))
        val key = if (amber && pubkeyPattern.matches(value)) value else c.identity(value)
        Relays(c, this).use { it.importSeed(key) }
    }
    val signer =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode == android.app.Activity.RESULT_OK)
                it.data?.getStringExtra("result")?.let { key -> seed(key, true) }
        }
    fun build() {
        if (busy > 0) return
        tab = "Edition"
        runTask {
            c.requestEdition()
            val result =
                WorkManager.getInstance(c)
                    .getWorkInfosForUniqueWorkFlow("requested")
                    .first { rows ->
                        rows.isNotEmpty() && rows.all { it.state.isFinished }
                    }
                    .firstOrNull()
            if (result?.state != androidx.work.WorkInfo.State.SUCCEEDED) error("Build failed")
        }
    }
    LaunchedEffect(Unit) {
        refresh()
        if (state?.issue == null && state?.packs?.isEmpty() == true) discover()
    }
    LaunchedEffect(Unit) {
        WorkManager.getInstance(c).getWorkInfosByTagFlow(BuildEdition::class.java.name).collect {
            refresh()
        }
    }
    val shelf = state
    val tabs = listOf("Edition", "Packs", "My discernment", "Settings")
    fun back() {
        if (open != null) open = null else if (pack != null) pack = null else tab = "Edition"
    }
    BackHandler(open != null || pack != null || tab != "Edition") { back() }
    MaterialTheme(colorScheme = if (light && open == null) Ink.pascha else Ink.vigil) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (open != null || pack != null) TextButton({ back() }) { Text("‹ Back") }
                    Text(
                        "Diakrisis",
                        Modifier.weight(1f).padding(vertical = 14.dp),
                        style = MaterialTheme.typography.headlineMedium,
                        fontFamily = FontFamily.Serif,
                    )
                    if (busy > 0) CircularProgressIndicator(Modifier.size(20.dp))
                }
                if (status.isNotEmpty()) Text(status)
                if (shelf == null) return@Column
                fun act(event: Event, kind: Int, text: String = "", list: String = "Later") =
                    runTask {
                        save(template(event, kind, text, shelf.issue?.scheduled ?: 0, list))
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
                                shelf.actions
                                    .filter { it.target == article.id && it.kind == 9802 }
                                    .map { it.content },
                            ) {
                                act(article, 9802, it)
                            }
                        group != null -> Members(group, shelf, avatars, ::follow)
                        tab == "Packs" ->
                            Packs(shelf, ::discover) { chosen ->
                                pack = chosen
                                runTask {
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
                            ) {
                                runCatching {
                                    signer.launch(
                                        Intent(Intent.ACTION_VIEW, "nostrsigner:".toUri())
                                            .setPackage("com.greenart7c3.nostrsigner")
                                            .putExtra("type", "get_public_key")
                                            .putExtra("permissions", "[]")
                                    )
                                }
                                    .onFailure { status = "Amber is unavailable." }
                            }
                        tab == "My discernment" ->
                            Discernment(
                                shelf,
                                { open = it },
                                { action -> runTask { delete(action) } },
                                { action -> runTask { save(action) } },
                                ::follow,
                            )
                        shelf.issue == null ->
                            Welcome(
                                shelf,
                                { tab = "Packs" },
                                { tab = "Settings" },
                                ::build,
                                { act(it, 7, "❤") },
                                { follow(listOf(it), "manual", false) },
                            )
                        else ->
                            Pages(
                                shelf,
                                { page -> runTask { reach(shelf.issue.scheduled, page) } },
                                { open = it },
                                ::act,
                            )
                    }
                }
                if (open == null) {
                    HorizontalDivider()
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        tabs.forEach { label ->
                            TextButton(
                                {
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
fun Welcome(
    s: Shelf,
    packs: () -> Unit,
    identity: () -> Unit,
    build: () -> Unit,
    react: (Event) -> Unit,
    follow: (String) -> Unit,
) {
    Column(
        Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Heading("What would you like to keep?")
        Text("Choose a few voices or try a sample. Your follows and reactions stay on this device.")
        Button(packs) { Text("Browse ${s.packs.size} follow packs") }
        s.events.values
            .filter { it.kind == 1 }
            .sortedByDescending { it.createdAt }
            .take(3)
            .forEach { note ->
                Text(note.content, maxLines = 5)
                Row {
                    if (s.actions.none { it.target == note.id }) Act("❤ React") { react(note) }
                    if (note.pubKey !in s.follows)
                        TextButton({ follow(note.pubKey) }) { Text("Follow privately") }
                }
            }
        Text("${s.follows.size} private follows · No account needed")
        Button(build, enabled = s.follows.isNotEmpty() || s.packs.isNotEmpty()) {
            Text("Build my first edition")
        }
        TextButton(identity) { Text("Optional · Import follows") }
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
        if (s.packs.isEmpty()) item { Text("No cached packs yet. Refresh when connected.") }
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
            Act("Follow all privately") { change(e.members(), source, false) }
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
                    Text(profile?.optString("about").orEmpty(), maxLines = 3)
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
) {
    val issue = requireNotNull(s.issue)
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
                        .filter { it.kind in listOf(30003, 7, 9802) }
                        .forEach {
                            val note = s.events[it.target]
                            val label =
                                when (it.kind) {
                                    7 -> it.content
                                    9802 -> "Highlighted"
                                    else -> "Saved"
                                }
                            Text(
                                label,
                                color =
                                    if (MaterialTheme.colorScheme.background == Ink.abyss) Ink.halo
                                    else Ink.midnight,
                            )
                            Text(
                                if (it.kind == 9802) it.content
                                else note?.title?.ifBlank { note.content.take(120) }.orEmpty()
                            )
                        }
                }
            } else {
                val card = s.cards[page]
                val event = s.events[card.id] ?: return@HorizontalPager
                var why by remember { mutableStateOf(false) }
                var list by remember { mutableStateOf("Later") }
                var choose by remember { mutableStateOf(false) }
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
                            if (event.kind == 30023) {
                                Heading(event.title)
                                Text(event.tag("summary").ifBlank { event.content.take(250) })
                                Button({ open(event) }) { Text("Read article") }
                            } else
                                Text(
                                    event.content,
                                    fontSize = 20.sp,
                                    lineHeight = 30.sp,
                                    fontFamily = FontFamily.Serif,
                                )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (actions.none { it.kind == 7 })
                                    Act("❤") { act(event, 7, "❤", "") }
                                Act("Save") { choose = true }
                                if (actions.none { it.kind == 6 || it.kind == 16 })
                                    TextButton({
                                        act(event, if (event.kind == 1) 6 else 16, "", "")
                                    }) {
                                        Text("Would boost")
                                    }
                            }
                            if (choose) {
                                OutlinedTextField(
                                    list,
                                    { list = it },
                                    label = { Text("Private list") },
                                )
                                Act("Save to list") {
                                    if (list.isNotBlank()) {
                                        act(event, 30003, "", list.trim())
                                        choose = false
                                    }
                                }
                            }
                            if (actions.isNotEmpty())
                                Text(
                                    actions
                                        .map {
                                            when (it.kind) {
                                                7 -> it.content
                                                30003 -> "Saved to " + it.listName()
                                                9802 -> "Highlighted"
                                                else -> "Would boost"
                                            }
                                        }
                                        .distinct()
                                        .joinToString(" · "),
                                    color = Ink.lamb,
                                )
                            TextButton({ why = !why }) { Text("Why this is here") }
                            if (why) Text(card.why)
                        }
                    }
                }
            }
        }
    }
}

fun LocalAction.listName() = org.json.JSONArray(tags).getJSONArray(0).getString(1)

@Composable
fun Discernment(
    s: Shelf,
    open: (Event) -> Unit,
    delete: (LocalAction) -> Unit,
    save: (LocalAction) -> Unit,
    change: (List<String>, String, Boolean) -> Unit,
) {
    val categories = listOf("Later", "Lists", "Highlights", "Would boost", "Reactions", "Follows")
    var category by remember { mutableStateOf("Later") }
    val filtered =
        s.actions.filter {
            when (category) {
                "Later" -> it.kind == 30003 && it.listName() == "Later"
                "Lists" -> it.kind == 30003
                "Highlights" -> it.kind == 9802
                "Would boost" -> it.kind == 6 || it.kind == 16
                "Reactions" -> it.kind == 7
                else -> it.kind == 30000
            }
        }
    Heading("My discernment")
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        categories.forEach { name ->
            FilterChip(category == name, { category = name }, { Text(name) })
        }
    }
    Text("${filtered.size} private entries")
    LazyColumn {
        if (category == "Follows") {
            items(s.follows.toList()) { key ->
                TextButton({ change(listOf(key), "manual", true) }) {
                    Text("Unfollow ${s.name(key)}")
                }
            }
        }
        if (filtered.isEmpty())
            item {
                Text(if (category == "Later") "Your reading queue is empty." else "No entries yet.")
            }
        items(filtered, key = { it.localId }) { a ->
            val note = s.events[a.target]
            var edit by remember { mutableStateOf(false) }
            var text by
                remember(a) { mutableStateOf(if (a.kind == 30003) a.listName() else a.content) }
            HorizontalDivider()
            if (a.kind == 30000) Text(a.source + " · " + a.target.take(16))
            if (a.kind == 30003) Text(a.listName(), fontWeight = FontWeight.Bold)
            if (a.kind == 9802 || a.kind == 7)
                Text(a.content, style = MaterialTheme.typography.titleMedium)
            if (note != null) Text(note.title.ifBlank { note.content }, maxLines = 6)
            Row {
                if (note?.kind == 30023) TextButton({ open(note) }) { Text("Read") }
                if (a.kind in listOf(30003, 9802, 7)) TextButton({ edit = !edit }) { Text("Edit") }
                if (a.kind == 30000)
                    TextButton({
                        change(a.target.split(","), "manual", a.source.startsWith("add:"))
                    }) {
                        Text("Reverse")
                    }
                TextButton({ delete(a) }) { Text(if (category == "Later") "Done" else "Delete") }
            }
            if (edit) {
                OutlinedTextField(text, { text = it })
                Button(
                    {
                        if (a.kind == 30003) {
                            val tags = org.json.JSONArray(a.tags)
                            tags.getJSONArray(0).put(1, text)
                            save(a.copy(tags = tags.toString()))
                        } else save(a.copy(content = text))
                        edit = false
                    },
                    enabled = text.isNotBlank(),
                ) {
                    Text("Apply")
                }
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
        Heading("Editions")
        if (current != null) {
            Text("Building early uses your next scheduled edition.")
            Button(build, enabled = current <= now()) { Text("Build next edition early") }
        }
        OutlinedTextField(size, { size = it }, label = { Text("Cards per edition") })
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
