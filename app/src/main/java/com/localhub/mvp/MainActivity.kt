package com.localhub.mvp

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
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
        private const val REQ_CALL_PERMS = 101
        private const val REQ_PICK_MUSIC = 102
        private const val HTTP_PORT = 8080
        private const val WS_PORT = 8081
    }

    private var isHost = true
    private var callModeOnline = false
    private var selectedMusicMode = false
    private var selectedRouteMode = CallForegroundService.ROUTE_AUTO
    private var myIp = "127.0.0.1"
    private var currentTrackId = -1
    private var watchMode = WatchMode.EXO
    private var suppressRemoteUntilMs = 0L
    private var lastDetectedStream = ""
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    private var httpServer: LocalMusicHttpServer? = null
    private var wsServer: SyncWsServer? = null
    private var wsClient: SyncWsClient? = null
    private lateinit var audioPlayer: ExoPlayer
    private lateinit var videoPlayer: ExoPlayer
    private lateinit var rootScroll: ScrollView
    private lateinit var fullscreenContainer: FrameLayout
    private lateinit var statusTv: TextView
    private lateinit var callStatusTv: TextView
    private lateinit var musicStatusTv: TextView
    private lateinit var videoStatusTv: TextView
    private lateinit var hostBtn: Button
    private lateinit var clientBtn: Button
    private lateinit var hostIpInput: EditText
    private lateinit var wsUrlInput: EditText
    private lateinit var roomCodeInput: EditText
    private lateinit var connectBtn: Button
    private lateinit var callOfflineBtn: Button
    private lateinit var callOnlineBtn: Button
    private lateinit var callToggleBtn: Button
    private lateinit var muteBtn: Button
    private lateinit var profileBtn: Button
    private lateinit var speakerBtn: Button
    private lateinit var pickMusicBtn: Button
    private lateinit var trackListBox: LinearLayout
    private lateinit var videoUrlInput: EditText
    private lateinit var detectedUrlBtn: Button
    private lateinit var playerView: PlayerView
    private lateinit var webView: WebView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        myIp = NetworkUtils.getLocalIpAddress()
        audioPlayer = ExoPlayer.Builder(this).build()
        videoPlayer = ExoPlayer.Builder(this).build()
        buildUi()
        setupVideoPlayerListener()
        setupWebView()
        applyModeUi()
        applyCallModeUi()
    }

    override fun onResume() {
        super.onResume()
        CallForegroundService.listener = { st -> applyCallStateUi(st) }
        applyCallStateUi(CallForegroundService.currentState())
    }

    private fun buildUi() {
        rootScroll = ScrollView(this).apply { setBackgroundColor(Color.parseColor("#0F172A")); isFillViewport = true }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(18), dp(14), dp(36)) }
        root.addView(TextView(this).apply { text = "LocalHub MVP"; textSize = 22f; setTypeface(null, Typeface.BOLD); setTextColor(Color.WHITE) })
        root.addView(TextView(this).apply {
            text = "IP HP kamu: $myIp  |  HTTP:$HTTP_PORT  WS:$WS_PORT  UDP:${UdpIntercom.PORT}"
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
        netCard.addView(makeLabel("URL Server Relay Online (wss://..., kosong = otomatis LAN)"))
        wsUrlInput = makeInput("wss://relay-kamu.domain", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        netCard.addView(wsUrlInput)
        netCard.addView(makeLabel("Kode Room Online (samakan di kedua HP)"))
        roomCodeInput = makeInput("localhub1", InputType.TYPE_CLASS_TEXT).apply { setText("localhub1") }
        netCard.addView(roomCodeInput)
        connectBtn = makeBtn("Mulai Host Server", "#10B981").apply { setOnClickListener { startNetwork() } }
        netCard.addView(connectBtn)
        statusTv = TextView(this).apply { text = "Status: Belum aktif"; textSize = 12f; setTextColor(Color.parseColor("#CBD5E1")); setPadding(0, dp(6), 0, 0) }
        netCard.addView(statusTv); root.addView(netCard)

        val callCard = makeCard()
        callCard.addView(makeSectionTitle("2. Telepon (Background + Layar Mati)"))
        val callModeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, dp(6)) }
        callOfflineBtn = makeBtn("Offline (UDP Hotspot)", "#3B82F6").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(4) }
            setOnClickListener { callModeOnline = false; applyCallModeUi() }
        }
        callOnlineBtn = makeBtn("Online (Relay wss://)", "#334155").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(4) }
            setOnClickListener { callModeOnline = true; applyCallModeUi() }
        }
        callModeRow.addView(callOfflineBtn); callModeRow.addView(callOnlineBtn); callCard.addView(callModeRow)

        val callRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        callToggleBtn = makeBtn("Mulai Telepon", "#2563EB").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f).apply { rightMargin = dp(4) }
            setOnClickListener { toggleCall() }
        }
        muteBtn = makeBtn("Mic: ON", "#475569").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(4) }
            setOnClickListener { sendCallServiceAction(CallForegroundService.ACTION_TOGGLE_MUTE) }
        }
        callRow.addView(callToggleBtn); callRow.addView(muteBtn)
        callCard.addView(callRow)

        val callExtraRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, 0) }
        profileBtn = makeBtn("Profil: Jalan (AEC+NS ON)", "#0284C7").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(4) }
            setOnClickListener { toggleProfileMode() }
        }
        speakerBtn = makeBtn("Audio: Auto", "#059669").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(4) }
            setOnClickListener { cycleRouteMode() }
        }
        callExtraRow.addView(profileBtn); callExtraRow.addView(speakerBtn)
        callCard.addView(callExtraRow)
        callCard.addView(makeLabel("Tombol headset/BT: Play/Pause=Mute, Next=Profil, Prev=Audio, Stop=Tutup."))
        callStatusTv = TextView(this).apply { text = "Status telepon: Standby"; textSize = 12f; setTextColor(Color.parseColor("#CBD5E1")); setPadding(0, dp(4), 0, 0) }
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
        videoCard.addView(makeSectionTitle("4. Watch Party Universal (Online)"))
        videoCard.addView(makeLabel("Link YouTube, .mp4, .m3u8, atau situs video HTML5"))
        videoUrlInput = makeInput("Tempel link YouTube / web / .mp4 / .m3u8", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        videoCard.addView(videoUrlInput)
        videoCard.addView(makeBtn("Load & Sinkron ke Semua", "#3B82F6").apply {
            setOnClickListener {
                val url = WatchUrlHelper.normalizeUrl(videoUrlInput.text.toString())
                if (url.isEmpty()) { toast("Masukkan link video dulu"); return@setOnClickListener }
                videoUrlInput.setText(url)
                loadVideoAuto(url, null)
                sendSync("VIDEO_LOAD|$url")
            }
        })
        val altRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, 0) }
        altRow.addView(makeBtn("Buka Mode Web", "#475569").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(4) }
            setOnClickListener {
                val url = WatchUrlHelper.normalizeUrl(videoUrlInput.text.toString())
                if (url.isEmpty()) { toast("Masukkan link dulu"); return@setOnClickListener }
                videoUrlInput.setText(url)
                loadVideoAuto(url, WatchMode.WEB)
                sendSync("VIDEO_LOAD_WEB|$url")
            }
        })
        detectedUrlBtn = makeBtn("Pakai ExoPlayer", "#059669").apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(4) }
            setOnClickListener {
                if (lastDetectedStream.isNotEmpty()) {
                    loadVideoAuto(lastDetectedStream, WatchMode.EXO)
                    sendSync("VIDEO_LOAD_EXO|$lastDetectedStream")
                }
            }
        }
        altRow.addView(detectedUrlBtn); videoCard.addView(altRow)

        val vidCtrlRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, 0) }
        vidCtrlRow.addView(makeBtn("Play", "#10B981").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(3) }
            setOnClickListener {
                withCurrentVideoPosMs { pos ->
                    audioPlayer.pause(); suppressRemoteUntilMs = System.currentTimeMillis() + 1800L
                    execPlay(pos); sendSync("VIDEO_PLAY|$pos")
                }
            }
        })
        vidCtrlRow.addView(makeBtn("Pause", "#EAB308").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(3); rightMargin = dp(3) }
            setOnClickListener {
                withCurrentVideoPosMs { pos ->
                    suppressRemoteUntilMs = System.currentTimeMillis() + 1800L
                    execPause(pos); sendSync("VIDEO_PAUSE|$pos")
                }
            }
        })
        vidCtrlRow.addView(makeBtn("+15s", "#334155").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(3); rightMargin = dp(3) }
            setOnClickListener {
                withCurrentVideoPosMs { pos ->
                    val target = pos + 15_000L
                    suppressRemoteUntilMs = System.currentTimeMillis() + 1800L
                    execSeek(target); sendSync("VIDEO_SEEK|$target")
                }
            }
        })
        vidCtrlRow.addView(makeBtn("Sync", "#6366F1").apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(3) }
            setOnClickListener {
                withCurrentVideoPosMs { pos -> sendSync("VIDEO_SEEK|$pos"); toast("Posisi ${pos / 1000}s dikirim") }
            }
        })
        videoCard.addView(vidCtrlRow)
        videoStatusTv = TextView(this).apply { text = "Player siap (Exo / YouTube / Web)"; textSize = 12f; setTextColor(Color.parseColor("#CBD5E1")); setPadding(0, dp(6), 0, dp(2)) }
        videoCard.addView(videoStatusTv)

        val stage = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(280)).apply { topMargin = dp(6) }
            setBackgroundColor(Color.BLACK)
        }
        playerView = PlayerView(this).apply {
            player = videoPlayer
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundColor(Color.BLACK)
        }
        webView = WebView(this).apply {
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundColor(Color.BLACK)
        }
        stage.addView(playerView); stage.addView(webView)
        videoCard.addView(stage); root.addView(videoCard)

        rootScroll.addView(root)
        fullscreenContainer = FrameLayout(this).apply { visibility = View.GONE; setBackgroundColor(Color.BLACK) }
        val rootFrame = FrameLayout(this).apply {
            addView(rootScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(fullscreenContainer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        setContentView(rootFrame)
    }

    private fun applyModeUi() {
        hostBtn.background = rounded(if (isHost) "#3B82F6" else "#334155")
        clientBtn.background = rounded(if (!isHost) "#3B82F6" else "#334155")
        connectBtn.text = if (isHost) "Mulai Host Server / Relay" else "Sambungkan ke Host / Relay"
        pickMusicBtn.isEnabled = isHost
        pickMusicBtn.alpha = if (isHost) 1f else 0.45f
        hostIpInput.isEnabled = !isHost
        if (isHost) { myIp = NetworkUtils.getLocalIpAddress(); hostIpInput.setText(myIp) }
    }

    private fun applyCallModeUi() {
        callOfflineBtn.background = rounded(if (!callModeOnline) "#3B82F6" else "#334155")
        callOnlineBtn.background = rounded(if (callModeOnline) "#3B82F6" else "#334155")
    }

    private fun applyCallStateUi(st: CallUiState) {
        if (st.running) {
            callModeOnline = st.online
            selectedMusicMode = st.musicMode
            selectedRouteMode = st.routeMode
            applyCallModeUi()
        }
        callOfflineBtn.isEnabled = !st.running
        callOnlineBtn.isEnabled = !st.running
        callOfflineBtn.alpha = if (st.running) 0.5f else 1f
        callOnlineBtn.alpha = if (st.running) 0.5f else 1f
        callToggleBtn.text = if (st.running) "Tutup Telepon" else "Mulai Telepon"
        callToggleBtn.background = rounded(if (st.running) "#EF4444" else "#2563EB")
        muteBtn.text = if (st.muted) "Mic: MUTE" else "Mic: ON"
        muteBtn.background = rounded(if (st.muted) "#B45309" else "#475569")

        val musicOn = if (st.running) st.musicMode else selectedMusicMode
        profileBtn.text = if (musicOn) "Profil: Musik (AEC+NS OFF)" else "Profil: Jalan (AEC+NS ON)"
        profileBtn.background = rounded(if (musicOn) "#7C3AED" else "#0284C7")

        val routeNow = if (st.running) st.routeMode else selectedRouteMode
        val routeText = when {
            !st.running -> CallForegroundService.routeModeName(routeNow)
            routeNow == CallForegroundService.ROUTE_AUTO -> "Auto (${st.activeRoute})"
            else -> st.activeRoute
        }
        speakerBtn.text = "Audio: $routeText"
        speakerBtn.background = rounded(
            when (routeNow) {
                CallForegroundService.ROUTE_BLUETOOTH -> "#2563EB"
                CallForegroundService.ROUTE_SPEAKER -> "#0D9488"
                CallForegroundService.ROUTE_EARPIECE -> "#475569"
                else -> "#059669"
            }
        )
        callStatusTv.text = "Status telepon: ${st.status}"
    }

    private fun startNetwork() {
        stopNetworkOnly()
        val customWs = wsUrlInput.text.toString().trim()
        val room = roomCodeInput.text.toString().trim().ifEmpty { "localhub1" }
        if (customWs.isNotEmpty()) {
            val syncUrl = OnlineAudioClient.buildChannelUrl(customWs, room, "sync")
            statusTv.text = "Menyambungkan Relay Online ($room)..."
            connectWsClient(syncUrl)
            return
        }
        if (isHost) {
            myIp = NetworkUtils.getLocalIpAddress()
            hostIpInput.setText(myIp)
            httpServer = LocalMusicHttpServer(contentResolver, HTTP_PORT).also { srv ->
                srv.start { err -> runOnUiThread { statusTv.text = err } }
            }
            wsServer = SyncWsServer(
                port = WS_PORT,
                onMessageText = { msg -> runOnUiThread { handleSyncMessage(msg) } },
                onClientCount = { count -> runOnUiThread { statusTv.text = "Host aktif | IP: $myIp | Client terhubung: $count" } },
                onStatus = { s -> runOnUiThread { statusTv.text = "Host aktif | IP: $myIp | $s" } }
            ).also { it.start() }
            statusTv.text = "Host aktif | IP: $myIp | HTTP:$HTTP_PORT WS:$WS_PORT"
        } else {
            val hostIp = hostIpInput.text.toString().trim()
            val wsUrl = "ws://$hostIp:$WS_PORT"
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
        if (CallForegroundService.isRunning) {
            sendCallServiceAction(CallForegroundService.ACTION_STOP)
            return
        }
        val needPerms = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needPerms.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            needPerms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            needPerms.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (needPerms.isNotEmpty()) {
            requestPermissions(needPerms.toTypedArray(), REQ_CALL_PERMS)
            return
        }
        startCallServiceNow()
    }

    private fun startCallServiceNow() {
        val intent = Intent(this, CallForegroundService::class.java)
        if (callModeOnline) {
            val baseWs = wsUrlInput.text.toString().trim()
            val room = roomCodeInput.text.toString().trim().ifEmpty { "localhub1" }
            if (!baseWs.startsWith("ws://") && !baseWs.startsWith("wss://")) {
                toast("Isi URL Server Relay Online (wss://...) di Kartu 1 dulu")
                return
            }
            val audioUrl = OnlineAudioClient.buildChannelUrl(baseWs, room, "audio")
            intent.action = CallForegroundService.ACTION_START_ONLINE
            intent.putExtra(CallForegroundService.EXTRA_WS_URL, audioUrl)
            intent.putExtra(CallForegroundService.EXTRA_ROOM, room)
        } else {
            val targetIp = hostIpInput.text.toString().trim()
            if (!isHost && targetIp.isEmpty()) {
                toast("Isi IP Host dulu")
                return
            }
            intent.action = CallForegroundService.ACTION_START_OFFLINE
            intent.putExtra(CallForegroundService.EXTRA_IS_HOST, isHost)
            intent.putExtra(CallForegroundService.EXTRA_HOST_IP, targetIp)
        }
        intent.putExtra(CallForegroundService.EXTRA_MUSIC_MODE, selectedMusicMode)
        intent.putExtra(CallForegroundService.EXTRA_ROUTE_MODE, selectedRouteMode)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
        else startService(intent)
    }

    private fun sendCallServiceAction(action: String) {
        if (!CallForegroundService.isRunning && action != CallForegroundService.ACTION_STOP) {
            toast("Tekan Mulai Telepon dulu")
            return
        }
        startService(Intent(this, CallForegroundService::class.java).apply { this.action = action })
    }

    private fun toggleProfileMode() {
        if (CallForegroundService.isRunning) {
            sendCallServiceAction(CallForegroundService.ACTION_TOGGLE_MUSIC_MODE)
        } else {
            selectedMusicMode = !selectedMusicMode
            applyCallStateUi(CallForegroundService.currentState())
        }
    }

    private fun cycleRouteMode() {
        if (CallForegroundService.isRunning) {
            sendCallServiceAction(CallForegroundService.ACTION_CYCLE_ROUTE)
        } else {
            selectedRouteMode = CallForegroundService.nextRouteMode(selectedRouteMode)
            applyCallStateUi(CallForegroundService.currentState())
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CALL_PERMS) {
            val audioIdx = permissions.indexOf(Manifest.permission.RECORD_AUDIO)
            val audioGranted = if (audioIdx >= 0) grantResults.getOrNull(audioIdx) == PackageManager.PERMISSION_GRANTED
                else checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            if (audioGranted) startCallServiceNow()
            else toast("Izin mikrofon diperlukan untuk telepon")
        }
    }

    private fun pickMusicFiles() {
        if (httpServer == null) { toast("Klik 'Mulai Host Server' dulu (mode LAN)"); return }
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
        execPause(-1L)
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

    private fun setupVideoPlayerListener() {
        videoPlayer.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (watchMode != WatchMode.EXO) return
                videoStatusTv.text = when (state) {
                    Player.STATE_BUFFERING -> "[EXO] Buffering video..."
                    Player.STATE_READY -> "[EXO] Siap putar (${videoPlayer.duration / 1000}s)"
                    Player.STATE_ENDED -> "[EXO] Video selesai"
                    else -> videoStatusTv.text
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                if (watchMode != WatchMode.EXO) return
                videoStatusTv.text = "[EXO] Gagal: ${error.errorCodeName}. Coba 'Buka Mode Web'."
            }
        })
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun setupWebView() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            allowFileAccess = false
            allowContentAccess = true
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            userAgentString = userAgentString.replace("; wv", "")
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        webView.setOnTouchListener { v, _ -> v.parent?.requestDisallowInterceptTouchEvent(true); false }
        webView.addJavascriptInterface(
            WatchPartyBridge(
                onStatusCb = { msg -> runOnUiThread { videoStatusTv.text = "[${watchMode.name}] $msg" } },
                onReadyCb = { dur -> runOnUiThread { videoStatusTv.text = "[${watchMode.name}] Siap (${dur.toInt()}s)" } },
                onPlayerEventCb = { act, sec ->
                    runOnUiThread {
                        if (System.currentTimeMillis() < suppressRemoteUntilMs) return@runOnUiThread
                        val posMs = (sec * 1000.0).toLong()
                        if (act == "PLAY") { audioPlayer.pause(); sendSync("VIDEO_PLAY|$posMs") }
                        else if (act == "PAUSE") sendSync("VIDEO_PAUSE|$posMs")
                        else if (act == "SEEK") sendSync("VIDEO_SEEK|$posMs")
                    }
                },
                onYtFailCb = { ytId ->
                    runOnUiThread {
                        videoStatusTv.text = "[YT] Embed dibatasi, beralih ke mode Web..."
                        loadVideoAuto("https://m.youtube.com/watch?v=$ytId", WatchMode.WEB)
                    }
                }
            ),
            "AndroidBridge"
        )
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val scheme = request?.url?.scheme?.lowercase() ?: return true
                if (scheme == "http" || scheme == "https") return false
                runOnUiThread { videoStatusTv.text = "Link aplikasi ($scheme://) diabaikan" }
                return true
            }
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val u = request?.url?.toString()
                if (u != null && watchMode == WatchMode.WEB && WatchUrlHelper.isSniffableStreamUrl(u) && u != lastDetectedStream) {
                    lastDetectedStream = u
                    runOnUiThread {
                        detectedUrlBtn.visibility = View.VISIBLE
                        detectedUrlBtn.text = "Pakai ExoPlayer (OK)"
                        videoStatusTv.text = "[WEB] Stream langsung terdeteksi! Bisa coba ExoPlayer."
                    }
                }
                return null
            }
            override fun onPageFinished(view: WebView?, url: String?) {
                if (watchMode == WatchMode.WEB) view?.evaluateJavascript(WatchPartyTemplates.WEB_INJECT_JS, null)
            }
            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                if (request?.isForMainFrame == true) {
                    runOnUiThread { videoStatusTv.text = "[WEB] Gagal memuat: ${error?.description}" }
                }
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (customView != null) { callback?.onCustomViewHidden(); return }
                customView = view; customViewCallback = callback
                if (view != null) fullscreenContainer.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                fullscreenContainer.visibility = View.VISIBLE; rootScroll.visibility = View.GONE
            }
            override fun onHideCustomView() { hideFullscreenView() }
        }
    }

    private fun hideFullscreenView() {
        customView?.let { fullscreenContainer.removeView(it) }
        fullscreenContainer.visibility = View.GONE; rootScroll.visibility = View.VISIBLE
        customViewCallback?.onCustomViewHidden(); customView = null; customViewCallback = null
    }

    private fun loadVideoAuto(rawUrl: String, forceMode: WatchMode?) {
        val url = WatchUrlHelper.normalizeUrl(rawUrl)
        if (url.isEmpty()) return
        audioPlayer.pause()
        lastDetectedStream = ""; detectedUrlBtn.visibility = View.GONE
        val mode = forceMode ?: WatchUrlHelper.detectMode(url)
        watchMode = mode
        if (mode == WatchMode.EXO) {
            webView.loadUrl("about:blank"); webView.onPause()
            webView.visibility = View.GONE; playerView.visibility = View.VISIBLE
            videoPlayer.setMediaItem(MediaItem.fromUri(url)); videoPlayer.prepare()
            videoStatusTv.text = "[EXO] Memuat: $url"
        } else {
            videoPlayer.stop()
            playerView.visibility = View.GONE; webView.visibility = View.VISIBLE
            webView.onResume()
            val ytId = if (mode == WatchMode.YOUTUBE) WatchUrlHelper.extractYoutubeId(url) else null
            if (ytId != null) {
                webView.loadDataWithBaseURL("https://www.youtube.com", WatchPartyTemplates.buildYoutubeHtml(ytId), "text/html", "UTF-8", null)
                videoStatusTv.text = "[YT] Memuat YouTube ID: $ytId"
            } else {
                watchMode = WatchMode.WEB
                webView.loadUrl(url)
                videoStatusTv.text = "[WEB] Membuka: $url"
            }
        }
    }

    private fun execPlay(posMs: Long) {
        if (watchMode == WatchMode.EXO) {
            if (posMs >= 0L && abs(videoPlayer.currentPosition - posMs) > 1500L) videoPlayer.seekTo(posMs)
            videoPlayer.play()
        } else {
            val sec = if (posMs >= 0L) posMs / 1000.0 else -1.0
            webView.evaluateJavascript("window.__lhPlay ? window.__lhPlay($sec) : -1", null)
        }
    }

    private fun execPause(posMs: Long) {
        if (watchMode == WatchMode.EXO) {
            videoPlayer.pause()
            if (posMs >= 0L && abs(videoPlayer.currentPosition - posMs) > 1500L) videoPlayer.seekTo(posMs)
        } else {
            val sec = if (posMs >= 0L) posMs / 1000.0 else -1.0
            webView.evaluateJavascript("window.__lhPause ? window.__lhPause($sec) : -1", null)
        }
    }

    private fun execSeek(posMs: Long) {
        if (watchMode == WatchMode.EXO) videoPlayer.seekTo(posMs)
        else webView.evaluateJavascript("window.__lhSeek ? window.__lhSeek(${posMs / 1000.0}) : -1", null)
    }

    private fun withCurrentVideoPosMs(cb: (Long) -> Unit) {
        if (watchMode == WatchMode.EXO) { cb(videoPlayer.currentPosition); return }
        webView.evaluateJavascript("window.__lhPos ? window.__lhPos() : -1") { res ->
            val sec = res?.trim()?.trim('"')?.toDoubleOrNull() ?: -1.0
            cb(if (sec >= 0.0) (sec * 1000.0).toLong() else 0L)
        }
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
                val p = msg.split("|"); val id = p.getOrNull(1)?.toIntOrNull() ?: return
                playTrackById(id, p.getOrNull(2)?.toLongOrNull() ?: 0L, broadcast = false)
            }
            msg.startsWith("MUSIC_PAUSE|") -> {
                val pos = msg.substringAfter("|").toLongOrNull() ?: 0L
                audioPlayer.pause(); audioPlayer.seekTo(pos); musicStatusTv.text = "Musik dijeda di ${pos / 1000}s"
            }
            msg.startsWith("MUSIC_SEEK|") -> audioPlayer.seekTo(msg.substringAfter("|").toLongOrNull() ?: 0L)
            msg.startsWith("VIDEO_LOAD|") -> {
                val url = msg.substringAfter("|"); videoUrlInput.setText(url); loadVideoAuto(url, null)
            }
            msg.startsWith("VIDEO_LOAD_EXO|") -> {
                val url = msg.substringAfter("|"); videoUrlInput.setText(url); loadVideoAuto(url, WatchMode.EXO)
            }
            msg.startsWith("VIDEO_LOAD_WEB|") -> {
                val url = msg.substringAfter("|"); videoUrlInput.setText(url); loadVideoAuto(url, WatchMode.WEB)
            }
            msg.startsWith("VIDEO_PLAY|") -> {
                val pos = msg.substringAfter("|").toLongOrNull() ?: 0L
                audioPlayer.pause(); suppressRemoteUntilMs = System.currentTimeMillis() + 1800L
                execPlay(pos); videoStatusTv.text = "[${watchMode.name}] Jalan (sync ${pos / 1000}s)"
            }
            msg.startsWith("VIDEO_PAUSE|") -> {
                val pos = msg.substringAfter("|").toLongOrNull() ?: 0L
                suppressRemoteUntilMs = System.currentTimeMillis() + 1800L
                execPause(pos); videoStatusTv.text = "[${watchMode.name}] Dijeda (sync ${pos / 1000}s)"
            }
            msg.startsWith("VIDEO_SEEK|") -> {
                val pos = msg.substringAfter("|").toLongOrNull() ?: 0L
                suppressRemoteUntilMs = System.currentTimeMillis() + 1800L
                execSeek(pos); videoStatusTv.text = "[${watchMode.name}] Loncat ke ${pos / 1000}s"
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

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (customView != null) { hideFullscreenView(); return }
        if (watchMode == WatchMode.WEB && webView.canGoBack()) { webView.goBack(); return }
        super.onBackPressed()
    }

    override fun onDestroy() {
        CallForegroundService.listener = null
        super.onDestroy()
        webView.loadUrl("about:blank"); webView.destroy()
        stopNetworkOnly(); audioPlayer.release(); videoPlayer.release()
    }
}
