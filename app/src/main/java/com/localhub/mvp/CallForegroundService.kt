package com.localhub.mvp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager

class CallForegroundService : Service() {
    companion object {
        const val ACTION_START_OFFLINE = "com.localhub.mvp.CALL_START_OFFLINE"
        const val ACTION_START_ONLINE = "com.localhub.mvp.CALL_START_ONLINE"
        const val ACTION_TOGGLE_MUTE = "com.localhub.mvp.CALL_TOGGLE_MUTE"
        const val ACTION_TOGGLE_SPEAKER = "com.localhub.mvp.CALL_TOGGLE_SPEAKER"
        const val ACTION_STOP = "com.localhub.mvp.CALL_STOP"

        const val EXTRA_IS_HOST = "is_host"
        const val EXTRA_HOST_IP = "host_ip"
        const val EXTRA_WS_URL = "ws_url"
        const val EXTRA_ROOM = "room"

        private const val CHANNEL_ID = "localhub_call_channel"
        private const val NOTIF_ID = 7001

        private val mainHandler = Handler(Looper.getMainLooper())

        @Volatile var isRunning = false
        @Volatile var isOnline = false
        @Volatile var isMuted = false
        @Volatile var isSpeakerOn = true
        @Volatile var lastStatus = "Standby"

        var listener: ((Boolean, Boolean, Boolean, Boolean, String) -> Unit)? = null

        fun notifyUi() {
            val r = isRunning
            val o = isOnline
            val m = isMuted
            val sp = isSpeakerOn
            val st = lastStatus
            mainHandler.post { listener?.invoke(r, o, m, sp, st) }
        }
    }

    private var audioManager: AudioManager? = null
    private var prevAudioMode = AudioManager.MODE_NORMAL
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var intercom: UdpIntercom? = null
    private var onlineClient: OnlineAudioClient? = null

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
                isRunning = true
                setupAudioRoute()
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
                isRunning = true
                setupAudioRoute()
                acquireLocks()
                val wsUrl = intent.getStringExtra(EXTRA_WS_URL) ?: ""
                val room = intent.getStringExtra(EXTRA_ROOM) ?: "localhub1"
                lastStatus = "Online [$room]: menyambungkan..."
                updateNotification()
                notifyUi()
                onlineClient = OnlineAudioClient().also { client ->
                    client.isMuted = isMuted
                    client.start(wsUrl) { msg ->
                        lastStatus = "[$room] $msg"
                        updateNotification()
                        notifyUi()
                    }
                }
            }
            ACTION_TOGGLE_MUTE -> {
                if (isRunning) {
                    isMuted = !isMuted
                    intercom?.isMuted = isMuted
                    onlineClient?.isMuted = isMuted
                    updateNotification()
                    notifyUi()
                }
            }
            ACTION_TOGGLE_SPEAKER -> {
                if (isRunning) {
                    isSpeakerOn = !isSpeakerOn
                    applySpeaker()
                    updateNotification()
                    notifyUi()
                }
            }
            ACTION_STOP -> {
                cleanupAll()
                stopSelf()
            }
        }
        return START_NOT_STICKY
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

    private fun setupAudioRoute() {
        audioManager?.let { am ->
            prevAudioMode = am.mode
            try { am.mode = AudioManager.MODE_IN_COMMUNICATION } catch (_: Exception) {}
        }
        applySpeaker()
    }

    @Suppress("DEPRECATION")
    private fun applySpeaker() {
        try { audioManager?.isSpeakerphoneOn = isSpeakerOn } catch (_: Exception) {}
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
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        wakeLock = null
        try { if (wifiLock?.isHeld == true) wifiLock?.release() } catch (_: Exception) {}
        wifiLock = null
        audioManager?.let { am ->
            try { am.isSpeakerphoneOn = false } catch (_: Exception) {}
            try { am.mode = prevAudioMode } catch (_: Exception) {}
        }
        isRunning = false
        isMuted = false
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
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.notify(NOTIF_ID, buildNotification())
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
        val stopPi = PendingIntent.getService(
            this, 2, Intent(this, CallForegroundService::class.java).apply { action = ACTION_STOP }, piFlags
        )

        val title = if (isOnline) "LocalHub Telepon Online" else "LocalHub Telepon Offline"
        val muteLabel = if (isMuted) "Unmute" else "Mute"
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(title)
            .setContentText(lastStatus)
            .setOngoing(true)
            .setContentIntent(openPi)
            .addAction(Notification.Action.Builder(null, muteLabel, mutePi).build())
            .addAction(Notification.Action.Builder(null, "Tutup", stopPi).build())
            .build()
    }
}
