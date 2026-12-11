package com.nibbl4.proxcell.engine

import android.content.Context
import android.os.SystemClock

/**
 * "Tünel ayakta olmalı" bayrağı ve nabzı — **ölüm tespitinin tek kaynağı**
 * (ARCHITECTURE.md §7 savunma katmanı 3).
 *
 * **Çözdüğü belirti.** Servis öldürüldüğünde (bellek baskısı, Samsung'un "uygulamayı
 * uyut" katmanı) süreçle birlikte her şey gidiyor: P2P grubu, soketler, ve ön plan
 * bildirimi. Geriye hiçbir iz kalmıyor — yani proxy öldükten sonra uygulama **yeniden
 * doğduğunda bile** öldüğünü bilmiyor, kullanıcıya hiçbir şey söylemiyor. §7 bunu
 * diğer bütün hatalardan yıkıcı sayıyor: dizüstü internetini kaybediyor ve kullanıcı
 * anında anlamıyor.
 *
 * **Çalışma şekli — tek değişmez.** Bayrak yalnız motorun kendi çıkış yollarında
 * siliniyor ([ProxcellEngine.stop], `abandon`, `dispose`). `kill -9` ile gidildiğinde
 * hiçbiri koşmuyor, yani bayrak `true` kalıyor. Sonraki açılışta `true` görmek tanım
 * gereği "temiz durmadım, öldürüldüm" demek. Üçüncü bir hal yok.
 *
 * **Niçin servis tarafında değil.** `ProxyForegroundService.onDestroy` emniyet ağı olarak
 * `stop()`'u zaten çağırıyor; silme işini servise koymak aynı işi iki yerde yapmak ve
 * ikisinin zamanla ayrışması olurdu. "İki kez durdurmak zararsız olmalı" motorun
 * sözleşmesi (bkz. [ProxcellEngine] `running`), bu da onun parçası.
 *
 * Aynı `SharedPreferences` dosyası ([UsageStore] ve `GroupSettings` ile): teşhiste tek
 * dosyayı okumak tek komut, ve `adb install -r`'ın kalıcı veriyi koruduğu 09.10'da
 * ölçüldü.
 */
class RunLedger(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Motor başladı — bayrak kalkıyor.
     *
     * `apply()` asenkron ama sıra garantili; `commit()` ana thread'de disk bekletirdi ve
     * [ProxyForegroundService.startEngine] soketleri açmadan önce buradan geçiyor.
     */
    fun markRunning() {
        val now = System.currentTimeMillis()
        prefs.edit()
            .putBoolean(KEY_WANTED, true)
            .putLong(KEY_STARTED_WALL, now)
            .putLong(KEY_ALIVE_WALL, now)
            .putLong(KEY_ALIVE_ELAPSED, SystemClock.elapsedRealtime())
            .remove(KEY_EXIT)
            .apply()
    }

    /**
     * Dakikalık nabız — ölüm **anının** tek kaynağı.
     *
     * Bayrak tek başına "öldüm" diyor, "ne zaman" demiyor. Kullanıcıya "tünel 16:04'te
     * koptu" demenin başka yolu yok: süreç ölürken hiçbir şey yazamıyor, yani son yazılan
     * nabız son yaşanan dakikadır. Çözünürlük ±60 sn — daha seyrek yazmak mesajı "son
     * birkaç dakika içinde" diye bulanıklaştırırdı.
     *
     * [KEY_ALIVE_ELAPSED] ikinci bir iş yapıyor: `elapsedRealtime` boot'ta sıfırlanıyor,
     * yani kayıtlı değer şimdikinden **büyükse** arada telefon yeniden başlamış. "Sistem
     * öldürdü" ile "telefon kapandı" farklı olaylar ve kullanıcıya farklı şey söylüyorlar.
     */
    fun heartbeat() {
        if (!prefs.getBoolean(KEY_WANTED, false)) return
        prefs.edit()
            .putLong(KEY_ALIVE_WALL, System.currentTimeMillis())
            .putLong(KEY_ALIVE_ELAPSED, SystemClock.elapsedRealtime())
            .apply()
    }

    /**
     * Temiz çıkış — bayrak iniyor, sebebi kalıyor.
     *
     * [exit] teşhis için: "kullanıcı mı durdurdu, boşta mı kapandı, pil mi bitti" sorusu
     * bir sonraki oturumda yalnız buradan cevaplanıyor. Bayrak zaten inmiş olsa bile
     * yazılıyor (idempotans: iki kez durdurmak zararsız).
     */
    fun markStopped(exit: String) {
        prefs.edit()
            .putBoolean(KEY_WANTED, false)
            .putString(KEY_EXIT, exit)
            .apply()
    }

    /**
     * Önceki oturum temiz kapanmış mı — **`null` ise kapanmış**, değilse öldürülmüş.
     *
     * Çağıran bunu bir kez okuyup [markStopped] ile kapatıyor; aksi halde aynı ölüm her
     * açılışta yeniden bildirilirdi.
     */
    fun readDeath(): Death? {
        if (!prefs.getBoolean(KEY_WANTED, false)) return null
        val aliveElapsed = prefs.getLong(KEY_ALIVE_ELAPSED, 0L)
        return Death(
            lastAliveWall = prefs.getLong(KEY_ALIVE_WALL, 0L),
            startedWall = prefs.getLong(KEY_STARTED_WALL, 0L),
            // Kayıtlı elapsed şimdikinden büyük: sayaç sıfırlanmış, yani boot olmuş.
            rebooted = aliveElapsed > SystemClock.elapsedRealtime(),
        )
    }

    /**
     * Önceki oturumun öldürüldüğü hali.
     *
     * @param lastAliveWall son nabzın duvar saati — "yaklaşık şu saatte koptu".
     * @param startedWall tünelin açıldığı an; ne kadar yaşadığı buradan çıkıyor.
     * @param rebooted telefon yeniden başladığı için mi gitti (sistem öldürmesi değil).
     */
    data class Death(
        val lastAliveWall: Long,
        val startedWall: Long,
        val rebooted: Boolean,
    )

    private companion object {
        /** [UsageStore] ve `GroupSettings` ile aynı dosya — bilerek. */
        const val PREFS = "proxcell"

        const val KEY_WANTED = "run.wanted"
        const val KEY_STARTED_WALL = "run.startedWall"
        const val KEY_ALIVE_WALL = "run.aliveWall"
        const val KEY_ALIVE_ELAPSED = "run.aliveElapsed"
        const val KEY_EXIT = "run.exit"
    }
}

/**
 * [RunLedger.markStopped]'ın sebep değerleri — logcat ve teşhis için.
 *
 * Kullanıcıya gösterilmiyor; gösterilen metin `ShutdownNotice`'tan geliyor. Bu sabitler
 * "bir sonraki oturumda prefs'e bakan insan ne görecek" sorusunun cevabı.
 */
object RunExit {
    /** Kullanıcı Durdur'a bastı (uygulamadan ya da bildirimden). */
    const val USER = "user"

    /**
     * Önceki oturumun öldürüldüğü **tespit edildi** ve bildirildi.
     *
     * Bayrağı indirmek zorunlu: inmezse aynı ölüm her açılışta yeniden bildirilirdi.
     */
    const val KILLED = "killed"

    /** Boşta kapanma ateşledi (§7'nin en etkili optimizasyon kalemi). */
    const val IDLE = "idle"

    /** Pil eşiği altına düştü. */
    const val BATTERY = "battery"

    /** Wi-Fi açılmadı, başlatma penceresi doldu (`ProxcellEngine.abandon`). */
    const val WIFI_TIMEOUT = "wifiTimeout"

    /** Activity yıkıldı ve motor onunla gitti (`dispose`) — normalde servis yaşatıyor. */
    const val DISPOSED = "disposed"
}
