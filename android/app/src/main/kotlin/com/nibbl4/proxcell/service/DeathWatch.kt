package com.nibbl4.proxcell.service

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.nibbl4.proxcell.engine.RunExit
import com.nibbl4.proxcell.engine.RunLedger

/**
 * Ölüm tespiti — ARCHITECTURE.md §7 savunma katmanı 3.
 *
 * **Çözdüğü belirti.** Sistem servisi öldürdüğünde süreçle birlikte her şey gidiyor:
 * P2P grubu, soketler ve **ön plan bildirimi**. Yani uygulamanın tek teşhis yüzeyi tam
 * ihtiyaç duyulduğu anda kayboluyor; dizüstü internetsiz kalıyor ve kullanıcı bunu
 * farketmiyor. §7 bu hali "diğer bütün hatalardan yıkıcı" sayıyor.
 *
 * **Tespit, dirilme değil** (kullanıcı kararı). Bu sınıf grubu kurmuyor, servisi
 * başlatmıyor; tek işi [RunLedger]'ın bayrağını okumak, bildirimi atmak ve bayrağı
 * kapatmak. `START_NOT_STICKY` olduğu gibi duruyor — yarım bir dirilme (grup yok ama
 * servis ayakta) sessiz başarısızlığın ta kendisi olurdu.
 *
 * **Dürüst sınırı — kabul edilen bedel.** Tespit **anında değil.** Süreç ölürken hiçbir
 * alarm kurulmuyor ve hiçbir servis geri gelmiyor; bildirim ancak süreç bir sebeple
 * yeniden ayağa kalktığında görünüyor:
 *
 * | Yol | Gecikme |
 * | --- | --- |
 * | Kullanıcı uygulamayı açar | Saatler olabilir |
 * | Telefon şarja takılır ([DeathWatchReceiver]) | Dakikalar — §7'nin "şarjda kullanılacak bir uygulama" sonucu bunu en sık yol yapıyor |
 * | Telefon yeniden başlar ([DeathWatchReceiver]) | Hemen |
 *
 * Arada geçen sürede telefonda bunu söyleyen hiçbir şey yok. Kapatmanın tek yolu
 * periyodik bir alarm (pil maliyeti) ya da otomatik dirilme olurdu; ikisi de reddedildi.
 */
object DeathWatch {

    /**
     * Süreç başına bir kez — üç çağıran var ve ilk gelen kazanıyor.
     *
     * `@Volatile`: receiver sistemin binder thread'inden, Activity ve servis ana
     * looper'dan çağırıyor.
     */
    @Volatile
    private var reported = false

    /**
     * Önceki oturum temiz kapanmış mı diye bakar; kapanmamışsa haber verir.
     *
     * @param notify bildirim atılsın mı. **Servisin kendi açılışında `false`:** kullanıcı
     *   Başlat'a bastığı anda "tünel koptu" demek gürültü olurdu — bayrak yine de
     *   temizlenmeli, yoksa yeni oturumun ortasında eski ölüm bildirilirdi.
     */
    fun reportIfDied(context: Context, notify: Boolean) {
        if (reported) return
        reported = true

        val ledger = RunLedger(context)
        val death = ledger.readDeath() ?: return

        // Bayrak hemen iniyor: aynı ölümün ikinci kez bildirilmemesi buna bağlı.
        ledger.markStopped(RunExit.KILLED)
        val livedMs = death.lastAliveWall - death.startedWall
        Log.w(
            TAG,
            "[death] önceki oturum temiz kapanmadı " +
                "(rebooted=${death.rebooted} yaşadı=${livedMs / 1000}s " +
                "sonNabız=${death.lastAliveWall})",
        )

        if (notify) {
            val notifications = NotificationFactory(context)
            // Kanal kurulu olmayabilir: süreç bu açılışta yalnız receiver yüzünden
            // ayakta olabilir ve servisin onCreate'i hiç koşmamış olabilir.
            notifications.ensureChannels()
            notifications.deathAlert(death)
        }

        // Receiver'ın işi bitti: tünel ayakta değil, yani bizi uyandırmasının anlamı yok.
        setReceiverEnabled(context, false)
    }

    /**
     * [DeathWatchReceiver]'ı açar/kapatır.
     *
     * **Niçin manifestte `enabled="false"` ve buradan açılıyor.** Receiver yalnız "tünel
     * ayakta olmalı" dönemi boyunca var olmalı: uygulama kapalıyken her şarj takmada ve
     * her yeniden başlatmada süreç ayağa kalkmasın — §7'nin pil disiplini. Bileşen durumu
     * süreç ölümünden ve yeniden başlatmadan **sağ çıkıyor**, yani tam ihtiyaç duyulan
     * anda açık kalıyor ve kendi kendini kapatıyor.
     *
     * `DONT_KILL_APP`: bayrak değişimi süreci öldürmesin — çağıranlardan biri ayakta
     * tüneli taşıyan servisin kendisi.
     */
    fun setReceiverEnabled(context: Context, enabled: Boolean) {
        val state = if (enabled) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        runCatching {
            context.packageManager.setComponentEnabledSetting(
                ComponentName(context, DeathWatchReceiver::class.java),
                state,
                PackageManager.DONT_KILL_APP,
            )
        }.onFailure { Log.w(TAG, "ölüm bekçisi ${if (enabled) "açılamadı" else "kapatılamadı"}: ${it.message}") }
    }

    private const val TAG = "Proxcell"
}
