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

        // --- ayarlar ve veri sayacı ---
        const val GET_SETTINGS = "getSettings"

        /** Ad/parolayı kaydeder; grup ayaktaysa yeni değerlerle yeniden kurar. */
        const val SAVE_SETTINGS = "saveSettings"

        const val RESET_USAGE = "resetUsage"

        /**
         * Boşta kapanma ve pil eşikleri.
         *
         * **[GET_SETTINGS]/[SAVE_SETTINGS] genişletilmedi, bilerek.** O yolun yan etkisi
         * **grubu yeniden kurmak**: yayındaki bir grubun SSID'si ya da parolası
         * değiştirilemiyor, yani kaydetmek bağlı dizüstünü düşürüyor. Pil eşiğini
         * değiştirmenin böyle bir bedeli olmamalı. Tek metoda katlamak "hangi alan
         * değiştiyse ona göre davran" diff mantığı demek olurdu.
         */
        const val GET_POWER_SETTINGS = "getPowerSettings"
        const val SAVE_POWER_SETTINGS = "savePowerSettings"

        // İzin akışı Flutter'da, isteme işi Activity'de (§8).
        const val PERMISSION_STATUS = "permissionStatus"
        const val REQUEST_PERMISSION = "requestPermission"
        const val OPEN_APP_SETTINGS = "openAppSettings"

        // --- kurulum adımları (§7 savunma katmanı 2) ---
        //
        // Durum burada **çekiliyor**, [STATE] akışına girmiyor: muafiyet olay güdümlü
        // değil, yalnız kurulum ekranı ve hotspot kartı soruyor. Anahtarları
        // `SetupGateway.Key` tutuyor.

        const val SETUP_STATUS = "setupStatus"
        const val OPEN_BATTERY_EXEMPTION = "openBatteryExemption"

        /** Samsung'un bakım ekranı; cevabı "o ekran mı açıldı, yedeği mi". */
        const val OPEN_APP_SLEEP_SETTINGS = "openAppSleepSettings"

        /** Alt sayfa gösterildi — bir daha kendiliğinden açılmıyor. */
        const val MARK_BATTERY_PROMPT_SHOWN = "markBatteryPromptShown"

        // --- arayüz tercihi: tema modu (system | light | dark) ---
        const val GET_THEME_MODE = "getThemeMode"
        const val SET_THEME_MODE = "setThemeMode"

        // --- hata kartlarının çözüm düğmeleri (Adım 1b) ---

        const val OPEN_WIFI_PANEL = "openWifiPanel"
        const val OPEN_INTERNET_PANEL = "openInternetPanel"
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

        /**
         * Hatanın makine okunur kimliği — [ErrorCode] değerlerinden biri.
         *
         * [ERROR] insan cümlesi, bu ise ekranın **çözüm düğmesi koyabilmesi** için.
         * Mesaj metnini ayrıştırmak kırılgan olurdu: metin kullanıcıya göre değişir,
         * kod değişmez.
         */
        const val ERROR_CODE = "errorCode"

        /**
         * Tünel niçin kapandı — otomatik kapanmalarda dolu, kullanıcı durdurduğunda null.
         *
         * **[ERROR]'dan ayrı olmasının sebebi anlamsal.** Boşta kapanma ve pil eşiği bir
         * hata değil, uygulanmış bir politika: ekran bunları "Hata" diye kırmızı
         * göstermemeli, "Kapalı" diye gri gösterip altına gerekçeyi yazmalı. Aynı alanı
         * paylaşmak iki farklı anlamı tek yerde taşımak olurdu.
         */
        const val CLOSE_REASON = "closeReason"

        /** [CloseCode] değerlerinden biri; makine okunur kimlik. */
        const val CLOSE_CODE = "closeCode"

        const val PROXY_STATUS = "proxyStatus"
        const val PROXY_PORT = "proxyPort"

        /**
         * HTTP proxy portu (Adım 3). **null olabilir:** port açılamadıysa proxy yalnız
         * SOCKS5 ile çalışıyor ve ekran bunu söylemek zorunda — §7'nin sessiz
         * başarısızlık kuralı.
         */
        const val PROXY_HTTP_PORT = "proxyHttpPort"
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

        /**
         * Bu `start()`'tan beri ve kurulumdan beri taşınan bayt.
         *
         * Proxy sayaçları ([BYTES_UP]/[BYTES_DOWN]) proxy nesnesiyle birlikte sıfırlanıyor;
         * bunlar `UsageStore`'dan geliyor ve grup yeniden kurulsa da süreç ölse de
         * yaşıyor. Hepsi **çekilen** tarafta: bir sayfa yüklemede binlerce kez değişiyorlar.
         */
        const val SESSION_UP = "sessionUp"
        const val SESSION_DOWN = "sessionDown"
        const val TOTAL_UP = "totalUp"
        const val TOTAL_DOWN = "totalDown"

        /**
         * Pil seviyesi ve şarj durumu — **çekilen** tarafta (Aşama 4 / Adım 3).
         *
         * Basılan tarafa koymak her yüzde değişiminde bütün snapshot'ı yayınlamak ve
         * Flutter'ı uyandırmak olurdu; oysa bu bilgiyi yalnız **ekran öndeyken** biri
         * okuyor ve orada zaten 2 saniyelik `getState` nabzı var. Arka plandaki tüketici
         * (bildirim) durum haritasından değil, `NotificationFactory.build`'in `notes`
         * parametresinden besleniyor.
         */
        const val BATTERY_LEVEL = "batteryLevel"
        const val BATTERY_CHARGING = "batteryCharging"

        /**
         * Pil uyarı cümlesi; **null ise uyarı yok** ve ekranda satır çıkmıyor.
         *
         * Metni politika üretiyor ([power.BatteryPolicy.note]): eşiği ve askıya alma
         * kuralını bilen taraf orası. Ekranın eşiği ayrıca çekip karşılaştırması, kuralın
         * kopyasını iki yerde tutmak olurdu.
         */
        const val BATTERY_WARNING = "batteryWarning"
    }

    /** [StateKey.STATUS] değerleri. */
    object Status {
        const val IDLE = "idle"
        const val STARTING = "starting"
        const val ACTIVE = "active"
        const val FAILED = "failed"
    }

    /**
     * [StateKey.ERROR_CODE] değerleri.
     *
     * Her kodun ekranda bir **çözümü** var (ya da bilinçli olarak yok): bir hata kodu
     * eklemek, kullanıcıya ne yapacağını söylemeyi de üstlenmek demek. §7 uygulamanın
     * işini "sessiz başarısızlığı önlemek" diye tanımlıyor; ham `reasonName` basmak
     * (eski davranış) teşhis değil, yanıltma.
     */
    object ErrorCode {
        /** Wi-Fi radyosu kapalı. Grup kurulamaz; açılınca otomatik yeniden denenir. */
        const val WIFI_OFF = "wifiOff"

        /** `createGroup` BUSY döndü ama Wi-Fi açık. Çözüm: radyoyu kapat-aç. */
        const val BUSY = "busy"

        /** `NEARBY_WIFI_DEVICES` yok (§4.5). Çözüm: uygulama ayarları. */
        const val PERMISSION = "permission"

        /** Cihaz Wi-Fi Direct desteklemiyor. Çözüm **yok** — düğme de konmuyor. */
        const val UNSUPPORTED = "unsupported"

        /** P2P kanalı düştü. Çözüm: yeniden Başlat. */
        const val CHANNEL_LOST = "channelLost"

        const val UNKNOWN = "unknown"
    }

    /**
     * [StateKey.CLOSE_CODE] değerleri — tünelin kendiliğinden kapanma sebepleri.
     *
     * **[ErrorCode]'un "her kod bir çözüm düğmesi üstlenir" kuralı burada bilinçli olarak
     * geçerli değil.** Çözüm zaten ekranın birincil düğmesi (Başlat); ikinci bir düğme
     * koymak gürültü olurdu. Kod yine de gerekiyor: ekranın ve ileride ölçüm betiklerinin
     * cümleyi ayrıştırmadan hangi politikanın ateşlediğini bilmesi için.
     */
    object CloseCode {
        /** Trafiksizlik eşiği doldu (§7'nin en etkili optimizasyon kalemi). */
        const val IDLE_SHUTDOWN = "idleShutdown"

        /** Pil kapanma eşiğinin altına düştü. */
        const val BATTERY_LOW = "batteryLow"
    }

    /** [StateKey.PROXY_STATUS] değerleri — `ProxyState` alt tiplerinin karşılığı. */
    object ProxyStatus {
        const val STOPPED = "stopped"
        const val LISTENING = "listening"
        const val FAILED = "failed"
    }
}
