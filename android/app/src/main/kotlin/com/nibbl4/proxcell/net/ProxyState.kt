package com.nibbl4.proxcell.net

import com.nibbl4.proxcell.bridge.Channels

/**
 * Proxy'nin kendi durumu — `P2pState` kalıbında, [toMap] ile köprüye serileşir.
 *
 * `net/` paketi `io.flutter`'dan hiçbir şey import etmiyor; `Channels` Flutter'dan
 * bağımsız bir sabit sözlüğü, o yüzden Aşama 4'ün servise taşıma işini bozmuyor
 * (`P2pState` de aynı şeyi yapıyor).
 */
sealed interface ProxyState {

    fun toMap(): Map<String, Any?>

    /** Dinleyici yok. Başlangıç hali ve `stop()` sonrası. */
    data object Stopped : ProxyState {
        // Anahtarı atlamak, bir önceki yayının "listening"ini haritada bırakırdı:
        // durum haritası yama değil, tam durum. Proxy durduğunda ekran durdu demeli.
        override fun toMap(): Map<String, Any?> = mapOf(
            Channels.StateKey.PROXY_STATUS to Channels.ProxyStatus.STOPPED,
        )
    }

    /**
     * @param httpPort null ise HTTP portu açılamadı (örn. başka bir uygulama tutuyor) ve
     *   proxy yalnız SOCKS5 ile çalışıyor. Yarım çalışmayı gizlememek için ayrı bir alan:
     *   §7, sessiz başarısızlığı bu uygulamanın baş düşmanı sayıyor.
     */
    data class Listening(
        val address: String,
        val socksPort: Int,
        val httpPort: Int?,
    ) : ProxyState {
        override fun toMap(): Map<String, Any?> = mapOf(
            Channels.StateKey.PROXY_STATUS to Channels.ProxyStatus.LISTENING,
            Channels.StateKey.PROXY_PORT to socksPort,
            Channels.StateKey.PROXY_HTTP_PORT to httpPort,
        )

        override fun toString() =
            "$address:$socksPort (SOCKS5)" + (httpPort?.let { " + $address:$it (HTTP)" } ?: "") +
                " dinleniyor"
    }

    data class Failed(val reason: String) : ProxyState {
        override fun toMap(): Map<String, Any?> = mapOf(
            Channels.StateKey.PROXY_STATUS to Channels.ProxyStatus.FAILED,
            Channels.StateKey.PROXY_ERROR to reason,
        )
    }
}
