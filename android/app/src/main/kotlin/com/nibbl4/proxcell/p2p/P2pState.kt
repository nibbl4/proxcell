package com.nibbl4.proxcell.p2p

import com.nibbl4.proxcell.bridge.Channels

/**
 * Why the tunnel closed - the explanation carried by [P2pState.Idle].
 *
 * **Why not `Failed` (the most critical decision of Stage 4 / Step 3).** Idle shutdown and the
 * battery threshold are **not an error**, they are the successful application of a policy:
 * section 7 writes idle auto shutdown as the item that "earns more than all other optimizations
 * combined". The screen draws `Failed` as a red "Error" and [Channels.ErrorCode]'s contract is
 * "every code takes on a fix button on screen" - putting a code with no fix into that list
 * would refute the rule.
 *
 * `Idle` does not lie: after the shutdown there really is no group. The only thing added is
 * "why not". The label on screen stays "Off", only the sentence under it changes -
 * the exhaustive `status` switches on the Dart side are not touched at all.
 *
 * @param reason the human sentence to show the user.
 * @param code one of the [Channels.CloseCode] values; the machine-readable identity.
 */
data class ShutdownNotice(val reason: String, val code: String)

/**
 * The engine's state. Serialized to the bridge with [toMap]; the keys are [Channels.StateKey].
 */
sealed interface P2pState {

    fun toMap(): Map<String, Any?>

    /**
     * No group. The initial state and the state after `stop()`.
     *
     * [notice] is set only for automatic shutdowns (idle, battery). When the user presses
     * Stop it is null: they know why it closed, a sentence would be redundant.
     *
     * **The keys are written on every publish, even if `notice` is null.** The map is a full
     * state, not a patch: if `CLOSE_REASON` is skipped the previous shutdown's sentence stays
     * alive on the Dart side and the user reads "closed while idle" even after pressing Start.
     */
    data class Idle(val notice: ShutdownNotice? = null) : P2pState {
        override fun toMap(): Map<String, Any?> = mapOf(
            Channels.StateKey.STATUS to Channels.Status.IDLE,
            Channels.StateKey.DEVICE_COUNT to 0,
            Channels.StateKey.CLOSE_REASON to notice?.reason,
            Channels.StateKey.CLOSE_CODE to notice?.code,
        )
    }

    /** `createGroup` was called, awaiting the result. Can take seconds. */
    data object Starting : P2pState {
        override fun toMap(): Map<String, Any?> = mapOf(
            Channels.StateKey.STATUS to Channels.Status.STARTING,
            Channels.StateKey.DEVICE_COUNT to 0,
        )
    }

    /**
     * The group is up.
     *
     * [ownerAddress] can be null: after the group is created the connection info can lag a
     * few hundred ms. This is the address the proxy will bind to in Stage 2 -
     * it must not be bound while null.
     */
    data class Active(
        val ssid: String,
        val passphrase: String,
        val ownerAddress: String?,
        val deviceCount: Int,
        val band: String?,
    ) : P2pState {
        override fun toMap(): Map<String, Any?> = mapOf(
            Channels.StateKey.STATUS to Channels.Status.ACTIVE,
            Channels.StateKey.SSID to ssid,
            Channels.StateKey.PASSPHRASE to passphrase,
            Channels.StateKey.OWNER_ADDRESS to ownerAddress,
            Channels.StateKey.DEVICE_COUNT to deviceCount,
            Channels.StateKey.BAND to band,
        )
    }

    /**
     * @param reason the **human sentence** to show the user. The raw reason (like `BUSY`) stays
     *   in parentheses inside the sentence: it has to be readable without throwing away the diagnosis.
     * @param code [Channels.ErrorCode], so the screen can pick a fix button. Parsing the
     *   text would be brittle.
     */
    data class Failed(
        val reason: String,
        val code: String = Channels.ErrorCode.UNKNOWN,
    ) : P2pState {
        override fun toMap(): Map<String, Any?> = mapOf(
            Channels.StateKey.STATUS to Channels.Status.FAILED,
            Channels.StateKey.DEVICE_COUNT to 0,
            Channels.StateKey.ERROR to reason,
            Channels.StateKey.ERROR_CODE to code,
        )
    }
}
