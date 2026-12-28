package com.localhub.mvp

import java.net.Inet4Address
import java.net.NetworkInterface

object NetworkUtils {
    fun getLocalIpAddress(): String {
        val candidates = mutableListOf<Pair<String, String>>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces != null && interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addresses = iface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (ip.startsWith("192.168.") || ip.startsWith("172.") || ip.startsWith("10.")) {
                            candidates.add(iface.name.lowercase() to ip)
                        }
                    }
                }
            }
        } catch (_: Exception) {}
        val hotspot = candidates.firstOrNull { (name, _) ->
            name.contains("ap") || name.contains("swlan") || name.contains("tether") || name.contains("wlan")
        }
        return hotspot?.second ?: candidates.firstOrNull()?.second ?: "127.0.0.1"
    }
}
