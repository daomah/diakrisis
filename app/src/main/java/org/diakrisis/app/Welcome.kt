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
    other: (String, ImportMode) -> Unit = { _, _ -> },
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
                PreviewPreference()
                Text(
                    if (s.actions.trusted().isNotEmpty())
                        "Sources · ${s.actions.trusted().size} chosen curators and ${s.follows.size} private follows."
                    else if (s.follows.isEmpty()) "We'll start with voices from the featured packs."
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
                            (s.actions.trusted().isNotEmpty() ||
                                s.follows.isNotEmpty() ||
                                s.packs.isNotEmpty() ||
                                s.issue != null),
                ) {
                    Text(
                        if (s.issue != null) "Return to current reading list"
                        else "Build my first reading list"
                    )
                }
                OutlinedButton(packs, Modifier.fillMaxWidth()) { Text("Browse follow packs") }
                TextButton({ go("choose") }) { Text("Change sources") }
            } else if (step == "npub") {
                Heading("Add a public identity")
                OutlinedTextField(
                    address,
                    { if (!it.contains("nsec", true)) address = it },
                    Modifier.fillMaxWidth(),
                    label = { Text("npub or NIP-05") },
                    singleLine = true,
                )
                ImportOptions(address, busy, seed, other)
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
                    Text("Add npub or NIP-05")
                }
                Text(
                    "Amber shares only your public key. Nothing is signed or posted. Your saves and reactions stay on this device.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (s.actions.trusted().isNotEmpty())
                    TextButton({ go("review") }) { Text("Continue with chosen curators") }
                else if (s.follows.isNotEmpty())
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
                    Text(profileText(s, note.content), maxLines = 5)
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

enum class ImportMode {
    Personal,
    Trust,
    Bulk,
}

data class ImportPreview(
    val key: String,
    val label: String,
    val active: Boolean = false,
    val list: Event? = null,
)

@Composable
fun ImportOptions(
    address: String,
    busy: Boolean,
    seed: (String) -> Unit,
    other: (String, ImportMode) -> Unit,
) {
    val enabled = !busy && address.isNotBlank()
    Button({ seed(address.trim()) }, enabled = enabled) { Text("This is me · Import follows") }
    OutlinedButton({ other(address.trim(), ImportMode.Trust) }, enabled = enabled) {
        Text("Trust their taste")
    }
    Text(
        "Use their public picks without copying their follows.",
        style = MaterialTheme.typography.bodySmall,
    )
    TextButton({ other(address.trim(), ImportMode.Bulk) }, enabled = enabled) {
        Text("Import their follows · Preview size")
    }
}
