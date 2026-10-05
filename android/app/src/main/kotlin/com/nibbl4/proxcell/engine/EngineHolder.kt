package com.nibbl4.proxcell.engine

import android.content.Context

/**
 * Süreçteki tek motor ve onun durum relay'i.
 *
 * **Niçin tekil (Aşama 4 / Adım 0).** Motor Aşama 3'e kadar `MainActivity` içinde
 * kuruluyordu ve `onDestroy`'da yıkılıyordu — yani Activity'ye bağlı yaşıyordu. Android 16
 * arka plandaki süreci donduruyor, `accept()` duruyor, dizüstü sessizce internetini
 * kaybediyor. Motorun ömrü Activity'den koparıldı.
 *
 * **Ömrün sahibi servis, nesnenin adresi burası.** `ProxyForegroundService` motoru
 * başlatıp durduruyor (`start`/`stop` yalnız ondan geçiyor, bkz. `ProxyServiceClient`);
 * bu `object` ise "o motor nerede" sorusunun cevabı. Alternatif `bindService` + `Binder`
 * yoluydu: ders kitabı çözümü ama `getState`/`getSettings` bind tamamlanana kadar
 * cevapsız kalıyor, oysa ekran ilk karede ikisini de çekiyor. Tekil, o yarışı tamamen
 * kaldırıyor ve Dart tarafına tek satır değişiklik getirmiyor.
 *
 * **Kurulum ucuz ve yan etkisiz** — bu yüzden `getState` yolundan tembel kurulmasında
 * sakınca yok (okunarak doğrulandı, varsayılmadı):
 *
 * - `GroupSettings` + `UsageStore`: yalnız `SharedPreferences` okuyor.
 * - `P2pGroupManager` yapıcısı: `WifiP2pManager` referansı alıyor, **receiver kaydetmiyor**
 *   ve kanal açmıyor — ikisi de `start()` içinde.
 * - `CellularBinder` yapıcısı: `requestNetwork` dosyalamıyor.
 *
 * `applicationContext` tutuluyor: Activity sızdırmıyor ve motor ondan uzun yaşıyor.
 */
object EngineHolder {

    /** Motorun tek sink'i; dinleyiciler servis ve (varsa) Activity. */
    val relay = StateRelay()

    @Volatile
    private var instance: ProxcellEngine? = null

    /**
     * Motoru verir, yoksa kurar.
     *
     * `@Synchronized`: iki yerden birden çağrılabiliyor — köprü (ana thread) ve servisin
     * `onStartCommand`'ı. İki motor kurulması iki P2P yöneticisi ve iki `UsageStore`
     * demek olurdu; kalıcı sayaç o noktada iki kez sayardı.
     */
    @Synchronized
    fun of(context: Context): ProxcellEngine =
        instance ?: ProxcellEngine(context.applicationContext, relay::emit)
            .also { instance = it }

    /** Motor kurulmuşsa verir, **kurmaz**. Durdurma yollarının ihtiyacı bu. */
    fun peek(): ProxcellEngine? = instance
}
