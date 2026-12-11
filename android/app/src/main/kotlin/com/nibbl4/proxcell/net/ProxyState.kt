package com.nibbl4.proxcell.net

import com.nibbl4.proxcell.bridge.Channels

/**
 * The proxy's own state - in the `P2pState` pattern, serialized to the bridge with [toMap].
 *
 * The `net/` package imports nothing from `io.flutter`; `Channels` is a Flutter-independent
 * constant vocabulary, so it does not break Stage 4's move into the service
 * (`P2pState` does the same thing).
 */
sealed interface ProxyState {

    fun toMap(): Map<String, Any?>

    /** No listener. The initial state and the state after `stop()`. */
    data object Stopped : ProxyState {
        // Skipping the key would leave the previous publish's "listening" in the map:
        // the state map is a full state, not a patch. When the proxy stops the screen must say stopped.
        override fun toMap(): Map<String, Any?> = mapOf(
            Channels.StateKey.PROXY_STATUS to Channels.ProxyStatus.STOPPED,
        )
    }

    /**
     * @param httpPort if null the HTTP port could not be opened (e.g. another app holds it) and
     *   the proxy works over SOCKS5 only. A separate field so as not to hide a half-working
     *   state: section 7 counts silent failure as this app's chief enemy.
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
                " listening"
    }

    data class Failed(val reason: String) : ProxyState {
        override fun toMap(): Map<String, Any?> = mapOf(
            Channels.StateKey.PROXY_STATUS to Channels.ProxyStatus.FAILED,
            Channels.StateKey.PROXY_ERROR to reason,
        )
    }
}
