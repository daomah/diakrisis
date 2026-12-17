package org.diakrisis.app

import com.vitorpamplona.quartz.nip01Core.relay.normalizer.NormalizedRelayUrl
import com.vitorpamplona.quartz.nip01Core.relay.sockets.WebSocket
import com.vitorpamplona.quartz.nip01Core.relay.sockets.WebSocketListener
import com.vitorpamplona.quartz.nip01Core.relay.sockets.WebsocketBuilder
import com.vitorpamplona.quartz.nip01Core.relay.sockets.okhttp.BasicOkHttpWebSocket

private val sharedTransport: WebsocketBuilder by lazy {
    val client = okhttp3.OkHttpClient.Builder().followRedirects(false).build()
    BasicOkHttpWebSocket.Builder { client }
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
