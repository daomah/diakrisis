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
import com.vitorpamplona.quartz.nip19Bech32.entities.*
import java.time.*
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.*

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
) {
    val current = issue?.scheduled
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
            Button(build, enabled = !building && current <= now()) {
                Text("Build next reading list early")
            }
            if (alphaTesting) {
                OutlinedButton(testBuild, enabled = !building) { Text("Build fresh test list") }
                Text(
                    "Alpha only. Replaces this list without carrying over unread cards. Your schedule and Library stay intact.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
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
        if (issue != null && issue.built == p.getLong("measuredBuild", -1)) {
            Heading("Last reading list build")
            Text(p.getString("buildDetails", "").orEmpty())
        }
        ReportButton(c, building)
        SourceSummary(c, sources, building || changing, seed, manage)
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

enum class SourceOperation {
    Refresh,
    Remove,
}

@Composable
private fun SourceSummary(
    c: Context,
    sources: Sources,
    busy: Boolean,
    seed: (String) -> Unit,
    manage: (Source, SourceOperation) -> Unit,
) {
    val p = c.prefs()
    var disabled by remember {
        mutableStateOf(p.getStringSet("disabledSources", emptySet()).orEmpty().toSet())
    }
    var reset by remember { mutableLongStateOf(p.getLong("resetAt", 0)) }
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
    Heading("Recommendations")
    Text(
        if (reset == 0L) "Recommendations use your private reactions, boosts, saves and highlights."
        else
            "Only actions after the reset influence future recommendations. Your Library and reading history are intact."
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
    if (sources.members.isEmpty()) return
    Heading("Follow sources")
    Text("$active distinct follows for the next list. Changes leave your current list intact.")
    Text("Sources can overlap. A shared follow stays active while any of its sources is enabled.")
    if (disabled.isNotEmpty())
        TextButton(enabled = !busy, onClick = { select(emptySet()) }) { Text("Enable all sources") }
    if (active == 0)
        Text(
            "Enable a source before building another list.",
            color = MaterialTheme.colorScheme.error,
        )
    sources.members.forEach { (source, keys) ->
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
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(npub, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (source.possible) {
            Text(
                "A cached match is unconfirmed. Importing this public key records the source and adds any missing follows."
            )
            TextButton(enabled = !busy, onClick = { seed(requireNotNull(source.owner)) }) {
                Text("Import this list")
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
