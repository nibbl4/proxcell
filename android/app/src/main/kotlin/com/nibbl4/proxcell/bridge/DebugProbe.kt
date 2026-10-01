package com.nibbl4.proxcell.bridge

/**
 * **GEÇİCİ — Aşama 2 / Adım 6'da silinecek.**
 *
 * ARCHITECTURE.md §4.4'ü (hücresel ağa mühürleme) proxy kodundan bağımsız olarak ölçmek için.
 * [PermissionGateway] gibi bir port: Flutter tipi içermiyor, motor tarafından uygulanıyor.
 */
fun interface DebugProbe {

    /** Bloklayan iş worker thread'de koşar; [onResult] main thread'de çağrılır. */
    fun probeCellular(onResult: (Map<String, Any?>) -> Unit)
}
