package org.diakrisis.app

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalUriHandler
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private const val DEFAULT_LIMIT = 4_000_000L
private const val LARGE_LIMIT = 12_000_000L

// Share the screened DNS resolver and redirect/cookie policy. Respect Android's proxy for images.
private val imageClient by lazy {
    previewClient.newBuilder().proxy(null).callTimeout(12, TimeUnit.SECONDS).build()
}

internal sealed interface ImageResult {
    data class Loaded(val bitmap: ImageBitmap) : ImageResult

    data class Failed(val reason: String) : ImageResult

    data class Redirect(val destination: HttpUrl) : ImageResult

    data object Large : ImageResult
}

internal fun readImage(response: Response, large: Boolean): ImageResult {
    if (response.isRedirect) {
        val target = response.header("Location")?.let { response.request.url.resolve(it) }
        return if (target != null && publicWebUrl(target.toString())) ImageResult.Redirect(target)
        else ImageResult.Failed("Blocked image redirect")
    }
    if (response.code != 200) return ImageResult.Failed("Image host returned HTTP ${response.code}")
    val limit = if (large) LARGE_LIMIT else DEFAULT_LIMIT
    val body = response.body
    if (body.contentLength() > limit || body.source().request(limit + 1))
        return if (large) ImageResult.Failed("Image exceeds 12 MB") else ImageResult.Large
    val bytes = body.source().readByteArray()
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    val invalid = ImageResult.Failed("Unsupported or damaged image")
    if (opts.outWidth <= 0 || opts.outHeight <= 0) return invalid
    val side = maxOf(opts.outWidth, opts.outHeight)
    if (side > 16384) return ImageResult.Failed("Image dimensions too large")
    opts.inSampleSize = 1
    while (side > 1600 * opts.inSampleSize) opts.inSampleSize *= 2
    opts.inJustDecodeBounds = false
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return invalid
    return ImageResult.Loaded(bitmap.asImageBitmap())
}

private fun fetchImage(url: String, large: Boolean): ImageResult =
    try {
        val request = Request.Builder().url(url).header("Accept", "image/*").build()
        imageClient.newCall(request).execute().use { readImage(it, large) }
    } catch (_: InterruptedIOException) {
        ImageResult.Failed("Image request timed out")
    } catch (_: Exception) {
        ImageResult.Failed("Couldn’t load image")
    }

// Only shared by images in one composed note. Leaving it forgets the decision.
class ImagePermissions {
    val allowed = mutableStateMapOf<String, Boolean>()
    val pending = mutableStateMapOf<Any, String>()
}

@Composable
fun RemoteImage(
    url: String,
    modifier: Modifier,
    showStatus: Boolean = false,
    permissions: ImagePermissions? = null,
) {
    key(url) {
        var current by remember { mutableStateOf(url) }
        var redirects by remember { mutableIntStateOf(0) }
        var large by remember { mutableStateOf(false) }
        var attempt by remember { mutableIntStateOf(0) }
        val valid = remember(current) { publicWebUrl(current) && current.toHttpUrlOrNull() != null }
        if (!valid) {
            if (showStatus) Text("Unsupported image address")
        } else
            key(current, attempt, large) {
                val result by
                    produceState<ImageResult?>(null) {
                        value = withContext(Dispatchers.IO) { fetchImage(current, large) }
                    }
                val loaded = result as? ImageResult.Loaded
                if (loaded != null) Image(loaded.bitmap, "Remote image", modifier)
                else if (showStatus)
                    Column {
                        when (val status = result) {
                            null -> Text("Loading image…")
                            is ImageResult.Redirect ->
                                if (redirects < 3) {
                                    val host = status.destination.host
                                    val gate = permissions ?: remember { ImagePermissions() }
                                    RedirectConsent(gate, host) {
                                        current = status.destination.toString()
                                        redirects++
                                        large = false
                                    }
                                } else Text("Too many image redirects")
                            ImageResult.Large ->
                                TextButton({ large = true }) {
                                    Text("Load larger image (up to 12 MB)")
                                }
                            is ImageResult.Failed -> {
                                val handler = LocalUriHandler.current
                                var blocked by remember { mutableStateOf(false) }
                                Text(status.reason)
                                TextButton({ attempt++ }) { Text("Retry") }
                                TextButton({
                                    runCatching { handler.openUri(current) }
                                        .onFailure { blocked = true }
                                }) {
                                    Text("Open image externally")
                                }
                                if (blocked) Text("No app could open this image.")
                            }
                            else -> Unit
                        }
                    }
            }
    }
}

@Composable
internal fun RedirectConsent(gate: ImagePermissions, host: String, load: () -> Unit) {
    val token = remember { Any() }
    DisposableEffect(gate, host) {
        gate.pending[token] = host
        onDispose { gate.pending.remove(token) }
    }
    if (gate.allowed[host] == true) {
        LaunchedEffect(host) { load() }
    } else {
        val group = gate.pending.filterValues { it == host }.keys
        if (group.firstOrNull() == token) {
            Text("Redirected images from this note share your IP address with the new host.")
            TextButton({ gate.allowed[host] = true }) {
                Text("Load images from $host · this note only")
            }
        }
    }
}
