package org.diakrisis.app

import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
class TestImages {
    @Test
    fun validPngDecodes() {
        val output = java.io.ByteArrayOutputStream()
        val bitmap =
            android.graphics.Bitmap.createBitmap(20, 10, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)
        val response =
            Response.Builder()
                .request(Request.Builder().url("https://example.org/img.png").build())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("ok")
                .body(output.toByteArray().toResponseBody())
                .build()
        val image = response.use { readImage(it, false) } as ImageResult.Loaded
        assertEquals(20, image.bitmap.width)
        assertEquals(10, image.bitmap.height)
    }

    private fun result(code: Int, location: String = "", size: Int = 0, large: Boolean = false) =
        Response.Builder()
            .request(Request.Builder().url("https://example.org/one.jpg").build())
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("test")
            .header("Location", location)
            .body(ByteArray(size).toResponseBody())
            .build()
            .use { readImage(it, large) }

    @Test
    fun redirectRequiresExplicitHandoffToPublicHttps() {
        val moved = result(302, "/new/one.jpg") as ImageResult.Redirect
        assertEquals("https://example.org/new/one.jpg", moved.destination.toString())
        for (url in
            listOf(
                "http://example.org/x",
                "https://127.0.0.1/x",
                "https://a:b@example.org/x",
            )) assertTrue(result(307, url) is ImageResult.Failed)
    }

    @Test
    fun sizeAndHttpFailuresAreDistinct() {
        assertEquals(ImageResult.Large, result(200, size = 4_000_001))
        assertEquals(
            ImageResult.Failed("Image exceeds 12 MB"),
            result(200, size = 12_000_001, large = true),
        )
        assertEquals(ImageResult.Failed("Image host returned HTTP 403"), result(403))
    }
}
