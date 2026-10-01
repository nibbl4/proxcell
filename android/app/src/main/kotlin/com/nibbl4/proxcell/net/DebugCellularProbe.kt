package com.nibbl4.proxcell.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * **GEÇİCİ — Aşama 2 / Adım 6'da silinecek.** Tek işi ARCHITECTURE.md §4.4'ü ölçüme çevirmek.
 *
 * Aynı bağlantıyı iki kez kurar:
 *
 * | | Nasıl | Ne kanıtlar |
 * | --- | --- | --- |
 * | Kontrol | [InetAddress.getByName] + düz [Socket] | Varsayılan ağ nereye gidiyor |
 * | Deney | [CellularBinder.resolve] + [CellularBinder.openSocket] | Mühürleme çalışıyor mu |
 *
 * İkisinin döndürdüğü public IP farklıysa mühürleme bir şey değiştiriyor; kontrol
 * başarısız olup deney başarılı olursa §4.4 bu cihazda gerçek.
 *
 * Hedefe ham soket + elle yazılmış bir `GET` ile gidiliyor. `HttpURLConnection` veya
 * `Network.openConnection` **kullanılmıyor**: cleartext politikası (targetSdk ≥ 28'de
 * varsayılan olarak düz HTTP kapalı) tam olarak o API'leri bağlıyor, `java.net.Socket`'i
 * bağlamıyor. Aynı sebeple SOCKS rölesi de o politikadan etkilenmiyor —
 * `network-security-config` dosyasına ihtiyaç yok.
 */
class DebugCellularProbe(
    context: Context,
    private val binder: CellularBinder,
) {

    private val cm = requireNotNull(context.getSystemService(ConnectivityManager::class.java))

    /** Bloklar: DNS + iki TCP bağlantısı. Asla main thread'den çağrılmaz. */
    fun run(): Map<String, Any?> {
        val result = mutableMapOf<String, Any?>()

        // --- sistemin o anki görüşü ---
        val active = cm.activeNetwork
        val activeCaps = active?.let { cm.getNetworkCapabilities(it) }
        result["activeNetworkTransports"] = transportNames(activeCaps)
        result["activeNetworkInterface"] = active?.let { cm.getLinkProperties(it)?.interfaceName }
        result["restrictBackgroundStatus"] = restrictName(cm.restrictBackgroundStatus)

        // --- hücresel referansın hali ---
        // Radyo boştaysa ayağa kalkması saniyeler sürüyor; ölçümden önce beklenir.
        val waitedMs = awaitReady(READY_TIMEOUT_MS)
        result["cellWaitMs"] = waitedMs
        result["cellReady"] = binder.isReady
        result["cellIface"] = binder.interfaceName
        result["cellDns"] = binder.dnsServers.mapNotNull { it.hostAddress }
        result["validated"] = binder.validated

        // --- kontrol: mühürsüz, varsayılan ağ ---
        try {
            val addresses = InetAddress.getAllByName(HOST)
            Socket().use { socket ->
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(addresses.first(), PORT), TIMEOUT_MS)
                socket.soTimeout = TIMEOUT_MS
                result["defaultLocalIp"] = socket.localAddress?.hostAddress
                result["defaultPublicIp"] = fetchBody(socket)
                result["defaultRemoteOk"] = true
            }
        } catch (e: Exception) {
            result["defaultRemoteOk"] = false
            result["defaultError"] = "${e.javaClass.simpleName}: ${e.message}"
        }

        // --- deney: hücresel ağa mühürlü ---
        try {
            val addresses = binder.resolve(HOST)
            val socket = binder.openSocket(addresses, PORT, TIMEOUT_MS)
            try {
                socket.soTimeout = TIMEOUT_MS
                result["cellLocalIp"] = socket.localAddress?.hostAddress
                result["cellPublicIp"] = fetchBody(socket)
                result["cellRemoteOk"] = true
            } finally {
                binder.release(socket)
                runCatching { socket.close() }
            }
        } catch (e: Exception) {
            result["cellRemoteOk"] = false
            result["cellError"] = "${e.javaClass.simpleName}: ${e.message}"
        }

        Log.i(TAG, "prob: $result")
        return result
    }

    /** @return hazır olana kadar geçen ms, ya da zaman aşımında -1. */
    private fun awaitReady(timeoutMs: Long): Long {
        val start = System.currentTimeMillis()
        while (!binder.isReady) {
            if (System.currentTimeMillis() - start > timeoutMs) return -1
            Thread.sleep(100)
        }
        return System.currentTimeMillis() - start
    }

    /** Elle yazılmış tek istek, `Connection: close` ile — gövde EOF'a kadar okunur. */
    @Throws(IOException::class)
    private fun fetchBody(socket: Socket): String {
        socket.getOutputStream().apply {
            write("GET $PATH HTTP/1.1\r\nHost: $HOST\r\nConnection: close\r\n\r\n".toByteArray())
            flush()
        }
        val raw = socket.getInputStream().readBytes().toString(Charsets.US_ASCII)
        val split = raw.indexOf("\r\n\r\n")
        return if (split < 0) raw.trim() else raw.substring(split + 4).trim()
    }

    private fun transportNames(caps: NetworkCapabilities?): List<String> {
        if (caps == null) return emptyList()
        return buildList {
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add("cellular")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add("wifi")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add("ethernet")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) add("vpn")
        }
    }

    /**
     * Data Saver açıkken uygulama ön planda değilse **açıkça mühürlenmiş soket bile**
     * engellenir. Aşama 2'de Activity ön planda, sorun yok; Aşama 4'ün "masamda çalıştı,
     * ekran kapanınca öldü" vakasının bir numaralı şüphelisi.
     */
    private fun restrictName(status: Int): String = when (status) {
        ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED -> "disabled"
        ConnectivityManager.RESTRICT_BACKGROUND_STATUS_WHITELISTED -> "whitelisted"
        ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED -> "enabled"
        else -> "bilinmiyor($status)"
    }

    private companion object {
        const val TAG = "Proxcell"

        // Düz HTTP veren bir IP yankı servisi: TLS yok, gövde sadece IP adresi.
        const val HOST = "api.ipify.org"
        const val PORT = 80
        const val PATH = "/"
        const val TIMEOUT_MS = 8_000
        const val READY_TIMEOUT_MS = 10_000L
    }
}
