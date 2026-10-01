package com.nibbl4.proxcell.bridge

/**
 * Köprünün tek sözlüğü. Dart tarafı bu isimlere karşı yazılır; bir isim
 * değişecekse iki yerde birden değişmeli (buradaki sabit + Dart karşılığı).
 *
 * ARCHITECTURE.md §3: köprü asimetrik — komutlar [CONTROL] üzerinden aşağı iner ve
 * cevap bekler, durum [STATE] üzerinden yukarı akar ve Flutter sormadan gelir.
 */
object Channels {

    private const val PREFIX = "com.nibbl4.proxcell"

    /** MethodChannel — Flutter komut verir, cevap bekler. */
    const val CONTROL = "$PREFIX/control"

    /** EventChannel — Kotlin durum yayar, Flutter dinler. */
    const val STATE = "$PREFIX/state"

    /** [CONTROL] üzerindeki komutlar. */
    object Method {
        const val START_GROUP = "startGroup"
        const val STOP_GROUP = "stopGroup"
        const val GET_STATE = "getState"

        // İzin akışı Flutter'da, isteme işi Activity'de (§8).
        const val PERMISSION_STATUS = "permissionStatus"
        const val REQUEST_PERMISSION = "requestPermission"
        const val OPEN_APP_SETTINGS = "openAppSettings"

        /** GEÇİCİ — Aşama 2 / Adım 6'da silinecek. ARCHITECTURE.md §4.4 ölçümü. */
        const val DEBUG_PROBE_CELLULAR = "debugProbeCellular"
    }

    /** [STATE] üzerinden giden haritanın anahtarları. */
    object StateKey {
        const val STATUS = "status"
        const val SSID = "ssid"
        const val PASSPHRASE = "passphrase"
        const val OWNER_ADDRESS = "ownerAddress"
        const val DEVICE_COUNT = "connectedDeviceCount"
        const val BAND = "band"
        const val ERROR = "errorMessage"
    }

    /** [StateKey.STATUS] değerleri. */
    object Status {
        const val IDLE = "idle"
        const val STARTING = "starting"
        const val ACTIVE = "active"
        const val FAILED = "failed"
    }
}
