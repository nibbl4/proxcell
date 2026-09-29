package com.nibbl4.proxcell.bridge

/**
 * Köprünün izin katmanından beklediği tek şey.
 *
 * İzin *isteme* Activity'ye bağlı bir iş, ama izin *akışı* Flutter'da
 * (ARCHITECTURE.md §8, `features/setup/`). Arayüz burada duruyor ki
 * [ControlChannelHandler] Android API'lerini hiç görmesin.
 */
interface PermissionGateway {

    /** [Status] değerlerinden biri. */
    fun status(): String

    /** Sistem diyaloğunu açar; sonuç [onResult]'a [Status] olarak gelir. */
    fun request(onResult: (String) -> Unit)

    /** Kalıcı ret durumunda tek çıkış yolu. */
    fun openAppSettings()

    object Status {
        const val GRANTED = "granted"
        const val DENIED = "denied"

        /** Kullanıcı "bir daha sorma" dedi — sadece ayarlardan açılabilir. */
        const val PERMANENTLY_DENIED = "permanentlyDenied"
    }
}
