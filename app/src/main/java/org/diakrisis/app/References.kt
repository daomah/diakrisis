package org.diakrisis.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import com.vitorpamplona.quartz.nip19Bech32.bech32.Bech32
import com.vitorpamplona.quartz.nip19Bech32.entities.*

// Only public NIP-19 forms. Never interpret relay hints as permission to connect.
private val token =
    Regex(
        """(?<![\w/])@?(?:nostr:)?((npub|nprofile|note|nevent)1[023456789acdefghjklmnpqrstuvwxyz]{6,})(?!\w)""",
        RegexOption.IGNORE_CASE,
    )

data class Reference(val hex: String, val profile: Boolean)

private fun decode(match: MatchResult): Reference? = runCatching {
    val prefix = match.groupValues[2].lowercase()
    val bytes = Bech32.decodeBytesOrNull(match.groupValues[1].lowercase(), prefix) ?: return null
    val hex =
        when (prefix) {
            "npub" -> NPub.parse(bytes)?.hex
            "nprofile" -> NProfile.parse(bytes)?.hex
            "nevent" -> NEvent.parse(bytes)?.hex
            else -> NNote.parse(bytes)?.hex
        } ?: return null
    if (!pubkeyPattern.matches(hex)) return null
    Reference(hex, prefix == "npub" || prefix == "nprofile")
}
    .getOrNull()

fun references(source: String) = token.findAll(source).take(64).mapNotNull(::decode).toList()

fun Shelf.readable(source: String): String =
    token.replace(source) { m ->
        val ref = decode(m) ?: return@replace m.value
        if (ref.profile) "@" + name(ref.hex)
        else events[ref.hex]?.let { "↳ " + name(it.pubKey) } ?: "↳ Quoted note"
    }

@Composable
fun NoteBody(source: String, s: Shelf) {
    val parts =
        remember(source) {
            token
                .findAll(source)
                .mapNotNull { match ->
                    decode(match)?.takeUnless { it.profile }?.let { match.range to it.hex }
                }
                .toList()
        }
    fun prose(value: String): String = s.readable(value).trim()
    var offset = 0
    parts.forEach { (range, id) ->
        val before = prose(source.substring(offset, range.first))
        if (before.isNotEmpty()) Prose(before)
        val quote = s.events[id]
        Column(
            Modifier.fillMaxWidth()
                .background(Ink.midnight, MaterialTheme.shapes.medium)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (quote == null) {
                Text("Quoted note unavailable", color = Ink.theotokos)
            } else {
                Text(
                    "Quoted from " + s.name(quote.pubKey),
                    color = Ink.theotokos,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    prose(quote.title.ifBlank { quote.content }),
                    fontSize = 17.sp,
                    lineHeight = 25.sp,
                    fontFamily = FontFamily.Serif,
                )
            }
        }
        offset = range.last + 1
    }
    val tail = prose(source.substring(offset))
    if (tail.isNotEmpty()) Prose(tail)
}

@Composable
private fun Prose(text: String) {
    Text(text, fontSize = 20.sp, lineHeight = 30.sp, fontFamily = FontFamily.Serif)
}
