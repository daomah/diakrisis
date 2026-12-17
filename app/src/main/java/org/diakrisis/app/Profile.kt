package org.diakrisis.app

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.core.net.toUri
import com.vitorpamplona.quartz.nip19Bech32.entities.NPub

internal fun profileIntent(hex: String): Intent {
    require(pubkeyPattern.matches(hex))
    return Intent(Intent.ACTION_VIEW, "nostr:${NPub.create(hex)}".toUri())
        .addCategory(Intent.CATEGORY_BROWSABLE)
}

@Composable
fun ProfileName(
    s: Shelf,
    hex: String,
    modifier: Modifier = Modifier,
    prefix: String = "",
    color: Color = Color.Unspecified,
) {
    var show by remember(hex) { mutableStateOf(false) }
    val name = s.name(hex)
    val valid = pubkeyPattern.matches(hex)
    Text(
        prefix + name,
        modifier.clickable(
            enabled = valid,
            role = Role.Button,
            onClickLabel = "Profile options for $name",
        ) {
            show = true
        },
        color = color,
        fontWeight = FontWeight.Bold,
        textDecoration = if (valid) TextDecoration.Underline else TextDecoration.None,
    )
    if (show) ProfileDialog(s, hex) { show = false }
}

@Composable
internal fun ProfileDialog(s: Shelf, hex: String, dismiss: () -> Unit) {
    val c = LocalContext.current
    val npub = remember(hex) { NPub.create(hex) }
    var status by remember(hex) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(s.name(hex)) },
        text = {
            Column {
                SelectionContainer { Text(npub, style = MaterialTheme.typography.bodyMedium) }
                TextButton({
                    c.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("Nostr public key", npub))
                    status = "Public key copied"
                }) {
                    Text("Copy npub")
                }
                if (status.isNotEmpty()) Text(status)
            }
        },
        confirmButton = {
            TextButton({
                try {
                    c.startActivity(profileIntent(hex))
                    dismiss()
                } catch (_: ActivityNotFoundException) {
                    status = "No compatible app in this Android profile. Copy the npub instead."
                } catch (_: SecurityException) {
                    status = "Android blocked opening this profile. You can copy the npub."
                }
            }) {
                Text("Open in Nostr app")
            }
        },
        dismissButton = { TextButton(dismiss) { Text("Close") } },
    )
}
