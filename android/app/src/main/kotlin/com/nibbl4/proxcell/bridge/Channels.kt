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
    }

    /**
     * [STATE] üzerinden giden haritanın anahtarları.
     *
     * **İki grup, iki yön.** Üstteki anahtarlar olay güdümlü ve nadir (başlat, durdur,
     * ağ flap'i) — akışa **basılır**. Alttaki üç sayaç bir sayfa yüklemede binlerce kez
     * değişiyor; olay başına basmak ARCHITECTURE.md §7'nin "seyrek arayüz güncellemesi"
     * maddesini doğrudan ihlal ederdi, o yüzden yalnızca [Method.GET_STATE] ile
     * **çekilir**. Ayrım `ProxcellEngine`'de: `snapshot()` basar, `currentState()` çeker.
     */
    object StateKey {
        const val STATUS = "status"
        const val SSID = "ssid"
        const val PASSPHRASE = "passphrase"
        const val OWNER_ADDRESS = "ownerAddress"
        const val DEVICE_COUNT = "connectedDeviceCount"
        const val BAND = "band"
        const val ERROR = "errorMessage"

        const val PROXY_STATUS = "proxyStatus"
        const val PROXY_PORT = "proxyPort"
        const val PROXY_ERROR = "proxyErrorMessage"
        const val CELLULAR_READY = "cellularReady"

        /**
         * Hücresel arayüzün adı (`rmnet0`) — teşhis için, süs değil.
         *
         * "İnternet çalışmıyor"u, adb kablosu olmadan, ekranda "arayüz yok"a çeviren
         * şey bu. §7 uygulamanın işini sessiz başarısızlığı önlemek diye tanımlıyor.
         */
        const val CELLULAR_IFACE = "cellularInterface"

        // --- sadece getState (pull) ---
        const val ACTIVE_CONNECTIONS = "activeConnections"
        const val BYTES_UP = "bytesUp"
        const val BYTES_DOWN = "bytesDown"
    }

    /** [StateKey.STATUS] değerleri. */
    object Status {
        const val IDLE = "idle"
        const val STARTING = "starting"
        const val ACTIVE = "active"
        const val FAILED = "failed"
    }

    /** [StateKey.PROXY_STATUS] değerleri — `ProxyState` alt tiplerinin karşılığı. */
    object ProxyStatus {
        const val STOPPED = "stopped"
        const val LISTENING = "listening"
        const val FAILED = "failed"
    }
}
