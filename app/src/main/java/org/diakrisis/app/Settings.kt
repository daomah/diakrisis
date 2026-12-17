package org.diakrisis.app

import android.content.*
import androidx.activity.compose.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import androidx.core.content.edit
import java.time.*
import java.time.format.DateTimeFormatter

@Composable
fun Settings(
    c: Context,
    sources: Sources,
    light: Boolean,
    avatars: Boolean,
    setLight: (Boolean) -> Unit,
    setAvatars: (Boolean) -> Unit,
    issue: Issue?,
    build: () -> Unit,
    testBuild: () -> Unit,
    building: Boolean,
    seed: (String) -> Unit,
    amber: () -> Unit,
    setup: () -> Unit,
    changing: Boolean = false,
    manage: (Source, SourceOperation) -> Unit = { _, _ -> },
    other: (String, ImportMode) -> Unit = { _, _ -> },
    trusted: Set<String> = emptySet(),
) {

    val p = c.prefs()
    val current = issue?.scheduled
    var page by rememberSaveable { mutableStateOf(Section.Home) }
    val homeScroll = rememberScrollState()
    fun back() {
        page = if (page == Section.Import) Section.Sources else Section.Home
    }
    BackHandler(enabled = page != Section.Home) { back() }
    val busy = building || changing
    key(page) {
        val scroll = if (page == Section.Home) homeScroll else rememberScrollState()
        Column(
            Modifier.fillMaxWidth().verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (page != Section.Home)
                TextButton({ back() }) {
                    Text(if (page == Section.Import) "‹ Follow sources" else "‹ Settings")
                }
            Heading(page.label)
            when (page) {
                Section.Home -> {
                    val count =
                        sources
                            .enabled(p.getStringSet("disabledSources", emptySet()).orEmpty())
                            .keys
                            .size
                    val times = p.getString("times", "07:00,19:00").orEmpty().replace(",", " · ")
                    fun open(section: Section) {
                        page = section
                    }
                    MenuRow(Section.Schedule, "${p.getInt("size",25)} cards · $times", ::open)
                    MenuRow(
                        Section.Sources,
                        if (sources.members.isEmpty()) "Import follows or revisit setup"
                        else "$count active follows · Manage or import",
                        ::open,
                    )
                    MenuRow(
                        Section.Taste,
                        if (p.getLong("resetAt", 0) == 0L) "Using all private actions"
                        else "Using actions since reset",
                        ::open,
                    )
                    MenuRow(Section.Media, "Images, link previews and avatars", ::open)
                    MenuRow(
                        Section.Storage,
                        "${p.getInt("days",30)} days of cache · Fallback relays",
                        ::open,
                    )
                    MenuRow(Section.Diagnostics, "Build times and local report", ::open)
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Pascha · light theme", Modifier.weight(1f))
                        Switch(
                            light,
                            {
                                p.edit { putBoolean("light", it) }
                                setLight(it)
                            },
                        )
                    }
                }
                Section.Schedule -> {
                    if (current != null) {
                        Text("Building early uses your next scheduled reading list.")
                        Button(build, enabled = !building && current <= now()) {
                            Text("Build next reading list early")
                        }
                        if (alphaTesting) {
                            OutlinedButton(testBuild, enabled = !building) {
                                Text("Build fresh test list")
                            }
                            Text(
                                "Alpha only. Replaces this list without carrying over unread cards. Your schedule and Library stay intact.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }

                    ScheduleForm(c, issue != null)
                }
                Section.Sources -> {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton({ page = Section.Import }, enabled = !busy) {
                            Text("Add npub or NIP-05")
                        }
                        TextButton(setup, enabled = !busy) { Text("Revisit reading setup") }
                    }
                    if (trusted.isNotEmpty())
                        Text(
                            "${trusted.size} trusted curators · Manage in Library → Curators. Follow switches only affect authors."
                        )
                    SourceSummary(c, sources, busy, other, manage, trusted)
                }
                Section.Import -> {
                    var identity by remember { mutableStateOf("") }
                    Text("Read-only seed. Your local changes remain private.")
                    OutlinedTextField(
                        identity,
                        { if (!it.contains("nsec", true)) identity = it },
                        label = { Text("npub or NIP-05") },
                    )
                    ImportOptions(identity, busy, seed, other)
                    TextButton(amber, enabled = !busy) { Text("Identify with Amber") }
                }
                Section.Taste -> {
                    var reset by remember { mutableLongStateOf(p.getLong("resetAt", 0)) }
                    Text(
                        if (reset == 0L)
                            "Recommendations use your private reactions, boosts, saves, highlights and feedback. Manage chosen curators in Library."
                        else
                            "Only actions after the reset influence taste. Chosen curators stay active. Your Library and reading history are intact."
                    )
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            reset = if (reset == 0L) now() else 0L
                            p.edit {
                                putLong("resetAt", reset)
                                putInt("testOffset", 0)
                            }
                        },
                    ) {
                        Text(if (reset == 0L) "Reset taste history" else "Use all actions again")
                    }
                }
                Section.Media -> {
                    ImagePreference()
                    PreviewPreference()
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
                }
                Section.Storage -> StorageForm(c)
                Section.Diagnostics -> {
                    Text(
                        "Diakrisis ${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (issue != null && issue.built == p.getLong("measuredBuild", -1)) {
                        Heading("Last reading list build")
                        Text(p.getString("buildDetails", "").orEmpty())
                    }
                    ReportButton(c, building)

                    if (building) Text("Building your reading list…")
                    else if (!p.contains("localReport"))
                        Text("A local report will be available after your next build.")
                }
            }
        }
    }
}

private enum class Section(val label: String) {
    Home("Settings"),
    Schedule("Reading schedule"),
    Sources("Follow sources"),
    Import("Add npub or NIP-05"),
    Taste("Recommendations"),
    Media("Privacy and media"),
    Storage("Storage and relays"),
    Diagnostics("Diagnostics"),
}

@Composable
private fun MenuRow(section: Section, summary: String, open: (Section) -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clickable(role = androidx.compose.ui.semantics.Role.Button) { open(section) }
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(section.label, style = MaterialTheme.typography.titleMedium)
            Text(summary, style = MaterialTheme.typography.bodySmall)
        }
        Text(
            "›",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.primary,
        )
    }
    HorizontalDivider()
}

@Composable
private fun ScheduleForm(c: Context, started: Boolean) {
    val p = c.prefs()
    var size by rememberSaveable { mutableStateOf(p.getInt("size", 25).toString()) }
    var times by rememberSaveable { mutableStateOf(p.getString("times", "07:00,19:00")!!) }
    var message by remember { mutableStateOf("") }
    OutlinedTextField(
        size,
        {
            size = it
            message = ""
        },
        Modifier.fillMaxWidth(),
        label = { Text("Cards per reading list") },
        singleLine = true,
    )
    OutlinedTextField(
        times,
        {
            times = it
            message = ""
        },
        Modifier.fillMaxWidth(),
        label = { Text("Local times") },
        supportingText = { Text("Separate times with commas, e.g. 07:00,19:00") },
    )
    Button({
        val schedule = runCatching {
            val format =
                DateTimeFormatter.ofPattern("HH:mm")
                    .withResolverStyle(java.time.format.ResolverStyle.STRICT)
            times
                .split(",")
                .map { LocalTime.parse(it.trim(), format) }
                .distinct()
                .sorted()
                .joinToString(",")
        }
            .getOrNull()
        val count = size.toIntOrNull()
        if (count == null || count <= 0 || schedule == null)
            message = "Enter a positive card count and times in HH:mm format."
        else {
            p.edit {
                putInt("size", count)
                putString("times", schedule)
            }
            if (started) c.plan()
            times = schedule
            message = "Schedule saved"
        }
    }) {
        Text("Save schedule")
    }
    if (message.isNotEmpty()) Text(message)
}

@Composable
private fun StorageForm(c: Context) {
    val p = c.prefs()
    var days by rememberSaveable { mutableStateOf(p.getInt("days", 30).toString()) }
    var urls by rememberSaveable { mutableStateOf(p.getString("relays", defaults)!!) }
    var message by remember { mutableStateOf("") }
    Text(
        "Older cached posts are removed when no longer needed. Your private actions stay in Library."
    )
    OutlinedTextField(
        days,
        {
            days = it
            message = ""
        },
        Modifier.fillMaxWidth(),
        label = { Text("Cache days") },
        singleLine = true,
    )
    OutlinedTextField(
        urls,
        {
            urls = it
            message = ""
        },
        Modifier.fillMaxWidth(),
        label = { Text("Fallback relays") },
        supportingText = { Text("Separate wss:// addresses with spaces.") },
    )
    Button({
        val duration = days.toIntOrNull()
        val relays = urls.trim().split(Regex("""\s+"""))
        if (duration == null || duration <= 0 || !relays.all { it.isRelay() })
            message = "Enter a positive number of days and valid wss:// addresses."
        else {
            p.edit {
                putInt("days", duration)
                putString("relays", relays.joinToString(" "))
            }
            message = "Storage and relays saved"
        }
    }) {
        Text("Save storage and relays")
    }
    if (message.isNotEmpty()) Text(message)
}

enum class SourceOperation {
    Refresh,
    Remove,
}

@Composable
private fun SourceSummary(
    c: Context,
    sources: Sources,
    busy: Boolean,
    other: (String, ImportMode) -> Unit,
    manage: (Source, SourceOperation) -> Unit,
    trusted: Set<String>,
) {
    val p = c.prefs()
    var disabled by remember {
        mutableStateOf(p.getStringSet("disabledSources", emptySet()).orEmpty().toSet())
    }

    var confirm by remember { mutableStateOf<Pair<Source, SourceOperation>?>(null) }
    val active = remember(sources, disabled) { sources.enabled(disabled).keys.size }
    val groups = sources.members.keys.filterNot { it.possible }
    fun select(next: Set<String>) {
        disabled = next
        p.edit {
            putStringSet("disabledSources", next)
            putInt("testOffset", 0)
        }
    }
    if (sources.members.isEmpty()) return

    Text("$active distinct follows for the next list. Changes leave your current list intact.")
    Text("Sources can overlap. A shared follow stays active while any of its sources is enabled.")
    if (disabled.isNotEmpty())
        TextButton(enabled = !busy, onClick = { select(emptySet()) }) { Text("Enable all sources") }
    if (active == 0 && trusted.isEmpty())
        Text(
            "Enable a source before building another list.",
            color = MaterialTheme.colorScheme.error,
        )
    var showMatches by rememberSaveable { mutableStateOf(false) }
    val matches = sources.members.keys.count { it.possible }
    sources.members.entries
        .sortedBy { it.key.possible }
        .forEach { (source, keys) ->
            if (source.possible && !showMatches) return@forEach
            var showKey by rememberSaveable(source.id) { mutableStateOf(false) }
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(source.title, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (!source.possible)
                    Switch(
                        source.id !in disabled,
                        { on -> select(if (on) disabled - source.id else disabled + source.id) },
                        enabled = !busy,
                    )
            }
            Text("${keys.size} current follows")
            source.owner?.let { npub ->
                TextButton({ showKey = !showKey }) {
                    Text(if (showKey) "Hide public key" else "Show public key")
                }
                if (publicKey(npub) !in trusted)
                    TextButton({ other(npub, ImportMode.Trust) }, enabled = !busy) {
                        Text("Trust their taste")
                    }
                if (showKey)
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        Text(npub, style = MaterialTheme.typography.bodySmall)
                    }
            }
            if (source.possible) {
                Text(
                    "A cached match is unconfirmed. Importing this public key records the source and adds any missing follows."
                )
                TextButton(
                    enabled = !busy,
                    onClick = { other(requireNotNull(source.owner), ImportMode.Bulk) },
                ) {
                    Text("Preview this list")
                }
            } else
                FlowRow {
                    TextButton(
                        enabled = !busy,
                        onClick = { select(groups.map { it.id }.toSet() - source.id) },
                    ) {
                        Text("Use only")
                    }
                    if (source.owner != null)
                        SourceOperation.entries.forEach { op ->
                            TextButton(enabled = !busy, onClick = { confirm = source to op }) {
                                Text(op.name)
                            }
                        }
                }
        }
    if (matches > 0)
        TextButton({ showMatches = !showMatches }) {
            Text(if (showMatches) "Hide cached matches" else "Show cached matches ($matches)")
        }
    confirm?.let { (source, op) ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("${op.name} this source?") },
            text = {
                Text(
                    source.title +
                        "\n\n" +
                        if (op == SourceOperation.Remove)
                            "Remove this import and its exclusive follows. Shared and individually added follows stay in Library. This does not change any public list."
                        else
                            "Replace this import with the latest verified public list. Missing people will be added even if you unfollowed them locally. Exclusive follows no longer on the list will be removed."
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        confirm = null
                        manage(source, op)
                    },
                ) {
                    Text(op.name)
                }
            },
            dismissButton = { TextButton({ confirm = null }) { Text("Cancel") } },
        )
    }
}
