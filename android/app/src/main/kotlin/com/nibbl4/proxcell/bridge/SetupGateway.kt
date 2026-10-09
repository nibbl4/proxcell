package com.nibbl4.proxcell.bridge

/**
 * Pil muafiyeti — ARCHITECTURE.md §7 savunma katmanı 2.
 *
 * [PermissionGateway] ile aynı kalıp: sistem ekranını *açmak* Activity'ye bağlı bir iş,
 * akış Flutter'da. [ControlChannelHandler] Android API'si görmüyor.
 *
 * **Sunum 09.10'da değişti.** Önce tam ekran bir kurulum sayfası vardı ve uygulama ona
 * açılıyordu; kullanıcı bunu reddetti ("indirdiğim vpnler daha modern ve kolay"). Katman
 * duruyor, karşılama ekranı gitti: muafiyet artık **ilk başarılı başlatmadan sonra**,
 * tek düğmelik bir alt sayfayla soruluyor. [Key.BATTERY_PROMPT_SHOWN] o sayfanın bir kez
 * gösterildiğinin kaydı — ikinci kez rahatsız etmemek için.
 *
 * Samsung'un uygulama uyku listesi de kaldı ama **ikincil**: public API'si yok, yani
 * durumu okunamıyor ve bir onay kutusuyla "yaptım" dedirtmek kullanıcıya iş çıkarmaktan
 * başka bir şey değildi. Artık yalnız ekranı açan bir bağlantı.
 */
interface SetupGateway {

    /** [Key] anahtarlarıyla muafiyetin son hali. */
    fun status(): Map<String, Any?>

    /**
     * Pil optimizasyonu muafiyeti diyaloğunu açar (tek dokunuşta "İzin ver").
     *
     * Diyalog bulunamazsa sistemin muafiyet listesine düşülür — kullanıcı orada
     * uygulamayı kendi bulur. Sessizce hiçbir şey yapmamak seçenek değil.
     */
    fun openBatteryExemption()

    /**
     * Samsung'un uygulama uyku/pil bakım ekranını açar.
     *
     * @return `true` ise Samsung'un kendi ekranı açıldı; `false` ise bu cihazda yok ve
     *   uygulama detay ayarlarına düşüldü — ekran kullanıcıya hangisine düştüğünü
     *   söylemek zorunda, yoksa "yanlış ekran açıldı" diye okunuyor.
     */
    fun openAppSleepSettings(): Boolean

    /** Alt sayfa gösterildi: bir daha kendiliğinden açılmıyor. */
    fun markBatteryPromptShown()

    object Key {
        /** Sistemden okunan **gerçek** durum. */
        const val BATTERY_EXEMPT = "batteryExempt"

        /** Alt sayfa daha önce gösterildi mi. */
        const val BATTERY_PROMPT_SHOWN = "batteryPromptShown"

        /** Samsung'un bakım ekranı bu cihazda açılabiliyor mu — bağlantı buna göre çiziliyor. */
        const val SLEEP_SCREEN_AVAILABLE = "sleepScreenAvailable"
    }
}
