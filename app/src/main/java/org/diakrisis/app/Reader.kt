package org.diakrisis.app

import android.graphics.BitmapFactory
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.*
import androidx.core.content.edit
import androidx.core.net.toUri
import com.vitorpamplona.quartz.nip01Core.core.Event
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import org.commonmark.node.*
import org.commonmark.parser.IncludeSourceSpans
import org.commonmark.parser.Parser

object Ink {
    val abyss = Color(0xFF0A0A12)
    val void = Color(0xFF111120)
    val midnight = Color(0xFF1A1A2E)
    val fallen = Color(0xFF252538)
    val steel = Color(0xFF3E4A6B)
    val ash = Color(0xFF5A5A78)
    val lamb = Color(0xFFE8E8F0)
    val theotokos = Color(0xFFC792EA)
    val `deep-violet` = Color(0xFF7B5EA7)
    val firmament = Color(0xFF4FC3F7)
    val halo = Color(0xFFE8C27A)
    val antichrist = Color(0xFFFF4550)
    val martyrdom = Color(0xFFFF6B91)
    val vigil =
        darkColorScheme(
            background = abyss,
            surface = void,
            surfaceContainer = midnight,
            surfaceContainerHigh = steel,
            outlineVariant = fallen,
            onBackground = lamb,
            onSurface = lamb,
            primary = theotokos,
            onPrimary = abyss,
            primaryContainer = `deep-violet`,
            secondary = firmament,
            tertiary = halo,
            onTertiary = abyss,
            error = antichrist,
            errorContainer = martyrdom,
        )
    val pascha =
        lightColorScheme(
            background = lamb,
            surface = lamb,
            onBackground = midnight,
            onSurface = midnight,
            primary = `deep-violet`,
            onPrimary = Color.White,
            tertiary = halo,
            onTertiary = abyss,
        )
}

@Composable
fun Act(label: String, selected: Boolean = false, action: () -> Unit) {
    if (!selected) {
        OutlinedButton(action, contentPadding = actionPadding) { Text(label) }
        return
    }
    FilledTonalButton(
        onClick = action,
        contentPadding = actionPadding,
        colors =
            ButtonDefaults.filledTonalButtonColors(
                containerColor = Ink.halo,
                contentColor = Ink.abyss,
            ),
    ) {
        Text(text = label, color = Ink.abyss)
    }
}

fun remoteBytes(url: String, limit: Int): ByteArray {
    val connection = URL(url).openConnection() as HttpsURLConnection
    connection.instanceFollowRedirects = false
    connection.connectTimeout = 5000
    connection.readTimeout = 6000
    try {
        require(connection.responseCode == 200)
        return connection.inputStream.use { input ->
            val bytes = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                require(bytes.size() + n <= limit)
                bytes.write(buffer, 0, n)
            }
            bytes.toByteArray()
        }
    } finally {
        connection.disconnect()
    }
}

@Composable
fun RemoteImage(url: String, modifier: Modifier, showStatus: Boolean = false) {
    var attempt by remember(url) { mutableIntStateOf(0) }
    var finished by remember(url, attempt) { mutableStateOf(false) }
    val image by
        produceState<ImageBitmap?>(null, url, attempt) {
            value =
                withContext(Dispatchers.IO) {
                    runCatching {
                        val bytes = remoteBytes(url, 4_000_000)
                        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                        require(opts.outWidth in 1..8000 && opts.outHeight in 1..8000)
                        opts.inSampleSize =
                            (maxOf(opts.outWidth, opts.outHeight) / 800).coerceAtLeast(1)
                        opts.inJustDecodeBounds = false
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
                    }
                        .getOrNull()
                }
            finished = true
        }
    image?.let { Image(it, "Remote image", modifier) }
        ?: if (showStatus) {
            if (!finished) Text("Loading image…")
            else TextButton({ attempt++ }) { Text("Image unavailable · Retry") }
        } else Unit
}

data class Article(
    val body: AnnotatedString,
    val images: List<String>,
    val links: List<String>,
    val positions: PassageMap,
)

fun markdown(
    source: String,
    quotes: List<String>,
    size: Int,
    anchored: List<LocalAction> = emptyList(),
    formatText: (String) -> String = { it },
): Article {
    val positions = PassageMap(source)
    val images = mutableListOf<String>()
    val links = mutableListOf<String>()
    val body = buildAnnotatedString {
        fun render(node: Node) {
            val start = length
            when (node) {
                is org.commonmark.node.Text -> append(formatText(node.literal))
                is SoftLineBreak,
                is HardLineBreak -> append("\n")
                is Code -> append(node.literal)
                is FencedCodeBlock -> append(node.literal)
                is IndentedCodeBlock -> append(node.literal)
                is BlockQuote -> append("│  ")
                is ListItem ->
                    append(
                        if (node.parent is OrderedList) {
                            val first = (node.parent as OrderedList).markerStartNumber ?: 1
                            "${first+generateSequence(node.previous) { it.previous }.count()}. "
                        } else "•  "
                    )
                is org.commonmark.node.Image -> {
                    images.add(node.destination)
                    append("[Image] ")
                    addStringAnnotation("image", node.destination, start, length)
                }
                is Link -> links.add(node.destination)
            }
            if (
                length > start &&
                    (node is org.commonmark.node.Text ||
                        node is Code ||
                        node is FencedCodeBlock ||
                        node is IndentedCodeBlock)
            )
                positions.add(
                    node,
                    start,
                    when (node) {
                        is org.commonmark.node.Text -> formatText(node.literal)
                        is Code -> node.literal
                        is FencedCodeBlock -> node.literal
                        is IndentedCodeBlock -> node.literal
                        else -> ""
                    },
                    formatText,
                )
            var child = node.firstChild
            while (child != null) {
                render(child)
                child = child.next
            }
            val style =
                when (node) {
                    is Heading ->
                        SpanStyle(
                            fontSize = (size + 10 - node.level).sp,
                            fontWeight = FontWeight.Bold,
                        )
                    is StrongEmphasis -> SpanStyle(fontWeight = FontWeight.Bold)
                    is Emphasis,
                    is BlockQuote -> SpanStyle(fontStyle = FontStyle.Italic)
                    is Link -> SpanStyle(color = Ink.firmament)
                    is Code,
                    is FencedCodeBlock -> SpanStyle(fontFamily = FontFamily.Monospace)
                    else -> null
                }
            if (node is Link && length > start && webLink(node.destination))
                addStringAnnotation("url", node.destination, start, length)
            if (style != null && length > start) addStyle(style, start, length)
            if (node is Heading || node is org.commonmark.node.Paragraph || node is BlockQuote)
                append("\n\n")
        }
        render(
            Parser.builder()
                .includeSourceSpans(IncludeSourceSpans.BLOCKS_AND_INLINES)
                .build()
                .parse(source)
        )
        val formatted = toAnnotatedString()
        val text = formatted.text
        for ((i, url) in webUrls(text)) {
            if (formatted.getStringAnnotations("url", i, i + url.length).isEmpty()) {
                addStringAnnotation("url", url, i, i + url.length)
                addStyle(SpanStyle(color = Ink.firmament), i, i + url.length)
                links.add(url)
            }
        }
        anchored.mapNotNull(positions::restore).forEach {
            addStyle(SpanStyle(color = Ink.abyss, background = Ink.halo), it.first, it.last + 1)
        }
        Regex("nostr:[A-Za-z0-9]+").findAll(text).forEach {
            addStyle(SpanStyle(color = Ink.firmament), it.range.first, it.range.last + 1)
            links.add(it.value)
        }
        quotes
            .filter { it.isNotBlank() }
            .forEach {
                val i = text.indexOf(it)
                if (i >= 0)
                    addStyle(SpanStyle(color = Ink.abyss, background = Ink.halo), i, i + it.length)
            }
    }
    return Article(body, images.distinct(), links.distinct(), positions)
}

@Composable
fun Reader(event: Event, shelf: Shelf, quotes: List<LocalAction>, highlight: (Passage) -> Unit) {
    val prefs = LocalContext.current.prefs()
    var size by remember { mutableIntStateOf(prefs.getInt("readerSize", 19)) }
    fun resize(next: Int) {
        size = next.coerceIn(14, 36)
        prefs.edit { putInt("readerSize", size) }
    }
    var show by remember(event.id) { mutableStateOf(false) }
    val article =
        remember(event.id, quotes, size, shelf.profiles) {
            markdown(
                event.content,
                quotes.filter { it.quoteStart == null }.map { it.content },
                size,
                quotes,
            ) {
                shelf.readable(it, compactImages = false)
            }
        }
    var active by remember(event.id, article.body.text) { mutableIntStateOf(0) }
    var selection by remember(event.id, article.body.text) { mutableStateOf(TextRange.Zero) }
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(
            { resize(size - 2) },
            Modifier.semantics { contentDescription = "Decrease text size" },
        ) {
            Text("A−")
        }
        TextButton(
            { resize(size + 2) },
            Modifier.semantics { contentDescription = "Increase text size" },
        ) {
            Text("A+")
        }
        if (selection.collapsed)
            Text(
                "Select text to highlight",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.align(androidx.compose.ui.Alignment.CenterVertically),
            )
        else
            Act("Highlight") {
                article.positions
                    .select(active + selection.min, active + selection.max)
                    ?.let(highlight)
                selection = TextRange.Zero
            }
    }
    Column(Modifier.verticalScroll(rememberScrollState()).fillMaxWidth()) {
        Text(event.title, style = MaterialTheme.typography.headlineMedium, color = Ink.lamb)
        ProfileName(shelf, event.pubKey, Modifier.padding(vertical = 8.dp))
        if (article.images.isNotEmpty() && !show)
            TextButton({ show = true }) { Text("Load images") }
        val body = article.body
        @Composable
        fun passage(start: Int, end: Int) {
            if (start >= end) return
            val part = body.subSequence(start, end)
            if (part.text.isBlank()) return
            var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
            BasicTextField(
                TextFieldValue(part, if (active == start) selection else TextRange.Zero),
                {
                    active = start
                    selection = it.selection
                },
                Modifier.fillMaxWidth().padding(vertical = 8.dp).articleLinks(part, { layout }) {
                    runCatching { uri.openUri(it) }
                },
                onTextLayout = { layout = it },
                readOnly = true,
                textStyle =
                    TextStyle(
                        color = Ink.lamb,
                        fontFamily = FontFamily.Serif,
                        fontSize = size.sp,
                        lineHeight = (size * 1.55).sp,
                    ),
            )
        }
        var offset = 0
        for (image in body.getStringAnnotations("image", 0, body.length)) {
            passage(offset, image.start)
            key(image.start, image.item) {
                if (show) RemoteImage(image.item, Modifier.fillMaxWidth(), showStatus = true)
                else TextButton({ show = true }) { Text("Load article images") }
            }
            offset = image.end
        }
        passage(offset, body.length)
        article.links
            .filter { webLink(it) || it.toUri().scheme == "nostr" }
            .forEach { link ->
                TextButton({ runCatching { uri.openUri(link) } }) {
                    Text(shelf.readable(link), maxLines = 2)
                }
            }
    }
}

val actionPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
