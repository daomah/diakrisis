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
