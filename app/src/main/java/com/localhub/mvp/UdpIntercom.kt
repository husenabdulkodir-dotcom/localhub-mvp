package com.localhub.mvp

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

class UdpIntercom(private val audioManager: AudioManager?) {
    companion object {
        const val PORT = 8082
        private const val SAMPLE_RATE = 16000
        private const val CHANNEL_IN = AudioFormat.CHANNEL_IN_MONO
        private const val CHANNEL_OUT = AudioFormat.CHANNEL_OUT_MONO
        private const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
        private const val PACKET_SIZE = 1280
    }

    @Volatile var isRunning: Boolean = false; private set
    @Volatile var isMuted: Boolean = false
    private var socket: DatagramSocket? = null
    private var recorder: AudioRecord? = null
    private var track: AudioTrack? = null
    private val clients = ConcurrentHashMap<String, InetSocketAddress>()

    @SuppressLint("MissingPermission")
    fun start(isHost: Boolean, hostIp: String, onStatus: (String) -> Unit) {
        if (isRunning) stop()
        isRunning = true
        clients.clear()
        try {
            @Suppress("DEPRECATION")
            audioManager?.apply {
                mode = AudioManager.MODE_IN_COMMUNICATION
                isSpeakerphoneOn = true
            }
            val udp = DatagramSocket(null).apply {
                reuseAddress = true
                bind(if (isHost) InetSocketAddress(PORT) else InetSocketAddress(0))
            }
            socket = udp
            val minRec = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_IN, ENCODING)
            val minPlay = AudioTrack.getMinBufferSize(SAMPLE_RATE, CHANNEL_OUT, ENCODING)
            if (minRec <= 0 || minPlay <= 0) throw IllegalStateException("Audio buffer tidak didukung")
            val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, SAMPLE_RATE, CHANNEL_IN, ENCODING, maxOf(minRec, PACKET_SIZE * 2))
            if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); throw IllegalStateException("Gagal membuka mikrofon") }
            recorder = rec
            val ply = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(ENCODING).setSampleRate(SAMPLE_RATE).setChannelMask(CHANNEL_OUT).build())
                .setBufferSizeInBytes(maxOf(minPlay, PACKET_SIZE * 2))
                .setTransferMode(AudioTrack.MODE_STREAM).build()
            if (ply.state != AudioTrack.STATE_INITIALIZED) { ply.release(); throw IllegalStateException("Gagal membuka speaker") }
            track = ply
            ply.play()
            rec.startRecording()
            onStatus(if (isHost) "Telepon aktif (Host UDP :$PORT)" else "Telepon aktif -> $hostIp:$PORT")

            thread(isDaemon = true, name = "udp-rx") {
                val recvBuf = ByteArray(PACKET_SIZE + 64)
                while (isRunning) {
                    try {
                        val packet = DatagramPacket(recvBuf, recvBuf.size)
                        udp.receive(packet)
                        val senderKey = "${packet.address.hostAddress}:${packet.port}"
                        if (isHost) {
                            clients[senderKey] = InetSocketAddress(packet.address, packet.port)
                            if (packet.length > 1) {
                                for ((key, addr) in clients) {
                                    if (key != senderKey) try { udp.send(DatagramPacket(packet.data, packet.length, addr)) } catch (_: Exception) {}
                                }
                            }
                        }
                        if (packet.length > 1) ply.write(packet.data, 0, packet.length)
                    } catch (e: Exception) {
                        if (isRunning) onStatus("Telepon rx error: ${e.message}")
                        break
                    }
                }
            }
            thread(isDaemon = true, name = "udp-tx") {
                val sendBuf = ByteArray(PACKET_SIZE)
                val targetAddr = if (!isHost) {
                    try { InetAddress.getByName(hostIp) }
                    catch (_: Exception) { onStatus("IP Host tidak valid: $hostIp"); stop(); return@thread }
                } else null
                if (!isHost && targetAddr != null) {
                    try { udp.send(DatagramPacket(byteArrayOf(1), 1, targetAddr, PORT)) } catch (_: Exception) {}
                }
                while (isRunning) {
                    try {
                        val read = rec.read(sendBuf, 0, sendBuf.size)
                        if (read > 1 && !isMuted) {
                            if (isHost) {
                                for (addr in clients.values) try { udp.send(DatagramPacket(sendBuf, read, addr)) } catch (_: Exception) {}
                            } else if (targetAddr != null) {
                                udp.send(DatagramPacket(sendBuf, read, targetAddr, PORT))
                            }
                        }
                    } catch (_: Exception) { break }
                }
            }
        } catch (e: Exception) {
            stop()
            onStatus("Gagal mulai telepon: ${e.message}")
        }
    }

    fun stop() {
        isRunning = false
        try { socket?.close() } catch (_: Exception) {}; socket = null
        try { recorder?.stop() } catch (_: Exception) {}
        try { recorder?.release() } catch (_: Exception) {}; recorder = null
        try { track?.stop() } catch (_: Exception) {}
        try { track?.release() } catch (_: Exception) {}; track = null
        clients.clear()
        try {
            @Suppress("DEPRECATION")
            audioManager?.apply { isSpeakerphoneOn = false; mode = AudioManager.MODE_NORMAL }
        } catch (_: Exception) {}
    }
}
