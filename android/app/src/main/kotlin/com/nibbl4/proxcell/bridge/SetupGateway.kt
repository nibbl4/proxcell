package com.nibbl4.proxcell.bridge

/**
 * Köprünün kurulum adımlarından beklediği tek şey — ARCHITECTURE.md §7 savunma katmanı 2.
 *
 * [PermissionGateway]'in ikizi: sistem ekranlarını *açmak* Activity'ye bağlı bir iş, ama
 * akış Flutter'da (§8, `features/setup/`). Arayüz burada duruyor ki
 * [ControlChannelHandler] Android API'lerini hiç görmesin.
 *
 * **İki adımın doğası farklı ve bu arayüz farkı gizlemiyor.** Pil optimizasyonu muafiyeti
 * sistemden *okunabiliyor* ([Key.BATTERY_EXEMPT] gerçek durumdur). Samsung'un "uygulamayı
 * uyut" listesi için public API **yok**: [Key.SLEEP_STEP_DONE] yalnızca kullanıcının
 * "yaptım" dediğinin kaydı, doğrulama değil. Ekran bunu kullanıcıya da söylüyor —
 * doğrulanamayan bir adımı doğrulanmış gibi göstermek §7'nin sessiz başarısızlığı olurdu.
 *
 * Durum bu arayüzden **çekiliyor**, durum akışına girmiyor: olay güdümlü değil, yalnız
 * kurulum ekranı ve hotspot kartı soruyor.
 */
interface SetupGateway {

    /** [Key] anahtarlarıyla kurulum adımlarının son hali. */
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

    /** Kullanıcı uyku adımını yaptığını bildirdi. Doğrulama yok (bkz. sınıf yorumu). */
    fun markSleepStepDone(done: Boolean)

    /** Kurulum ekranı görüldü: bir sonraki açılışta önüne çıkmıyor, karta düşüyor. */
    fun markSetupSeen()

    object Key {
        /** Sistemden okunan **gerçek** durum. */
        const val BATTERY_EXEMPT = "batteryExempt"

        /** Kullanıcının onayı — doğrulanmış durum **değil**. */
        const val SLEEP_STEP_DONE = "sleepStepDone"

        /** Kurulum ekranı bir kez görüldü mü (ilk açılış kapısı için). */
        const val SETUP_SEEN = "setupSeen"

        /** Samsung'un bakım ekranı bu cihazda açılabiliyor mu — ekran metni buna bakıyor. */
        const val SLEEP_SCREEN_AVAILABLE = "sleepScreenAvailable"
    }
}
