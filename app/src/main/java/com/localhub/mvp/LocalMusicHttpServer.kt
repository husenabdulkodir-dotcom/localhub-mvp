package com.localhub.mvp

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.FileInputStream
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

data class MusicTrack(val id: Int, val name: String, val uri: Uri, val size: Long, val mimeType: String)

class LocalMusicHttpServer(private val contentResolver: ContentResolver, private val port: Int = 8080) {
    private val tracks = CopyOnWriteArrayList<MusicTrack>()
    private val nextId = AtomicInteger(1)
    private var serverSocket: ServerSocket? = null
    @Volatile private var running = false

    fun addTrack(uri: Uri): MusicTrack {
        var name = "Track-${nextId.get()}.mp3"
        var size = -1L
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni)
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            }
        } catch (_: Exception) {}
        if (size <= 0L) try { contentResolver.openAssetFileDescriptor(uri, "r")?.use { size = it.length } } catch (_: Exception) {}
        val item = MusicTrack(nextId.getAndIncrement(), name, uri, size, contentResolver.getType(uri) ?: "audio/mpeg")
        tracks.add(item)
        return item
    }

    fun getTracks(): List<MusicTrack> = tracks.toList()

    fun getPlaylistJson(): String {
        val arr = JSONArray()
        for (t in tracks) arr.put(JSONObject().put("id", t.id).put("name", t.name).put("size", t.size))
        return arr.toString()
    }

    fun start(onError: (String) -> Unit) {
        if (running) return
        running = true
        thread(isDaemon = true, name = "music-http-server") {
            try {
                val ss = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(port)) }
                serverSocket = ss
                while (running) {
                    val client = ss.accept()
                    thread(isDaemon = true) { handleClient(client) }
                }
            } catch (e: Exception) {
                if (running) onError("HTTP Music error: ${e.message}")
            }
        }
    }

    fun stop() {
        running = false
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.use { sock ->
                val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                val reqParts = (reader.readLine() ?: return).split(" ")
                if (reqParts.size < 2) return
                val method = reqParts[0].uppercase()
                val path = reqParts[1].substringBefore("?")
                val headers = mutableMapOf<String, String>()
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    val idx = line.indexOf(":")
                    if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                }
                val out = BufferedOutputStream(sock.getOutputStream())
                when {
                    path == "/list" -> {
                        val body = getPlaylistJson().toByteArray(Charsets.UTF_8)
                        out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\nAccess-Control-Allow-Origin: *\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.UTF_8))
                        if (method != "HEAD") out.write(body)
                        out.flush()
                    }
                    path.startsWith("/song/") -> {
                        val id = path.removePrefix("/song/").toIntOrNull()
                        val track = tracks.firstOrNull { it.id == id }
                        if (track == null) sendSimple(out, "404 Not Found", "Track not found")
                        else streamTrack(out, method, track, headers["range"])
                    }
                    else -> sendSimple(out, "404 Not Found", "Not found")
                }
            }
        } catch (_: Exception) {}
    }

    private fun streamTrack(out: BufferedOutputStream, method: String, track: MusicTrack, rangeHeader: String?) {
        val total = track.size
        var start = 0L
        var end = if (total > 0L) total - 1L else -1L
        var isPartial = false
        if (rangeHeader != null && rangeHeader.startsWith("bytes=") && total > 0L) {
            val parts = rangeHeader.removePrefix("bytes=").substringBefore(",").trim().split("-")
            if (parts.size == 2) {
                val sStr = parts[0].trim()
                val eStr = parts[1].trim()
                if (sStr.isEmpty() && eStr.isNotEmpty()) {
                    start = (total - (eStr.toLongOrNull() ?: 0L)).coerceAtLeast(0L)
                    end = total - 1L; isPartial = true
                } else {
                    val pStart = sStr.toLongOrNull()
                    if (pStart != null) {
                        start = pStart.coerceIn(0L, total - 1L)
                        end = eStr.toLongOrNull()?.coerceIn(start, total - 1L) ?: (total - 1L)
                        isPartial = true
                    }
                }
            }
        }
        val contentLen = if (total > 0L) (end - start + 1L) else -1L
        val status = if (isPartial) "206 Partial Content" else "200 OK"
        val hdr = buildString {
            append("HTTP/1.1 $status\r\nContent-Type:${track.mimeType}\r\nAccept-Ranges: bytes\r\nAccess-Control-Allow-Origin: *\r\n")
            if (isPartial && total > 0L) append("Content-Range: bytes $start-$end/$total\r\n")
            if (contentLen >= 0L) append("Content-Length: $contentLen\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(hdr.toByteArray(Charsets.UTF_8))
        if (method != "HEAD") {
            contentResolver.openFileDescriptor(track.uri, "r")?.use { pfd ->
                FileInputStream(pfd.fileDescriptor).use { fis ->
                    if (start > 0L) {
                        try { fis.channel.position(start) } catch (_: Exception) {
                            var sk = 0L
                            while (sk < start) { val s = fis.skip(start - sk); if (s <= 0L) break; sk += s }
                        }
                    }
                    val buf = ByteArray(16 * 1024)
                    var rem = if (contentLen >= 0L) contentLen else Long.MAX_VALUE
                    while (rem > 0L) {
                        val r = fis.read(buf, 0, if (rem < buf.size) rem.toInt() else buf.size)
                        if (r == -1) break
                        out.write(buf, 0, r)
                        if (contentLen >= 0L) rem -= r
                    }
                }
            }
        }
        out.flush()
    }

    private fun sendSimple(out: BufferedOutputStream, status: String, text: String) {
        val b = text.toByteArray(Charsets.UTF_8)
        out.write(("HTTP/1.1 $status\r\nContent-Type: text/plain\r\nContent-Length:${b.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.UTF_8))
        out.write(b); out.flush()
    }
}
