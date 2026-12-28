package com.localhub.mvp

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import org.java_websocket.client.WebSocketClient
import org.java_websocket.handshake.ServerHandshake
import java.net.URI
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class OnlineAudioClient {
    companion object {
        const val SAMPLE_RATE = 16000
        private const val FRAME_SAMPLES = 640
        private const val BIAS = 0x84
        private const val CLIP = 32635

        fun buildChannelUrl(baseUrl: String, room: String, channel: String): String {
            val clean = baseUrl.trim().trimEnd('/')
            val sep = if (clean.contains("?")) "&" else "?"
            val encRoom = URLEncoder.encode(room.trim().ifEmpty { "localhub1" }, "UTF-8")
            return "$clean${sep}room=$encRoom&ch=$channel"
        }

        fun linearToMulaw(sampleIn: Short): Byte {
            var pcm = sampleIn.toInt()
            var mask = 0xFF
            if (pcm < 0) {
                pcm = -pcm
                mask = 0x7F
            }
            if (pcm > CLIP) pcm = CLIP
            pcm += BIAS
            var exponent = 7
            var expMask = 0x4000
            while ((pcm and expMask) == 0 && exponent > 0) {
                exponent--
                expMask = expMask shr 1
            }
            val mantissa = (pcm shr (exponent + 3)) and 0x0F
            return (((exponent shl 4) or mantissa) xor mask).toByte()
        }

        fun mulawToLinear(uVal: Byte): Short {
            val u = (uVal.toInt() and 0xFF) xor 0xFF
            val sign = u and 0x80
            val exponent = (u shr 4) and 0x07
            val mantissa = u and 0x0F
            var sample = ((mantissa shl 3) + BIAS) shl exponent
            sample -= BIAS
            return (if (sign != 0) -sample else sample).toShort()
        }
    }

    private val running = AtomicBoolean(false)
    private val connGen = AtomicInteger(0)
    private val recLock = Any()
    private val trackLock = Any()

    @Volatile var isMuted: Boolean = false
    @Volatile var isMusicMode: Boolean = false
        private set
    @Volatile private var activeMusicMode: Boolean = false
    @Volatile private var activeSource: Int = MediaRecorder.AudioSource.VOICE_COMMUNICATION
    @Volatile private var ws: WebSocketClient? = null
    private var recorder: AudioRecord? = null
    private var player: AudioTrack? = null
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private var recordThread: Thread? = null
    private var targetUrl: String = ""
    private var recBufSize: Int = 0
    private var lastMicError: String = ""
    private var statusCb: (String) -> Unit = {}

    val isRunning: Boolean get() = running.get()

    fun setMusicMode(enabled: Boolean) {
        isMusicMode = enabled
    }

    private fun profileTag(): String = if (activeMusicMode) {
        if (activeSource == MediaRecorder.AudioSource.MIC) "Musik: MIC, AEC/NS OFF"
        else "Musik: fallback, AEC/NS OFF"
    } else {
        "Jalan: AEC+NS ON"
    }

    @SuppressLint("MissingPermission")
    private fun openRecorderLocked(musicMode: Boolean): Boolean {
        val sources = if (musicMode) {
            intArrayOf(MediaRecorder.AudioSource.MIC, MediaRecorder.AudioSource.VOICE_COMMUNICATION)
        } else {
            intArrayOf(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
        }
        lastMicError = ""
        for (src in sources) {
            var candidate: AudioRecord? = null
            var newAec: AcousticEchoCanceler? = null
            var newNs: NoiseSuppressor? = null
            try {
                val rec = AudioRecord(
                    src,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    recBufSize
                )
                candidate = rec
                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    rec.release()
                    candidate = null
                    lastMicError = "init gagal (source=$src)"
                    continue
                }
                if (AcousticEchoCanceler.isAvailable()) {
                    newAec = try {
                        AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = !musicMode }
                    } catch (_: Exception) { null }
                }
                if (NoiseSuppressor.isAvailable()) {
                    newNs = try {
                        NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = !musicMode }
                    } catch (_: Exception) { null }
                }
                rec.startRecording()
                recorder = rec
                aec = newAec
                ns = newNs
                activeSource = src
                return true
            } catch (e: Exception) {
                lastMicError = e.message ?: "error mic"
                try { newAec?.release() } catch (_: Exception) {}
                try { newNs?.release() } catch (_: Exception) {}
                try { candidate?.release() } catch (_: Exception) {}
            }
        }
        return false
    }

    private fun releaseRecorderLocked() {
        try { aec?.release() } catch (_: Exception) {}
        aec = null
        try { ns?.release() } catch (_: Exception) {}
        ns = null
        try { recorder?.stop() } catch (_: Exception) {}
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null
    }

    @SuppressLint("MissingPermission")
    fun start(wsUrl: String, musicMode: Boolean = false, onStatus: (String) -> Unit) {
        if (running.get()) stop()
        targetUrl = wsUrl
        isMusicMode = musicMode
        activeMusicMode = musicMode
        statusCb = onStatus
        running.set(true)

        val minRec = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val minPlay = AudioTrack.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minRec <= 0 || minPlay <= 0) {
            running.set(false)
            onStatus("Hardware audio tidak mendukung 16kHz")
            return
        }

        recBufSize = maxOf(minRec * 2, FRAME_SAMPLES * 4)
        val playBuf = maxOf(minPlay * 2, FRAME_SAMPLES * 6)

        val recOk = synchronized(recLock) { openRecorderLocked(isMusicMode) }
        if (!recOk) {
            running.set(false)
            onStatus("Gagal membuka mikrofon: $lastMicError")
            return
        }

        try {
            val trk = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(playBuf)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            synchronized(trackLock) {
                player = trk
                trk.play()
            }
        } catch (e: Exception) {
            stop()
            onStatus("Error audio online: ${e.message}")
            return
        }

        onStatus("Online: menyambungkan relay...")
        connectSocket(connGen.incrementAndGet())

        recordThread = thread(isDaemon = true, name = "lh-online-rec") {
            val pcm = ShortArray(FRAME_SAMPLES)
            while (running.get()) {
                val desired = isMusicMode
                if (desired != activeMusicMode) {
                    val swapped = synchronized(recLock) {
                        if (!running.get()) return@synchronized false
                        releaseRecorderLocked()
                        val opened = openRecorderLocked(desired)
                        if (opened) {
                            activeMusicMode = desired
                            true
                        } else {
                            false
                        }
                    }
                    if (!swapped) {
                        try { Thread.sleep(200L) } catch (_: Exception) { break }
                        continue
                    }
                    if (ws?.isOpen == true) {
                        statusCb("Online: aktif (${profileTag()})")
                    }
                }
                val rec = synchronized(recLock) { recorder }
                if (rec == null) {
                    val reopened = synchronized(recLock) {
                        if (!running.get()) return@synchronized false
                        openRecorderLocked(desired).also { if (it) activeMusicMode = desired }
                    }
                    if (!reopened) {
                        try { Thread.sleep(200L) } catch (_: Exception) { break }
                    }
                    continue
                }
                val n = try { rec.read(pcm, 0, FRAME_SAMPLES) } catch (_: Exception) { -1 }
                if (n <= 0) continue
                if (isMuted) continue
                val client = ws ?: continue
                if (!client.isOpen) continue
                val ulaw = ByteArray(n)
                for (i in 0 until n) ulaw[i] = linearToMulaw(pcm[i])
                try { client.send(ulaw) } catch (_: Exception) {}
            }
        }
    }

    private fun connectSocket(myGen: Int) {
        if (!running.get() || myGen != connGen.get()) return
        try {
            val client = object : WebSocketClient(URI(targetUrl)) {
                override fun onOpen(handshakedata: ServerHandshake?) {
                    if (myGen == connGen.get()) {
                        statusCb("Online: aktif (${profileTag()})")
                    }
                }

                override fun onMessage(message: String?) {}

                override fun onMessage(bytes: ByteBuffer?) {
                    if (!running.get() || bytes == null || !bytes.hasRemaining()) return
                    val ulaw = ByteArray(bytes.remaining())
                    bytes.get(ulaw)
                    val pcm = ShortArray(ulaw.size)
                    for (i in ulaw.indices) pcm[i] = mulawToLinear(ulaw[i])
                    synchronized(trackLock) {
                        if (running.get()) {
                            try {
                                player?.write(pcm, 0, pcm.size, AudioTrack.WRITE_NON_BLOCKING)
                            } catch (_: Exception) {}
                        }
                    }
                }

                override fun onClose(code: Int, reason: String?, remote: Boolean) {
                    if (running.get() && myGen == connGen.get()) {
                        statusCb("Online: putus, mencoba ulang...")
                        scheduleReconnect(myGen)
                    }
                }

                override fun onError(ex: Exception?) {
                    if (running.get() && myGen == connGen.get()) {
                        statusCb("Online error: ${ex?.message ?: "koneksi gagal"}")
                    }
                }
            }
            client.connectionLostTimeout = 15
            ws = client
            client.connect()
        } catch (e: Exception) {
            statusCb("URL relay tidak valid: ${e.message}")
            scheduleReconnect(myGen)
        }
    }

    private fun scheduleReconnect(myGen: Int) {
        thread(isDaemon = true) {
            try { Thread.sleep(2500L) } catch (_: Exception) { return@thread }
            if (running.get() && myGen == connGen.get()) connectSocket(myGen)
        }
    }

    fun stop() {
        running.set(false)
        connGen.incrementAndGet()
        try { ws?.close() } catch (_: Exception) {}
        ws = null
        val t = recordThread
        recordThread = null
        if (t != null && t !== Thread.currentThread()) {
            try { t.interrupt() } catch (_: Exception) {}
            try { t.join(200) } catch (_: Exception) {}
        }
        synchronized(recLock) { releaseRecorderLocked() }
        synchronized(trackLock) {
            try { player?.stop() } catch (_: Exception) {}
            try { player?.release() } catch (_: Exception) {}
            player = null
        }
    }
}
