package com.localhub.mvp

import org.java_websocket.WebSocket
import org.java_websocket.client.WebSocketClient
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.handshake.ServerHandshake
import org.java_websocket.server.WebSocketServer
import java.net.InetSocketAddress
import java.net.URI

class SyncWsServer(
    port: Int,
    private val onMessageText: (String) -> Unit,
    private val onClientCount: (Int) -> Unit,
    private val onStatus: (String) -> Unit
) : WebSocketServer(InetSocketAddress(port)) {
    init { isReuseAddr = true }
    override fun onStart() { onStatus("WS Server siap di port $port") }
    override fun onOpen(conn: WebSocket?, handshake: ClientHandshake?) { onClientCount(connections.size) }
    override fun onClose(conn: WebSocket?, code: Int, reason: String?, remote: Boolean) { onClientCount(connections.size) }
    override fun onMessage(conn: WebSocket?, message: String?) {
        if (message == null) return
        for (c in connections) {
            if (c != conn && c.isOpen) {
                try { c.send(message) } catch (_: Exception) {}
            }
        }
        onMessageText(message)
    }
    override fun onError(conn: WebSocket?, ex: Exception?) {
        if (ex != null) onStatus("WS Server error: ${ex.message}")
    }
}

class SyncWsClient(
    serverUri: URI,
    private val onOpenCb: () -> Unit,
    private val onMsgCb: (String) -> Unit,
    private val onCloseCb: (String) -> Unit
) : WebSocketClient(serverUri) {
    override fun onOpen(handshakedata: ServerHandshake?) { onOpenCb() }
    override fun onMessage(message: String?) { if (message != null) onMsgCb(message) }
    override fun onClose(code: Int, reason: String?, remote: Boolean) {
        onCloseCb(reason?.takeIf { it.isNotBlank() } ?: "Terputus ($code)")
    }
    override fun onError(ex: Exception?) { onCloseCb(ex?.message ?: "Koneksi WS error") }
}
