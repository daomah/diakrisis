package org.diakrisis.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.*
import androidx.core.net.toUri
import com.vitorpamplona.quartz.nip19Bech32.bech32.Bech32
import com.vitorpamplona.quartz.nip19Bech32.entities.*

// Only public NIP-19 forms. Never interpret relay hints as permission to connect.
internal val token =
    Regex(
        """(?<![\w/])(?:https://(?:njump\.me|nostr\.band|primal\.net/p)/)?@?(?:nostr:)?((npub|nprofile|note|nevent)1[023456789acdefghjklmnpqrstuvwxyz]{6,})(?!\w)""",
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

private val imageUrl =
    Regex(
        """https://[^\s<>]+?\.(?:jpe?g|png|webp|gif|avif|heic|heif)(?:[?#][^\s<>]*)?(?=$|[\s,.)!?])""",
        RegexOption.IGNORE_CASE,
    )

fun Shelf.readable(source: String, compactImages: Boolean = true): String =
    token.replace(if (compactImages) imageUrl.replace(source, "[Image]") else source) { m ->
        val ref = decode(m) ?: return@replace m.value
        if (ref.profile) "@" + name(ref.hex)
        else events[ref.hex]?.let { "↳ " + name(it.pubKey) } ?: "↳ Quoted note"
    }

@Composable
fun NoteBody(
    source: String,
    s: Shelf,
    autoImages: Boolean = false,
    declared: Set<String> = emptySet(),
) {
    val permissions = remember(source) { ImagePermissions() }
    val parts =
        remember(source) {
            token
                .findAll(source)
                .mapNotNull { match ->
                    decode(match)?.takeUnless { it.profile }?.let { match.range to it.hex }
                }
                .toList()
        }
    fun prose(value: String) = value.trim()
    var offset = 0
    parts.forEach { (range, id) ->
        val before = prose(source.substring(offset, range.first))
        if (before.isNotEmpty()) Prose(before, s, autoImages, permissions, declared)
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
                ProfileName(s, quote.pubKey, prefix = "Quoted from ", color = Ink.theotokos)
                ContentGate(quote) {
                    Text(
                        profileText(s, quote.title.ifBlank { quote.content }),
                        fontSize = 17.sp,
                        lineHeight = 25.sp,
                        fontFamily = FontFamily.Serif,
                    )
                }
            }
        }
        offset = range.last + 1
    }
    val tail = prose(source.substring(offset))
    if (tail.isNotEmpty()) Prose(tail, s, autoImages, permissions, declared)
}

@Composable
private fun Prose(
    text: String,
    s: Shelf,
    autoImages: Boolean,
    permissions: ImagePermissions,
    declared: Set<String>,
) {
    @Composable
    fun paragraph(value: String) {
        if (value.isNotBlank())
            Text(
                profileText(s, value.trim(), false),
                fontSize = 20.sp,
                lineHeight = 30.sp,
                fontFamily = FontFamily.Serif,
            )
    }
    var start = 0
    for ((position, url) in webUrls(text)) {
        if (url !in declared && !imageUrl.matches(url)) continue
        paragraph(text.substring(start, position))
        key(url, position) {
            var load by remember { mutableStateOf(false) }
            val host = url.toUri().host.orEmpty()
            val label = if (host.length > 32) "…" + host.takeLast(31) else host
            if (load || autoImages)
                RemoteImage(
                    url,
                    Modifier.fillMaxWidth(),
                    showStatus = true,
                    permissions = permissions,
                )
            else TextButton({ load = true }) { Text("Load image · $label") }
        }
        start = position + url.length
    }
    paragraph(text.substring(start))
}

@Composable
internal fun profileText(s: Shelf, source: String, compactImages: Boolean = true): AnnotatedString {
    var selected by remember(source) { mutableStateOf<String?>(null) }
    selected?.let { ProfileDialog(s, it) { selected = null } }
    return buildAnnotatedString {
        val text = if (compactImages) imageUrl.replace(source, "[Image]") else source
        var offset = 0
        for (m in token.findAll(text)) {
            val ref = decode(m) ?: continue
            append(linkedText(text.substring(offset, m.range.first)))
            if (ref.profile) {
                withLink(
                    LinkAnnotation.Clickable(
                        ref.hex,
                        TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline)),
                    ) {
                        selected = ref.hex
                    }
                ) {
                    append("@" + s.name(ref.hex))
                }
            } else append(s.readable(m.value))
            offset = m.range.last + 1
        }
        append(linkedText(text.substring(offset)))
    }
}

// NIP-92 can identify extensionless media without probing arbitrary links.
fun declaredImages(tags: Array<Array<String>>): Set<String> =
    tags
        .asSequence()
        .filter {
            it.firstOrNull() == "imeta" && it.any { field -> field.startsWith("m image/", true) }
        }
        .mapNotNull { tag -> tag.firstOrNull { it.startsWith("url ") }?.removePrefix("url ") }
        .filter(::publicWebUrl)
        .take(32)
        .toSet()
