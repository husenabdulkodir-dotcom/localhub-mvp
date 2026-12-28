package com.localhub.mvp

import android.net.Uri
import android.webkit.JavascriptInterface

enum class WatchMode { EXO, YOUTUBE, WEB }

object WatchUrlHelper {
    fun normalizeUrl(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) return ""
        return if (t.startsWith("http://", true) || t.startsWith("https://", true)) t else "https://$t"
    }

    fun isDirectMediaUrl(rawUrl: String): Boolean {
        val clean = rawUrl.trim().lowercase().substringBefore("?").substringBefore("#")
        return clean.endsWith(".mp4") || clean.endsWith(".m3u8") ||
            clean.endsWith(".webm") || clean.endsWith(".mkv")
    }

    fun extractYoutubeId(rawUrl: String): String? {
        return try {
            val uri = Uri.parse(rawUrl.trim())
            val host = (uri.host ?: "").lowercase()
            when {
                host == "youtu.be" || host.endsWith(".youtu.be") ->
                    uri.pathSegments.firstOrNull()?.takeIf { it.length >= 6 }
                host.contains("youtube.com") || host.contains("youtube-nocookie.com") ->
                    uri.getQueryParameter("v")?.takeIf { it.length >= 6 } ?: run {
                        val segs = uri.pathSegments
                        val idx = segs.indexOfFirst {
                            it == "shorts" || it == "embed" || it == "live" || it == "v"
                        }
                        if (idx >= 0 && idx + 1 < segs.size) segs[idx + 1] else null
                    }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    fun detectMode(url: String): WatchMode = when {
        isDirectMediaUrl(url) -> WatchMode.EXO
        extractYoutubeId(url) != null -> WatchMode.YOUTUBE
        else -> WatchMode.WEB
    }

    fun isSniffableStreamUrl(url: String): Boolean {
        val lower = url.lowercase()
        val path = lower.substringBefore("?").substringBefore("#")
        if (path.endsWith(".m3u8")) return true
        return path.endsWith(".mp4") && !lower.contains("preview") && !lower.contains("thumb")
    }
}

class WatchPartyBridge(
    private val onStatusCb: (String) -> Unit,
    private val onReadyCb: (Double) -> Unit,
    private val onPlayerEventCb: (String, Double) -> Unit,
    private val onYtFailCb: (String) -> Unit
) {
    @JavascriptInterface fun onStatus(msg: String) = onStatusCb(msg)
    @JavascriptInterface fun onReady(durationSec: Double) = onReadyCb(durationSec)
    @JavascriptInterface fun onPlayerEvent(action: String, posSec: Double) = onPlayerEventCb(action, posSec)
    @JavascriptInterface fun onYoutubeEmbedFailed(videoId: String) = onYtFailCb(videoId)
}
