package com.localhub.mvp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.view.KeyEvent

data class CallUiState(
    val running: Boolean = false,
    val online: Boolean = false,
    val muted: Boolean = false,
    val musicMode: Boolean = false,
    val routeMode: Int = CallForegroundService.ROUTE_AUTO,
    val activeRoute: String = "Auto",
    val status: String = "Standby"
)

class CallForegroundService : Service() {
    companion object {
        const val ACTION_START_OFFLINE = "com.localhub.mvp.CALL_START_OFFLINE"
        const val ACTION_START_ONLINE = "com.localhub.mvp.CALL_START_ONLINE"
        const val ACTION_TOGGLE_MUTE = "com.localhub.mvp.CALL_TOGGLE_MUTE"
        const val ACTION_TOGGLE_MUSIC_MODE = "com.localhub.mvp.CALL_TOGGLE_MUSIC_MODE"
        const val ACTION_CYCLE_ROUTE = "com.localhub.mvp.CALL_CYCLE_ROUTE"
        const val ACTION_TOGGLE_SPEAKER = "com.localhub.mvp.CALL_TOGGLE_SPEAKER"
        const val ACTION_STOP = "com.localhub.mvp.CALL_STOP"

        const val EXTRA_IS_HOST = "is_host"
        const val EXTRA_HOST_IP = "host_ip"
        const val EXTRA_WS_URL = "ws_url"
        const val EXTRA_ROOM = "room"
        const val EXTRA_MUSIC_MODE = "music_mode"
        const val EXTRA_ROUTE_MODE = "route_mode"

        const val ROUTE_AUTO = 0
        const val ROUTE_BLUETOOTH = 1
        const val ROUTE_SPEAKER = 2
        const val ROUTE_EARPIECE = 3

        private const val CHANNEL_ID = "localhub_call_channel"
        private const val NOTIF_ID = 7001

        private val mainHandler = Handler(Looper.getMainLooper())

        @Volatile var isRunning = false
        @Volatile var isOnline = false
        @Volatile var isMuted = false
        @Volatile var isMusicMode = false
        @Volatile var routeMode = ROUTE_AUTO
        @Volatile var activeRouteLabel = "Auto"
        @Volatile var lastStatus = "Standby"

        var listener: ((CallUiState) -> Unit)? = null

        fun nextRouteMode(cur: Int): Int = (cur + 1) % 4

        fun routeModeName(mode: Int): String = when (mode) {
            ROUTE_BLUETOOTH -> "BT"
            ROUTE_SPEAKER -> "Speaker"
            ROUTE_EARPIECE -> "Earpiece"
            else -> "Auto"
        }

        fun currentState(): CallUiState = CallUiState(
            running = isRunning,
            online = isOnline,
            muted = isMuted,
            musicMode = isMusicMode,
            routeMode = routeMode,
            activeRoute = activeRouteLabel,
            status = lastStatus
        )

        fun notifyUi() {
            val snap = currentState()
            mainHandler.post { listener?.invoke(snap) }
        }
    }

    private var audioManager: AudioManager? = null
    private var prevAudioMode = AudioManager.MODE_NORMAL
    private var hasSavedAudioMode = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var intercom: UdpIntercom? = null
    private var onlineClient: OnlineAudioClient? = null
    private var mediaSession: MediaSession? = null
    private var toneGen: ToneGenerator? = null
    private var deviceCbRegistered = false
    private var scoReceiverRegistered = false
    private var lastMediaBtnMs = 0L

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            if (isRunning) applyAudioRoute(announce = false)
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            if (isRunning) applyAudioRoute(announce = false)
        }
    }

    private val scoReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!isRunning) return
            val state = intent?.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1) ?: -1
            if (state == AudioManager.SCO_AUDIO_STATE_CONNECTED) {
                activeRouteLabel = "Bluetooth"
                updateNotification()
                notifyUi()
            } else if (state == AudioManager.SCO_AUDIO_STATE_DISCONNECTED) {
                applyAudioRoute(announce = false)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        createChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_OFFLINE -> {
                if (!enterForeground("Telepon Offline aktif")) return START_NOT_STICKY
                stopEnginesOnly()
                isOnline = false
                isMuted = false
                isMusicMode = intent.getBooleanExtra(EXTRA_MUSIC_MODE, isMusicMode)
                routeMode = intent.getIntExtra(EXTRA_ROUTE_MODE, routeMode)
                isRunning = true
                setupAudioAndMedia()
                acquireLocks()
                val hostMode = intent.getBooleanExtra(EXTRA_IS_HOST, true)
                val targetIp = intent.getStringExtra(EXTRA_HOST_IP) ?: ""
                lastStatus = "Offline: menyiapkan UDP..."
                updateNotification()
                notifyUi()
                intercom = UdpIntercom(audioManager).also { udp ->
                    udp.isMuted = isMuted
                    udp.start(hostMode, targetIp) { msg ->
                        lastStatus = "Offline: $msg"
                        updateNotification()
                        notifyUi()
                    }
                }
            }
            ACTION_START_ONLINE -> {
                if (!enterForeground("Telepon Online aktif")) return START_NOT_STICKY
                stopEnginesOnly()
                isOnline = true
                isMuted = false
                isMusicMode = intent.getBooleanExtra(EXTRA_MUSIC_MODE, isMusicMode)
                routeMode = intent.getIntExtra(EXTRA_ROUTE_MODE, routeMode)
                isRunning = true
                setupAudioAndMedia()
                acquireLocks()
                val wsUrl = intent.getStringExtra(EXTRA_WS_URL) ?: ""
                val room = intent.getStringExtra(EXTRA_ROOM) ?: "localhub1"
                lastStatus = "Online [$room]: menyambungkan..."
                updateNotification()
                notifyUi()
                onlineClient = OnlineAudioClient().also { client ->
                    client.isMuted = isMuted
                    client.start(wsUrl, musicMode = isMusicMode) { msg ->
                        lastStatus = "[$room] $msg"
                        updateNotification()
                        notifyUi()
                    }
                }
            }
            ACTION_TOGGLE_MUTE -> toggleMute(fromButton = false)
            ACTION_TOGGLE_MUSIC_MODE -> toggleMusicMode(fromButton = false)
            ACTION_CYCLE_ROUTE, ACTION_TOGGLE_SPEAKER -> cycleRoute(fromButton = false)
            ACTION_STOP -> stopCall(fromButton = false)
        }
        return START_NOT_STICKY
    }

    private fun toggleMute(fromButton: Boolean) {
        if (!isRunning) return
        isMuted = !isMuted
        intercom?.isMuted = isMuted
        onlineClient?.isMuted = isMuted
        if (fromButton) {
            playTone(if (isMuted) ToneGenerator.TONE_PROP_NACK else ToneGenerator.TONE_PROP_ACK, 150)
        }
        updateNotification()
        notifyUi()
    }

    private fun toggleMusicMode(fromButton: Boolean) {
        if (!isRunning) return
        isMusicMode = !isMusicMode
        onlineClient?.setMusicMode(isMusicMode)
        applyAudioRoute(announce = true)
        if (isOnline && isMusicMode) {
            mainHandler.postDelayed({
                if (isRunning && isOnline && isMusicMode) {
                    applyAudioRoute(announce = false)
                }
            }, 350L)
        }
        if (!isOnline) {
            lastStatus = if (isMusicMode) "Offline: profil Musik dipilih (aktif penuh di Online)"
            else "Offline: profil Jalan dipilih"
        }
        if (fromButton) {
            playTone(if (isMusicMode) ToneGenerator.TONE_PROP_BEEP2 else ToneGenerator.TONE_PROP_BEEP, 180)
        }
        updateNotification()
        notifyUi()
    }

    private fun cycleRoute(fromButton: Boolean) {
        if (!isRunning) return
        if (isOnline && isMusicMode) {
            lastStatus = "Profil Musik memakai jalur Media (pindah ke Jalan untuk Earpiece/BT)"
            if (fromButton) playTone(ToneGenerator.TONE_PROP_NACK, 120)
            updateNotification()
            notifyUi()
            return
        }
        routeMode = nextRouteMode(routeMode)
        applyAudioRoute(announce = true)
        if (fromButton) playTone(ToneGenerator.TONE_PROP_BEEP, 110)
    }

    private fun stopCall(fromButton: Boolean) {
        if (fromButton) playTone(ToneGenerator.TONE_PROP_NACK, 200)
        cleanupAll()
        stopSelf()
    }

    private fun playTone(toneType: Int, durationMs: Int) {
        try {
            if (toneGen == null) {
                toneGen = ToneGenerator(AudioManager.STREAM_VOICE_CALL, 75)
            }
            toneGen?.startTone(toneType, durationMs)
        } catch (_: Exception) {}
    }

    private fun enterForeground(initialText: String): Boolean {
        lastStatus = initialText
        return try {
            val notif = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
            true
        } catch (e: Exception) {
            lastStatus = "Gagal aktifkan background: ${e.message}"
            isRunning = false
            notifyUi()
            stopSelf()
            false
        }
    }

    private fun setupAudioAndMedia() {
        audioManager?.let { am ->
            if (!hasSavedAudioMode) {
                prevAudioMode = am.mode
                hasSavedAudioMode = true
            }
            if (!(isOnline && isMusicMode)) {
                try { am.mode = AudioManager.MODE_IN_COMMUNICATION } catch (_: Exception) {}
            }
            if (!deviceCbRegistered) {
                try {
                    am.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)
                    deviceCbRegistered = true
                } catch (_: Exception) {}
            }
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && !scoReceiverRegistered) {
            try {
                registerReceiver(scoReceiver, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED))
                scoReceiverRegistered = true
            } catch (_: Exception) {}
        }
        applyAudioRoute(announce = true)
        setupMediaSession()
    }

    private fun setupMediaSession() {
        if (mediaSession != null) return
        try {
            val session = MediaSession(this, "LocalHubCallSession")
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                @Suppress("DEPRECATION")
                session.setFlags(
                    MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS
                )
            }
            session.setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                    val event: KeyEvent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
                    }
                    if (event == null || event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) {
                        return false
                    }
                    val now = System.currentTimeMillis()
                    if (now - lastMediaBtnMs < 250L) return true
                    return when (event.keyCode) {
                        KeyEvent.KEYCODE_HEADSETHOOK,
                        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                        KeyEvent.KEYCODE_MEDIA_PLAY,
                        KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                            lastMediaBtnMs = now
                            toggleMute(fromButton = true)
                            true
                        }
                        KeyEvent.KEYCODE_MEDIA_NEXT -> {
                            lastMediaBtnMs = now
                            toggleMusicMode(fromButton = true)
                            true
                        }
                        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                            lastMediaBtnMs = now
                            cycleRoute(fromButton = true)
                            true
                        }
                        KeyEvent.KEYCODE_MEDIA_STOP,
                        KeyEvent.KEYCODE_ENDCALL -> {
                            lastMediaBtnMs = now
                            stopCall(fromButton = true)
                            true
                        }
                        else -> false
                    }
                }

                override fun onPlay() { toggleMute(fromButton = true) }
                override fun onPause() { toggleMute(fromButton = true) }
                override fun onSkipToNext() { toggleMusicMode(fromButton = true) }
                override fun onSkipToPrevious() { cycleRoute(fromButton = true) }
                override fun onStop() { stopCall(fromButton = true) }
            }, mainHandler)
            session.setPlaybackState(
                PlaybackState.Builder()
                    .setActions(
                        PlaybackState.ACTION_PLAY or
                            PlaybackState.ACTION_PAUSE or
                            PlaybackState.ACTION_PLAY_PAUSE or
                            PlaybackState.ACTION_SKIP_TO_NEXT or
                            PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                            PlaybackState.ACTION_STOP
                    )
                    .setState(PlaybackState.STATE_PLAYING, 0L, 1f)
                    .build()
            )
            session.isActive = true
            mediaSession = session
        } catch (_: Exception) {}
    }

    private fun isBluetoothType(type: Int): Boolean =
        type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && type == AudioDeviceInfo.TYPE_BLE_HEADSET)

    private fun isWiredType(type: Int): Boolean =
        type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
            type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && type == AudioDeviceInfo.TYPE_USB_HEADSET)

    @Suppress("DEPRECATION")
    private fun applyAudioRoute(announce: Boolean) {
        val am = audioManager ?: return
        val prevLabel = activeRouteLabel
        try {
            if (isOnline && isMusicMode) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    try { am.clearCommunicationDevice() } catch (_: Exception) {}
                } else {
                    stopScoSafe(am)
                    am.isSpeakerphoneOn = false
                }
                am.mode = AudioManager.MODE_NORMAL
                activeRouteLabel = "Media"
                if (announce || prevLabel != activeRouteLabel) {
                    updateNotification()
                    notifyUi()
                }
                return
            }
            if (am.mode != AudioManager.MODE_IN_COMMUNICATION) {
                am.mode = AudioManager.MODE_IN_COMMUNICATION
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val devs = am.availableCommunicationDevices
                val bt = devs.firstOrNull { isBluetoothType(it.type) }
                val wired = devs.firstOrNull { isWiredType(it.type) }
                val speaker = devs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                val earpiece = devs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
                val target = when (routeMode) {
                    ROUTE_BLUETOOTH -> bt ?: wired ?: speaker
                    ROUTE_SPEAKER -> speaker
                    ROUTE_EARPIECE -> wired ?: earpiece
                    else -> bt ?: wired ?: speaker
                }
                if (target != null) {
                    am.setCommunicationDevice(target)
                    activeRouteLabel = when {
                        isBluetoothType(target.type) -> "Bluetooth"
                        isWiredType(target.type) -> "Headset Kabel"
                        target.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Speaker"
                        else -> "Earpiece"
                    }
                }
            } else {
                val outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                val hasBt = outs.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                val hasWired = outs.any { isWiredType(it.type) }
                val useBt = (routeMode == ROUTE_AUTO || routeMode == ROUTE_BLUETOOTH) && hasBt
                val useWired = (routeMode == ROUTE_AUTO || routeMode == ROUTE_EARPIECE || routeMode == ROUTE_BLUETOOTH) && !useBt && hasWired
                val useSpeaker = routeMode == ROUTE_SPEAKER || ((routeMode == ROUTE_AUTO || routeMode == ROUTE_BLUETOOTH) && !useBt && !useWired)

                when {
                    useBt -> {
                        am.isSpeakerphoneOn = false
                        if (!am.isBluetoothScoOn) am.startBluetoothSco()
                        am.isBluetoothScoOn = true
                        activeRouteLabel = "Bluetooth"
                    }
                    useWired -> {
                        stopScoSafe(am)
                        am.isSpeakerphoneOn = false
                        activeRouteLabel = "Headset Kabel"
                    }
                    useSpeaker -> {
                        stopScoSafe(am)
                        am.isSpeakerphoneOn = true
                        activeRouteLabel = "Speaker"
                    }
                    else -> {
                        stopScoSafe(am)
                        am.isSpeakerphoneOn = false
                        activeRouteLabel = "Earpiece"
                    }
                }
            }
        } catch (_: Exception) {}
        if (announce || prevLabel != activeRouteLabel) {
            updateNotification()
            notifyUi()
        }
    }

    @Suppress("DEPRECATION")
    private fun stopScoSafe(am: AudioManager) {
        try { am.isBluetoothScoOn = false } catch (_: Exception) {}
        try { am.stopBluetoothSco() } catch (_: Exception) {}
    }

    private fun acquireLocks() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LocalHub::CallWakeLock")?.apply {
                setReferenceCounted(false)
            }
        }
        if (wakeLock?.isHeld != true) {
            try { wakeLock?.acquire(6 * 60 * 60 * 1000L) } catch (_: Exception) {}
        }

        if (wifiLock == null) {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION") WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm?.createWifiLock(mode, "LocalHub::CallWifiLock")?.apply {
                setReferenceCounted(false)
            }
        }
        if (wifiLock?.isHeld != true) {
            try { wifiLock?.acquire() } catch (_: Exception) {}
        }
    }

    private fun stopEnginesOnly() {
        try { intercom?.stop() } catch (_: Exception) {}
        intercom = null
        try { onlineClient?.stop() } catch (_: Exception) {}
        onlineClient = null
    }

    @Suppress("DEPRECATION")
    private fun cleanupAll() {
        stopEnginesOnly()
        try {
            mediaSession?.isActive = false
            mediaSession?.release()
        } catch (_: Exception) {}
        mediaSession = null
        try { toneGen?.release() } catch (_: Exception) {}
        toneGen = null
        if (scoReceiverRegistered) {
            try { unregisterReceiver(scoReceiver) } catch (_: Exception) {}
            scoReceiverRegistered = false
        }
        audioManager?.let { am ->
            if (deviceCbRegistered) {
                try { am.unregisterAudioDeviceCallback(audioDeviceCallback) } catch (_: Exception) {}
                deviceCbRegistered = false
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try { am.clearCommunicationDevice() } catch (_: Exception) {}
            } else {
                stopScoSafe(am)
                try { am.isSpeakerphoneOn = false } catch (_: Exception) {}
            }
            if (hasSavedAudioMode) {
                try { am.mode = prevAudioMode } catch (_: Exception) {}
                hasSavedAudioMode = false
            }
        }
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        wakeLock = null
        try { if (wifiLock?.isHeld == true) wifiLock?.release() } catch (_: Exception) {}
        wifiLock = null
        isRunning = false
        isMuted = false
        activeRouteLabel = routeModeName(routeMode)
        lastStatus = "Berhenti"
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
        notifyUi()
    }

    override fun onDestroy() {
        cleanupAll()
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID, "Panggilan LocalHub", NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Menjaga telepon tetap aktif saat layar mati atau aplikasi ditutup"
                setShowBadge(false)
            }
            (getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.createNotificationChannel(ch)
        }
    }

    private fun updateNotification() {
        if (!isRunning) return
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.notify(NOTIF_ID, buildNotification())
        } catch (_: Exception) {}
    }

    @Suppress("DEPRECATION")
    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val openPi = PendingIntent.getActivity(this, 0, openIntent, piFlags)

        val mutePi = PendingIntent.getService(
            this, 1, Intent(this, CallForegroundService::class.java).apply { action = ACTION_TOGGLE_MUTE }, piFlags
        )
        val profilePi = PendingIntent.getService(
            this, 2, Intent(this, CallForegroundService::class.java).apply { action = ACTION_TOGGLE_MUSIC_MODE }, piFlags
        )
        val stopPi = PendingIntent.getService(
            this, 3, Intent(this, CallForegroundService::class.java).apply { action = ACTION_STOP }, piFlags
        )

        val title = if (isOnline) "LocalHub Telepon Online" else "LocalHub Telepon Offline"
        val profileTxt = if (isMusicMode) "Musik" else "Jalan"
        val muteLabel = if (isMuted) "Unmute" else "Mute"
        val profileActionLabel = if (isMusicMode) "Ke Jalan" else "Ke Musik"
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(title)
            .setContentText("[$activeRouteLabel | $profileTxt] $lastStatus")
            .setOngoing(true)
            .setContentIntent(openPi)
            .addAction(Notification.Action.Builder(null, muteLabel, mutePi).build())
            .addAction(Notification.Action.Builder(null, profileActionLabel, profilePi).build())
            .addAction(Notification.Action.Builder(null, "Tutup", stopPi).build())
            .build()
    }
}
