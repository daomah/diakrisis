package org.diakrisis.app

import android.content.Context
import android.os.SystemClock
import android.util.LruCache
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.text.HtmlCompat
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.*

data class Preview(val title: String, val description: String)

private val cache = LruCache<String, Pair<Long, Preview>>(64)
private val meta = Regex("""(?is)<meta\s+([^>]{1,4096})>""")
private val attribute = Regex("""(?is)\b(property|name|content)\s*=\s*(["'])(.*?)\2""")
private val titleTag = Regex("""(?is)<title[^>]*>([^<]{1,1024})</title>""")

private fun plain(raw: String, limit: Int) =
    HtmlCompat.fromHtml(raw, HtmlCompat.FROM_HTML_MODE_COMPACT)
        .toString()
        .replace(Regex("""\s+"""), " ")
        .trim()
        .take(limit)

fun parsePreview(html: String): Preview? {
    val fields = mutableMapOf<String, String>()
    meta.findAll(html.substringBefore("</head>")).take(128).forEach { match ->
        val attrs =
            attribute.findAll(match.groupValues[1]).associate {
                it.groupValues[1].lowercase() to it.groupValues[3]
            }
        val key = attrs["property"] ?: attrs["name"] ?: return@forEach
        fields[key.lowercase()] = attrs["content"].orEmpty()
    }
    val title = fields["og:title"] ?: titleTag.find(html)?.groupValues?.get(1).orEmpty()
    val summary = fields["og:description"] ?: fields["description"].orEmpty()
    return Preview(plain(title, 140), plain(summary, 280)).takeIf {
        it.title.isNotBlank() || it.description.isNotBlank()
    }
}

// Screen DNS results in the resolver used for the actual socket, including IP literals.
fun publicAddress(address: InetAddress): Boolean {
    if (
        address.isAnyLocalAddress ||
            address.isLoopbackAddress ||
            address.isSiteLocalAddress ||
            address.isLinkLocalAddress ||
            address.isMulticastAddress
    )
        return false
    val bytes = address.address.map { it.toInt() and 255 }
    val a = bytes[0]
    val b = bytes[1]
    if (bytes.size == 16)
        return a in 32..63 &&
            !(a == 32 &&
                (b == 2 || (b == 1 && (bytes[2] == 0 || bytes[2] == 13 && bytes[3] == 184))))
    return a in 1..223 &&
        !(a == 100 && b in 64..127) &&
        !(a == 192 && b == 0) &&
        !(a == 198 && b in 18..19)
}

internal fun publicWebUrl(url: String): Boolean = runCatching {
    val uri = URI(url)
    val host = uri.host?.lowercase()?.trimEnd('.') ?: return false
    url.length <= 2048 &&
        uri.scheme == "https" &&
        uri.rawUserInfo == null &&
        uri.port in setOf(-1, 443) &&
        '.' in host &&
        ':' !in host &&
        host.any { it.isLetter() } &&
        listOf(".local", ".internal", ".localhost", ".onion").none { host.endsWith(it) }
}
    .getOrDefault(false)

fun previewable(url: String): Boolean = runCatching {
    val uri = URI(url)
    publicWebUrl(url) &&
        !uri.path.orEmpty().substringAfterLast('.').lowercase().let {
            it in
                setOf(
                    "jpeg",
                    "jpg",
                    "png",
                    "gif",
                    "webp",
                    "avif",
                    "heic",
                    "heif",
                    "mp4",
                    "mp3",
                    "pdf",
                    "svg",
                )
        }
}
    .getOrDefault(false)

internal val previewClient by lazy {
    OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .cookieJar(CookieJar.NO_COOKIES)
        .callTimeout(6, TimeUnit.SECONDS)
        .dns(
            object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    val addresses = Dns.SYSTEM.lookup(hostname)
                    if (addresses.isEmpty() || addresses.any { !publicAddress(it) })
                        throw UnknownHostException()
                    return addresses
                }
            }
        )
        .build()
}

private fun fetchPreview(url: String): Preview? {
    require(previewable(url))
    require(
        java.net.ProxySelector.getDefault()?.select(URI(url)).orEmpty().all {
            it.type() == Proxy.Type.DIRECT
        }
    )
    cache.get(url)?.let { if (SystemClock.elapsedRealtime() - it.first < 1800000) return it.second }
    val request = Request.Builder().url(url).header("Accept", "text/html").build()
    require(request.url.host.equals(URI(url).host, true))
    return previewClient.newCall(request).execute().use { response ->
        if (response.code != 200 || response.body.contentType()?.subtype != "html") return@use null
        val input = response.body.byteStream()
        val data = ByteArray(131072)
        var count = 0
        while (count < data.size) {
            val read = input.read(data, count, data.size - count)
            if (read < 1) break
            count += read
        }
        parsePreview(String(data, 0, count, Charsets.UTF_8))?.also {
            cache.put(url, SystemClock.elapsedRealtime() to it)
        }
    }
}

fun Context.automaticPreviews() = prefs().getBoolean("linkPreviews", false)

@Composable
fun PreviewPreference() {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(context.automaticPreviews()) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Automatically preview web links", Modifier.weight(1f))
        Switch(
            enabled,
            {
                enabled = it
                context.prefs().edit { putBoolean("linkPreviews", it) }
            },
        )
    }
    Text(
        "Off by default. Previews request text from the linked site, which can see your IP and the link you read.",
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
fun LinkPreviews(
    text: String,
    visible: Boolean,
    sensitive: Boolean,
    images: Set<String> = emptySet(),
) {
    if (!visible) return
    val automatic = LocalContext.current.automaticPreviews() && !sensitive
    val handler = LocalUriHandler.current
    val urls =
        remember(text, images) {
            webUrls(text)
                .map { it.second }
                .filterNot { it in images }
                .filter(::previewable)
                .distinct()
                .take(2)
                .toList()
        }
    urls.forEach { url ->
        key(url) {
            var load by remember { mutableStateOf(automatic) }
            val host = URI(url).host
            if (!load) TextButton({ load = true }) { Text("Load preview · $host") }
            else {
                var result by remember { mutableStateOf<Preview?>(null) }
                var finished by remember { mutableStateOf(false) }
                LaunchedEffect(url) {
                    result =
                        withContext(Dispatchers.IO) {
                            runCatching { fetchPreview(url) }.getOrNull()
                        }
                    finished = true
                }
                val preview = result
                if (preview != null) {
                    OutlinedCard(
                        onClick = { runCatching { handler.openUri(url) } },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(host, color = MaterialTheme.colorScheme.primary)
                            if (preview.title.isNotBlank())
                                Text(preview.title, fontWeight = FontWeight.Bold)
                            if (preview.description.isNotBlank())
                                Text(
                                    preview.description,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 4,
                                )
                        }
                    }
                } else
                    Text(
                        if (finished) "Preview unavailable · $host" else "Loading preview · $host",
                        style = MaterialTheme.typography.bodySmall,
                    )
            }
        }
    }
}
