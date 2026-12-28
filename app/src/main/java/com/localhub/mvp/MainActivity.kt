package com.localhub.mvp

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import kotlin.concurrent.thread
import kotlin.math.abs

class MainActivity : Activity() {
    companion object {
        private const val REQ_AUDIO_PERM = 101
        private const val REQ_PICK_MUSIC = 102
        private const val HTTP_PORT = 8080
        private const val WS_PORT = 8081
    }

    private var isHost = true
    private var myIp = "127.0.0.1"
    private var currentTrackId = -1
    private lateinit var intercom: UdpIntercom
    private var httpServer: LocalMusicHttpServer? = null
    private var wsServer: SyncWsServer? = null
    private var wsClient: SyncWsClient? = null
    private lateinit var audioPlayer: ExoPlayer
    private lateinit var videoPlayer: ExoPlayer
    private lateinit var statusTv: TextView
    private lateinit var callStatusTv: TextView
    private lateinit var musicStatusTv: TextView
    private lateinit var videoStatusTv: TextView
    private lateinit var hostBtn: Button
    private lateinit var clientBtn: Button
    private lateinit var hostIpInput: EditText
    private lateinit var wsUrlInput: EditText
    private lateinit var connectBtn: Button
    private lateinit var callToggleBtn: Button
    private lateinit var muteBtn: Button
    private lateinit var pickMusicBtn: Button
    private lateinit var trackListBox: LinearLayout
    private lateinit var videoUrlInput: EditText
    private lateinit var playerView: PlayerView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        myIp = NetworkUtils.getLocalIpAddress()
        intercom = UdpIntercom(getSystemService(Context.AUDIO_SERVICE) as? AudioManager)
        audioPlayer = ExoPlayer.Builder(this).build()
        videoPlayer = ExoPlayer.Builder(this).build()
        buildUi()
        applyModeUi()
    }

    private fun buildUi() {
        val scroll = ScrollView(this).apply { setBackgroundColor(Color.parseColor("#0F172A")); isFillViewport = true }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(18), dp(14), dp(36)) }
        root.addView(TextView(this).apply { text = "LocalHub MVP"; textSize = 22f; setTypeface(null, Typeface.BOLD); setTextColor(Color.WHITE) })
        root.addView(TextView(this).apply {
            text = "IP HP kamu: $myIp  \vert{}  HTTP:$HTTP_PORT  WS:$WS_PORT  UDP:${UdpIntercom.PORT}"
            textSize = 12f; setTextColor(Color.parseColor("#94A3B8")); setPadding(0, dp(2), 0, dp(10))
        })

        val netCard = makeCard()
        netCard.addView(makeSectionTitle("1. Mode & Koneksi"))
        val modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        hostBtn = makeBtn("Mode HOST", "#3B82F6").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) }
            setOnClickListener { isHost = true; applyModeUi() }
        }
        clientBtn = makeBtn("Mode CLIENT", "#334155").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(6) }
            setOnClickListener { isHost = false; applyModeUi() }
        }
        modeRow.addView(hostBtn); modeRow.addView(clientBtn); netCard.addView(modeRow)
        netCard.addView(makeLabel("IP Host (untuk Telepon & Musik Offline)"))
        hostIpInput = makeInput("192.168.43.1", InputType.TYPE_CLASS_TEXT).apply { setText("192.168.43.1") }
        netCard.addView(hostIpInput)
        netCard.addView(makeLabel("URL WebSocket Sync (kosong = otomatis dari IP Host)"))
        wsUrlInput = makeInput("ws://192.168.43.1:$WS_PORT atau wss://server-kamu", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        netCard.addView(wsUrlInput)
        connectBtn = makeBtn("Mulai Host Server", "#10B981").apply { setOnClickListener { startNetwork() } }
        netCard.addView(connectBtn)
        statusTv = TextView(this).apply { text = "Status: Belum aktif"; textSize = 12f; setTextColor(Color.parseColor("#CBD5E1")); setPadding(0, dp(6), 0, 0) }
        netCard.addView(statusTv); root.addView(netCard)

        val callCard = makeCard()
        callCard.addView(makeSectionTitle("2. Teleponan Offline (UDP Hotspot)"))
        val callRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        callToggleBtn = makeBtn("Mulai Telepon", "#2563EB").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) }
            setOnClickListener { toggleCall() }
        }
        muteBtn = makeBtn("Mic: ON", "#475569").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(6) }
            setOnClickListener {
                intercom.isMuted = !intercom.isMuted
                text = if (intercom.isMuted) "Mic: MUTE" else "Mic: ON"
                background = rounded(if (intercom.isMuted) "#B45309" else "#475569")
            }
        }
        callRow.addView(callToggleBtn); callRow.addView(muteBtn); callCard.addView(callRow)
        callStatusTv = TextView(this).apply { text = "Status telepon: Standby"; textSize = 12f; setTextColor(Color.parseColor("#CBD5E1")); setPadding(0, dp(6), 0, 0) }
        callCard.addView(callStatusTv); root.addView(callCard)

        val musicCard = makeCard()
        musicCard.addView(makeSectionTitle("3. Music Sharing (Offline + Sync)"))
        val musicTopRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        pickMusicBtn = makeBtn("Pilih MP3 (Host)", "#6366F1").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6) }
            setOnClickListener { pickMusicFiles() }
        }
        val refreshMusicBtn = makeBtn("Muat Playlist", "#334155").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(6) }
            setOnClickListener { loadPlaylistFromHost() }
        }
        musicTopRow.addView(pickMusicBtn); musicTopRow.addView(refreshMusicBtn); musicCard.addView(musicTopRow)

        val musicCtrlRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, 0) }
        musicCtrlRow.addView(makeBtn("Play Sync", "#10B981").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(4) }
            setOnClickListener {
                if (currentTrackId > 0) {
                    val pos = audioPlayer.currentPosition
                    videoPlayer.pause(); audioPlayer.play(); sendSync("MUSIC_PLAY|$currentTrackId|$pos")
                }
            }
        })
        musicCtrlRow.addView(makeBtn("Pause Sync", "#EAB308").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(4); rightMargin = dp(4) }
            setOnClickListener { val pos = audioPlayer.currentPosition; audioPlayer.pause(); sendSync("MUSIC_PAUSE|$pos") }
        })
        musicCtrlRow.addView(makeBtn("+10s Sync", "#334155").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(4) }
            setOnClickListener { val target = audioPlayer.currentPosition + 10_000L; audioPlayer.seekTo(target); sendSync("MUSIC_SEEK|$target") }
        })
        musicCard.addView(musicCtrlRow)
        musicStatusTv = TextView(this).apply { text = "Belum ada lagu dipilih"; textSize = 12f; setTextColor(Color.parseColor("#CBD5E1")); setPadding(0, dp(6), 0, dp(4)) }
        musicCard.addView(musicStatusTv)
        trackListBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        musicCard.addView(trackListBox); root.addView(musicCard)

        val videoCard = makeCard()
        videoCard.addView(makeSectionTitle("4. Stream Film / Watch Party (Online)"))
        videoCard.addView(makeLabel("Link langsung .mp4 atau .m3u8 (HLS)"))
        videoUrlInput = makeInput("https://.../film.mp4 atau .m3u8", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        videoCard.addView(videoUrlInput)
        videoCard.addView(makeBtn("Load Film & Sinkron ke Semua", "#3B82F6").apply {
            setOnClickListener {
                val url = videoUrlInput.text.toString().trim()
                if (url.isEmpty()) { toast("Masukkan URL .mp4 atau .m3u8 dulu"); return@setOnClickListener }
                loadVideoLocal(url); sendSync("VIDEO_LOAD|$url")
            }
        })
        val vidCtrlRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, 0) }
        vidCtrlRow.addView(makeBtn("Play", "#10B981").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(3) }
            setOnClickListener { audioPlayer.pause(); val pos = videoPlayer.currentPosition; videoPlayer.play(); sendSync("VIDEO_PLAY|$pos") }
        })
        vidCtrlRow.addView(makeBtn("Pause", "#EAB308").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(3); rightMargin = dp(3) }
            setOnClickListener { val pos = videoPlayer.currentPosition; videoPlayer.pause(); sendSync("VIDEO_PAUSE|$pos") }
        })
        vidCtrlRow.addView(makeBtn("+15s", "#334155").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(3); rightMargin = dp(3) }
            setOnClickListener { val pos = videoPlayer.currentPosition + 15_000L; videoPlayer.seekTo(pos); sendSync("VIDEO_SEEK|$pos") }
        })
        vidCtrlRow.addView(makeBtn("Sync", "#6366F1").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(3) }
            setOnClickListener { val pos = videoPlayer.currentPosition; sendSync("VIDEO_SEEK|$pos"); toast("Posisi ${pos / 1000}s dikirim") }
        })
        videoCard.addView(vidCtrlRow)
        videoStatusTv = TextView(this).apply { text = "Player siap"; textSize = 12f; setTextColor(Color.parseColor("#CBD5E1")); setPadding(0, dp(6), 0, dp(2)) }
        videoCard.addView(videoStatusTv)
        playerView = PlayerView(this).apply {
            player = videoPlayer
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(230)).apply { topMargin = dp(6) }
            setBackgroundColor(Color.BLACK)
        }
        videoCard.addView(playerView); root.addView(videoCard)
        scroll.addView(root); setContentView(scroll)
    }

    private fun applyModeUi() {
        hostBtn.background = rounded(if (isHost) "#3B82F6" else "#334155")
        clientBtn.background = rounded(if (!isHost) "#3B82F6" else "#334155")
        connectBtn.text = if (isHost) "Mulai Host Server" else "Sambungkan ke Host"
        pickMusicBtn.isEnabled = isHost
        pickMusicBtn.alpha = if (isHost) 1f else 0.45f
        hostIpInput.isEnabled = !isHost
        if (isHost) { myIp = NetworkUtils.getLocalIpAddress(); hostIpInput.setText(myIp) }
    }

    private fun startNetwork() {
        stopNetworkOnly()
        if (isHost) {
            myIp = NetworkUtils.getLocalIpAddress()
            hostIpInput.setText(myIp)
            httpServer = LocalMusicHttpServer(contentResolver, HTTP_PORT).also { srv ->
                srv.start { err -> runOnUiThread { statusTv.text = err } }
            }
            val customWs = wsUrlInput.text.toString().trim()
            if (customWs.isNotEmpty()) connectWsClient(customWs)
            else wsServer = SyncWsServer(
                port = WS_PORT,
                onMessageText = { msg -> runOnUiThread { handleSyncMessage(msg) } },
                onClientCount = { count -> runOnUiThread { statusTv.text = "Host aktif | IP: $myIp | Client terhubung: $count" } },
                onStatus = { s -> runOnUiThread { statusTv.text = "Host aktif | IP: $myIp | $s" } }
            ).also { it.start() }
            statusTv.text = "Host aktif | IP: $myIp | HTTP:$HTTP_PORT WS:$WS_PORT"
        } else {
            val hostIp = hostIpInput.text.toString().trim()
            val wsUrl = wsUrlInput.text.toString().trim().ifEmpty { "ws://$hostIp:$WS_PORT" }
            statusTv.text = "Menyambungkan ke $wsUrl ..."
            connectWsClient(wsUrl)
            loadPlaylistFromHost()
        }
    }

    private fun connectWsClient(wsUrl: String) {
        try {
            wsClient = SyncWsClient(
                serverUri = URI(wsUrl),
                onOpenCb = { runOnUiThread { statusTv.text = "Terhubung ke Sync Server: $wsUrl" } },
                onMsgCb = { msg -> runOnUiThread { handleSyncMessage(msg) } },
                onCloseCb = { reason -> runOnUiThread { statusTv.text = "WS terputus: $reason" } }
            ).also { it.connect() }
        } catch (e: Exception) { statusTv.text = "URL WS tidak valid: ${e.message}" }
    }

    private fun stopNetworkOnly() {
        try { wsClient?.close() } catch (_: Exception) {}; wsClient = null
        try { wsServer?.stop(500) } catch (_: Exception) {}; wsServer = null
        httpServer?.stop(); httpServer = null
    }

    private fun toggleCall() {
        if (intercom.isRunning) {
            intercom.stop(); callToggleBtn.text = "Mulai Telepon"; callToggleBtn.background = rounded("#2563EB")
            callStatusTv.text = "Status telepon: Berhenti"; return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_AUDIO_PERM); return
        }
        startCallNow()
    }

    private fun startCallNow() {
        val targetIp = hostIpInput.text.toString().trim()
        if (!isHost && targetIp.isEmpty()) { toast("Isi IP Host dulu"); return }
        intercom.start(isHost, targetIp) { msg -> runOnUiThread { callStatusTv.text = msg } }
        callToggleBtn.text = "Tutup Telepon"; callToggleBtn.background = rounded("#EF4444")
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_AUDIO_PERM) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) startCallNow()
            else toast("Izin mikrofon diperlukan untuk telepon offline")
        }
    }

    private fun pickMusicFiles() {
        if (httpServer == null) { toast("Klik 'Mulai Host Server' dulu"); return }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "audio/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        @Suppress("DEPRECATION") startActivityForResult(intent, REQ_PICK_MUSIC)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK_MUSIC && resultCode == RESULT_OK && data != null) {
            val srv = httpServer ?: return
            val uris = mutableListOf<Uri>()
            val clip = data.clipData
            if (clip != null) for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { uris.add(it) }
            else data.data?.let { uris.add(it) }
            for (u in uris) {
                try { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
                srv.addTrack(u)
            }
            renderTrackList(srv.getTracks().map { Triple(it.id, it.name, it.size) })
            musicStatusTv.text = "${srv.getTracks().size} lagu siap dibagikan"
        }
    }

    private fun loadPlaylistFromHost() {
        if (isHost) { httpServer?.let { renderTrackList(it.getTracks().map { t -> Triple(t.id, t.name, t.size) }) }; return }
        val ip = hostIpInput.text.toString().trim()
        if (ip.isEmpty()) return
        thread(isDaemon = true) {
            try {
                val conn = (URL("http://$ip:$HTTP_PORT/list").openConnection() as HttpURLConnection).apply { connectTimeout = 4000; readTimeout = 4000 }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                val arr = JSONArray(body)
                val items = List(arr.length()) { i -> val o = arr.getJSONObject(i); Triple(o.getInt("id"), o.getString("name"), o.optLong("size", 0L)) }
                runOnUiThread { renderTrackList(items); musicStatusTv.text = "Playlist dimuat: ${items.size} lagu" }
            } catch (e: Exception) { runOnUiThread { musicStatusTv.text = "Gagal ambil playlist: ${e.message}" } }
        }
    }

    private fun renderTrackList(items: List<Triple<Int, String, Long>>) {
        trackListBox.removeAllViews()
        for ((id, name, _) in items) {
            trackListBox.addView(makeBtn("Putar: $name", "#334155").apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) }
                setOnClickListener { playTrackById(id, 0L, broadcast = true, label = name) }
            })
        }
    }

    private fun playTrackById(id: Int, posMs: Long, broadcast: Boolean, label: String? = null) {
        val ip = if (isHost) "127.0.0.1" else hostIpInput.text.toString().trim()
        videoPlayer.pause()
        if (currentTrackId != id) {
            currentTrackId = id
            audioPlayer.setMediaItem(MediaItem.fromUri("http://$ip:$HTTP_PORT/song/$id"))
            audioPlayer.prepare()
        }
        if (abs(audioPlayer.currentPosition - posMs) > 1500L) audioPlayer.seekTo(posMs)
        audioPlayer.play()
        musicStatusTv.text = "Memutar: ${label ?: "Track #$id"}"
        if (broadcast) sendSync("MUSIC_PLAY|$id|$posMs")
    }

    private fun loadVideoLocal(url: String) {
        audioPlayer.pause(); videoPlayer.setMediaItem(MediaItem.fromUri(url)); videoPlayer.prepare()
        videoStatusTv.text = "Film dimuat: $url"
    }

    private fun sendSync(msg: String) {
        val srv = wsServer; val client = wsClient
        thread(isDaemon = true) {
            try { srv?.broadcast(msg) } catch (_: Exception) {}
            if (client != null && client.isOpen) try { client.send(msg) } catch (_: Exception) {}
        }
    }

    private fun handleSyncMessage(msg: String) {
        when {
            msg.startsWith("MUSIC_PLAY|") -> {
                val p = msg.split("|")
                val id = p.getOrNull(1)?.toIntOrNull() ?: return
                playTrackById(id, p.getOrNull(2)?.toLongOrNull() ?: 0L, broadcast = false)
            }
            msg.startsWith("MUSIC_PAUSE|") -> {
                val pos = msg.substringAfter("|").toLongOrNull() ?: 0L
                audioPlayer.pause(); audioPlayer.seekTo(pos); musicStatusTv.text = "Musik dijeda di ${pos / 1000}s"
            }
            msg.startsWith("MUSIC_SEEK|") -> audioPlayer.seekTo(msg.substringAfter("|").toLongOrNull() ?: 0L)
            msg.startsWith("VIDEO_LOAD|") -> {
                val url = msg.substringAfter("|"); videoUrlInput.setText(url); loadVideoLocal(url)
            }
            msg.startsWith("VIDEO_PLAY|") -> {
                val pos = msg.substringAfter("|").toLongOrNull() ?: 0L
                audioPlayer.pause()
                if (abs(videoPlayer.currentPosition - pos) > 1500L) videoPlayer.seekTo(pos)
                videoPlayer.play(); videoStatusTv.text = "Film berjalan (sync ${pos / 1000}s)"
            }
            msg.startsWith("VIDEO_PAUSE|") -> {
                val pos = msg.substringAfter("|").toLongOrNull() ?: 0L
                videoPlayer.pause(); videoPlayer.seekTo(pos); videoStatusTv.text = "Film dijeda (sync ${pos / 1000}s)"
            }
            msg.startsWith("VIDEO_SEEK|") -> {
                val pos = msg.substringAfter("|").toLongOrNull() ?: 0L
                videoPlayer.seekTo(pos); videoStatusTv.text = "Loncat ke ${pos / 1000}s"
            }
        }
    }

    private fun makeCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; background = rounded("#1E293B", 12)
        setPadding(dp(12), dp(12), dp(12), dp(12))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) }
    }

    private fun makeSectionTitle(title: String): TextView = TextView(this).apply {
        text = title; textSize = 15f; setTypeface(null, Typeface.BOLD); setTextColor(Color.WHITE); setPadding(0, 0, 0, dp(8))
    }

    private fun makeLabel(label: String): TextView = TextView(this).apply {
        text = label; textSize = 11f; setTextColor(Color.parseColor("#94A3B8")); setPadding(0, dp(6), 0, dp(2))
    }

    private fun makeInput(hintText: String, type: Int): EditText = EditText(this).apply {
        hint = hintText; inputType = type; textSize = 13f
        setTextColor(Color.WHITE); setHintTextColor(Color.parseColor("#64748B"))
        background = rounded("#0F172A", 8); setPadding(dp(10), dp(8), dp(10), dp(8))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) }
    }

    private fun makeBtn(label: String, colorHex: String): Button = Button(this).apply {
        text = label; isAllCaps = false; textSize = 12f
        setTextColor(Color.WHITE); background = rounded(colorHex, 8); setPadding(dp(10), dp(8), dp(10), dp(8))
    }

    private fun rounded(colorHex: String, radiusDp: Int = 8): GradientDrawable =
        GradientDrawable().apply { setColor(Color.parseColor(colorHex)); cornerRadius = dp(radiusDp).toFloat() }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        super.onDestroy(); intercom.stop(); stopNetworkOnly(); audioPlayer.release(); videoPlayer.release()
    }
}
