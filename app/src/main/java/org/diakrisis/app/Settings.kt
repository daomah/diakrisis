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
        if (alphaTesting) {
            Heading("Alpha testing · ${BuildConfig.VERSION_NAME}")
            Button(
                onClick = if (issue == null) build else testBuild,
                modifier = Modifier.fillMaxWidth(),
                enabled = !building,
            ) {
                Text("Build fresh test list")
            }
            Text(
                when {
                    building -> "A reading list is being built."
                    issue == null ->
                        "Build your first list from your follows or starter packs. You can repeat this test anytime."
                    else ->
                        "Replaces this list without carrying over unread cards. Your schedule and Library stay intact."
                },
                style = MaterialTheme.typography.bodySmall,
            )
            HorizontalDivider()
        }
        OutlinedButton(setup) { Text("Revisit reading setup") }
        Heading("Reading schedule")
        Text("Each reading list is a fixed set of notes and articles.")
        if (current != null) {
            Text("Building early uses your next scheduled reading list.")
            Button(build, enabled = !building && current <= now()) {
                Text("Build next reading list early")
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
        SourceSummary(sources)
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

@Composable
private fun SourceSummary(sources: Sources) {
    if (sources.members.isEmpty()) return
    Heading("Follow sources")
    Text("A person can belong to several lists. Each counts once in your follows.")
    sources.members.forEach { (source, keys) ->
        HorizontalDivider()
        Text(source.title, fontWeight = FontWeight.Bold)
        Text("${keys.size} current follows")
        source.owner?.let { npub ->
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(npub, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (source.possible)
            Text(
                "This saved public list overlaps an earlier import. The original source is unknown."
            )
    }
    if (sources.members.keys.any { it.title.startsWith("Earlier import") })
        Text(
            "Earlier versions didn’t save the account. Import it again to record matching follows. This also adds missing follows."
        )
}
