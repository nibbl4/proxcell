package com.nibbl4.proxcell.net

/**
 * Proxy'nin kendi durumu — `P2pState` kalıbında.
 *
 * Köprüye serileşmesi (`proxyStatus` / `proxyPort` anahtarları) Aşama 2 / Adım 6'da
 * gelecek; şu ana kadar doğrulama logcat ve `ss` üzerinden yapılıyor.
 */
sealed interface ProxyState {

    /** Dinleyici yok. Başlangıç hali ve `stop()` sonrası. */
    data object Stopped : ProxyState

    data class Listening(val address: String, val port: Int) : ProxyState {
        override fun toString() = "$address:$port dinleniyor"
    }

    data class Failed(val reason: String) : ProxyState
}
