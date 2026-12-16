package org.diakrisis.app

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import com.vitorpamplona.quartz.nip01Core.core.Event

private val nsfw = Regex("""(?i)(?<!\w)#?nsfw(?!\w)""")

fun Event.sensitive() =
    tags.any { tag ->
        tag.firstOrNull() == "content-warning" ||
            (tag.firstOrNull() == "t" && tag.getOrNull(1)?.removePrefix("#").equals("nsfw", true))
    } || nsfw.containsMatchIn(content)

fun Context.autoImages() = prefs().getBoolean("noteImages", false)

@Composable
fun ImagePreference() {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(context.autoImages()) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Automatically load note images", Modifier.weight(1f))
        Switch(
            enabled,
            {
                enabled = it
                context.prefs().edit { putBoolean("noteImages", it) }
            },
        )
    }
    Text(
        "Off by default. Image hosts can see your IP address. Marked sensitive posts stay hidden. Unmarked images may still be explicit.",
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
fun ContentGate(event: Event?, body: @Composable () -> Unit) {
    val warned = remember(event?.id) { event?.sensitive() == true }
    var revealed by remember(event?.id) { mutableStateOf(false) }
    if (warned) {
        Text("Sensitive content", style = MaterialTheme.typography.titleMedium)
        OutlinedButton({ revealed = !revealed }) {
            Text(if (revealed) "Hide content" else "Show content")
        }
    }
    if (!warned || revealed) body()
}
