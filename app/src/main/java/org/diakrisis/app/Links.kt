package org.diakrisis.app

import androidx.compose.foundation.gestures.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.style.TextDecoration
import java.net.URI

fun webLink(value: String) = runCatching {
    val uri = URI(value)
    uri.scheme?.lowercase() in setOf("http", "https") && uri.host != null && uri.userInfo == null
}
    .getOrDefault(false)

val webPattern = Regex("""(?i)\bhttps?://[^\s<>"']+""")

fun webUrls(text: String) =
    webPattern.findAll(text).mapNotNull {
        var link = it.value.trimEnd('.', ',', '!', '?', ':', ';', '}', ']')
        while (
            link.endsWith(")") && link.count { c -> c == ')' } > link.count { c -> c == '(' }
        ) link = link.dropLast(1)
        if (webLink(link)) it.range.first to link else null
    }

fun linkedText(text: String) = buildAnnotatedString {
    append(text)
    for ((start, link) in webUrls(text)) addLink(
        LinkAnnotation.Url(
            link,
            TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline)),
        ),
        start,
        start + link.length,
    )
}

// Observe a short tap without consuming scrolling, long press or selection gestures.
fun Modifier.articleLinks(
    text: AnnotatedString,
    layout: () -> TextLayoutResult?,
    open: (String) -> Unit,
) =
    pointerInput(text) {
        awaitEachGesture {
            val down = awaitFirstDown(false, PointerEventPass.Initial)
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.singleOrNull() ?: break
                if (
                    (change.position - down.position).getDistance() > viewConfiguration.touchSlop ||
                        change.uptimeMillis - down.uptimeMillis >=
                            viewConfiguration.longPressTimeoutMillis
                )
                    break
                if (!change.pressed) {
                    val result = layout() ?: break
                    val i = result.getOffsetForPosition(change.position)
                    if (i < text.length && result.getBoundingBox(i).contains(change.position))
                        text.getStringAnnotations("url", i, i + 1).firstOrNull()?.let {
                            open(it.item)
                        }
                    break
                }
            }
        }
    }
