package org.diakrisis.app

import com.vitorpamplona.quartz.nip01Core.relay.normalizer.NormalizedRelayUrl
import com.vitorpamplona.quartz.nip01Core.relay.sockets.WebSocket
import com.vitorpamplona.quartz.nip01Core.relay.sockets.WebSocketListener
import com.vitorpamplona.quartz.nip01Core.relay.sockets.WebsocketBuilder
import com.vitorpamplona.quartz.nip01Core.relay.sockets.okhttp.BasicOkHttpWebSocket

// Quartz Android 2.15.1 exposes its socket builder but keeps the client class runtime-only.
// Bind the bundled client once, without adding another HTTP dependency.
private val sharedTransport: WebsocketBuilder by lazy {
    val builder = Class.forName("okhttp3.OkHttpClient\$Builder")
    val config = builder.getConstructor().newInstance()
    builder.getMethod("followRedirects", Boolean::class.javaPrimitiveType).invoke(config, false)
    val client = requireNotNull(builder.getMethod("build").invoke(config))
    val factory: (Any) -> Any = { client }
    BasicOkHttpWebSocket.Builder::class
        .java
        .getConstructor(Function1::class.java)
        .newInstance(factory)
}

fun allowedFrame(msg: String) = msg.startsWith("[\"REQ\",") || msg.startsWith("[\"CLOSE\",")

private val readOnly by lazy {
    object : WebsocketBuilder by sharedTransport {
        override fun build(url: NormalizedRelayUrl, out: WebSocketListener): WebSocket {
            require(url.url.isRelay())
            val socket = sharedTransport.build(url, out)
            return object : WebSocket by socket {
                override fun send(msg: String) = allowedFrame(msg) && socket.send(msg)
            }
        }
    }
}

fun transport(): WebsocketBuilder = readOnly
