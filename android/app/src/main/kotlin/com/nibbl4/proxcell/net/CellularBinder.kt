package com.nibbl4.proxcell.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import java.io.IOException
import java.net.InetAddress
import java.nio.channels.SocketChannel

/** An attempt to open an outbound socket while there is no cellular network reference. `REP 0x03` in SOCKS5. */
class NoCellularException(message: String = "No cellular network") : IOException(message)

/**
 * Binds **every** outbound socket the proxy opens to the cellular network (ARCHITECTURE.md section 4.4).
 *
 * It does not listen, does not relay, does not know protocols - its single responsibility is "exit from the right interface".
 *
 * Why it is needed: the P2P group and the cellular interface are active at the same time. When
 * the proxy opens a new socket Android decides which one it leaves through; on some devices the
 * P2P group is taken as the default network and outbound connections silently time out.
 *
 * This class imports nothing from the `io.flutter` and `bridge/` packages - so that moving it
 * into the foreground service in Stage 4 is a file move job.
 */
class CellularBinder(context: Context) {

    fun interface Listener {
        fun onCellularChanged(ready: Boolean)
    }

    private val cm = requireNotNull(context.getSystemService(ConnectivityManager::class.java)) {
        "Could not obtain ConnectivityManager"
    }

    @Volatile
    private var network: Network? = null

    @Volatile
    private var capabilities: NetworkCapabilities? = null

    @Volatile
    private var link: LinkProperties? = null

    @Volatile
    private var listener: Listener? = null

    /** The callback given to `requestNetwork`. If null the request was not filed. */
    private var callback: ConnectivityManager.NetworkCallback? = null

    val isReady: Boolean get() = network != null

    /** The moment [network] arrived. If 0 there is no network. */
    @Volatile
    private var readySinceMs: Long = 0L

    /**
     * How many ms ago the cellular network arrived; 0 if there is no network.
     *
     * For diagnosis: on a fresh PDN `network` is set but DNS does not work yet (measured,
     * window 1-3 s). Thanks to this value the proxy can say "network not ready" (`REP 0x03`)
     * instead of "could not resolve" (`REP 0x04`).
     */
    fun readyForMs(): Long {
        val since = readySinceMs
        return if (since == 0L) 0L else System.currentTimeMillis() - since
    }

    /** Like `rmnet_data0`. For diagnosis: "no cellular interface" instead of "no internet". */
    val interfaceName: String? get() = link?.interfaceName

    val localAddresses: List<InetAddress> get() = link?.linkAddresses?.map { it.address } ?: emptyList()

    val dnsServers: List<InetAddress> get() = link?.dnsServers ?: emptyList()

    /**
     * Diagnosis only. `NET_CAPABILITY_VALIDATED` is **not added** to the request: on some APNs
     * validation never completes, `onAvailable` then never arrives and no error is given either.
     */
    val validated: Boolean
        get() = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true

    /**
     * Files the cellular network request. Idempotent - a second call is a no-op.
     *
     * `requestNetwork`, not `registerNetworkCallback`: the latter is passive, while the phone is on
     * Wi-Fi a cellular [Network] may not exist at all. `requestNetwork` asks the system to *bring it
     * up* and does not change the app's default network.
     *
     * @return false if it could not be filed because of permission or quota.
     */
    fun start(listener: Listener?): Boolean {
        if (callback != null) {
            this.listener = listener
            return true
        }
        this.listener = listener

        // NetworkRequest.Builder() already starts with NOT_VPN + NOT_RESTRICTED + TRUSTED;
        // adding them is a no-op. NEVER clearCapabilities() - another app's VPN would match the request.
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

        val cb = object : ConnectivityManager.NetworkCallback() {

            override fun onAvailable(net: Network) {
                network = net
                readySinceMs = System.currentTimeMillis()
                capabilities = cm.getNetworkCapabilities(net)
                link = cm.getLinkProperties(net)
                Log.i(TAG, "cellular network ready: ${describe()} (netId=$net)")
                listener?.onCellularChanged(true)
            }

            override fun onCapabilitiesChanged(net: Network, caps: NetworkCapabilities) {
                if (net == network) capabilities = caps
            }

            override fun onLinkPropertiesChanged(net: Network, props: LinkProperties) {
                if (net == network) link = props
            }

            override fun onLost(net: Network) {
                // The loss of an old reference is of no concern.
                if (net != network) return
                network = null
                readySinceMs = 0L
                capabilities = null
                link = null
                Log.w(TAG, "cellular network lost (netId=$net)")
                // Closing open tunnels is mandatory (a socket bound to a torn-down Network gets
                // no RST and hangs until the kernel TCP timeout) but that job is no longer
                // here: the sockets are owned by NioProxyServer's single thread and the
                // closing goes through its queue. This callback comes from ConnectivityService's
                // thread; closing a registered channel from there would produce cancelled-key
                // races. The engine forwards this notification to the proxy.
                listener?.onCellularChanged(false)
            }
        }

        return try {
            // The overload with a timeout is NOT USED: after onUnavailable the system drops the
            // request, i.e. it does not survive flaps - and that is the only thing we need.
            cm.requestNetwork(request, cb)
            callback = cb
            Log.i(TAG, "cellular network request filed")
            true
        } catch (e: SecurityException) {
            Log.e(TAG, "CHANGE_NETWORK_STATE missing: ${e.message}")
            false
        } catch (e: RuntimeException) {
            // The one expected case: the per-UID limit of 100 pending requests
            // (ConnectivityManager.TooManyRequestsException - @hide in the public SDK,
            // so it cannot be caught by type). Landing here is proof that start/stop is
            // unbalanced; instead of crashing, log it with the class name and fail.
            Log.e(TAG, "could not file the network request (${e.javaClass.simpleName}): ${e.message}")
            false
        }
    }

    /** Always safe, it does not matter how many times it is called. */
    fun stop() {
        val cb = callback
        callback = null
        listener = null
        if (cb != null) {
            // If it was already removed it throws IllegalArgumentException.
            try {
                cm.unregisterNetworkCallback(cb)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "callback was already removed: ${e.message}")
            }
        }
        network = null
        readySinceMs = 0L
        capabilities = null
        link = null
    }

    /**
     * Resolves using the cellular network's DNS servers.
     *
     * `InetAddress.getByName` **cannot be used**: it uses the default network's resolver, which
     * either hangs or throws `UnknownHostException` while the P2P group is up.
     *
     * Blocks - never called from the main thread.
     */
    @Throws(IOException::class)
    fun resolve(host: String): Array<InetAddress> {
        val net = network ?: throw NoCellularException()
        val addresses = net.getAllByName(host)
        if (addresses.isNullOrEmpty()) throw IOException("no address for $host")
        return addresses
    }

    /**
     * Binds an **unconnected** [SocketChannel] to the cellular network - the whole reason for the
     * project (ARCHITECTURE.md section 4.4).
     *
     * The selector loop's entry gate and the only "open a socket" path in this class: connecting
     * is done by the caller itself (non-blocking `connect` + `OP_CONNECT` + `finishConnect`),
     * because a blocking `connect` on the selector thread stops all connections.
     *
     * The order is always **bind -> connect**: `Network.bindSocket` requires the socket to be
     * unconnected, binding after connecting is not ineffective but a `SocketException`.
     *
     * That the channel adapter (`channel.socket()`) is truly bound was **measured** (Stage 3 /
     * Step 1, temporary probe): while the default network was Wi-Fi the bound channel and the
     * bound `Socket` gave the same cellular local address and the same egress IP, while the
     * unbound channel exited via Wi-Fi.
     */
    @Throws(IOException::class)
    fun bindChannel(channel: SocketChannel) {
        val net = network ?: throw NoCellularException()
        net.bindSocket(channel.socket())
    }

    fun describe(): String {
        if (network == null) return "none"
        val ip = localAddresses.firstOrNull()?.hostAddress ?: "?"
        return "${interfaceName ?: "?"} / $ip / ${if (validated) "validated" else "unvalidated"}"
    }

    private companion object {
        const val TAG = "Proxcell"
    }
}
