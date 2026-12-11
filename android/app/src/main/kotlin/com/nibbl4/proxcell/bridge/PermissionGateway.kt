package com.nibbl4.proxcell.bridge

/**
 * The only thing the bridge expects from the permission layer.
 *
 * *Requesting* a permission is tied to the Activity, but the permission *flow* lives in
 * Flutter (ARCHITECTURE.md section 8, `features/setup/`). The interface sits here so that
 * [ControlChannelHandler] never sees Android APIs.
 */
interface PermissionGateway {

    /** One of the [Status] values. */
    fun status(): String

    /** Opens the system dialog; the result arrives at [onResult] as a [Status]. */
    fun request(onResult: (String) -> Unit)

    /** The only way out in the permanently denied case. */
    fun openAppSettings()

    object Status {
        const val GRANTED = "granted"
        const val DENIED = "denied"

        /** The user said "don't ask again" - can only be enabled from settings. */
        const val PERMANENTLY_DENIED = "permanentlyDenied"
    }
}
