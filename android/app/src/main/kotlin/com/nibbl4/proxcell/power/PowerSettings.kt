package com.nibbl4.proxcell.power

import android.content.Context

/** Kullanıcının girdiği güç ayarı kabul edilemez. Mesajı doğrudan ekranda gösteriliyor. */
class InvalidPowerSettings(message: String) : IllegalArgumentException(message)

/**
 * Boşta kapanma ve pil eşikleri — **kalıcı**, `SharedPreferences`'ta.
 *
 * **Niçin `GroupSettings`'ten ayrı.** O sınıfın kimliği "`WifiP2pConfig`'in istediği şey"
 * ve sahibi `p2p/` paketi; motor onu doğrudan P2P yöneticisine veriyor. Bunun tüketicisi
 * `power/` ve servis. Dahası `saveSettings`'in **yan etkisi grubu yeniden kurmak** —
 * yayındaki bir grubun SSID'si değiştirilemiyor, yani bağlı dizüstü düşüyor. Pil eşiğini
 * değiştirmenin böyle bir bedeli olmamalı; iki ayrı köprü metodu bu yüzden var.
 * ARCHITECTURE.md §8 `power/` paketini zaten öngörüyor.
 *
 * **Üç ayar, hepsi kapatılabilir.** Kullanıcı kararı: eşikler sabit değil. Varsayılanlar
 * §7'den geliyor ("10-15 dakika trafiksizlik", "%20'de uyarı, %10'da otomatik kapanma").
 *
 * **Dördüncü knob bilerek yok.** "Şarjda askıya al" ayar olarak sunulmuyor:
 * [BatteryPolicy] bunu seviyenin gerçekten düşüp düşmediğine bakarak kendisi karar
 * veriyor. Kullanıcıya ölçemeyeceği bir karar yüklemek olurdu.
 */
class PowerSettings(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Kaç dakika trafiksizlikten sonra tünel kapanıyor; **0 = kapalı**.
     *
     * §7'nin en etkili optimizasyon kalemi. Değer kümeden biri olmak zorunda — serbest
     * sayı kabul etmek, ekranda `SegmentedButton` yerine metin alanı demek olurdu ve
     * "3 dakika" gibi kullanılamaz bir değere kapı açardı.
     */
    var idleShutdownMinutes: Int
        get() = prefs.getInt(KEY_IDLE, DEFAULT_IDLE).takeIf { it in IDLE_CHOICES }
            ?: DEFAULT_IDLE
        private set(value) = prefs.edit().putInt(KEY_IDLE, value).apply()

    /** Hangi pil yüzdesinde uyarı veriliyor; **0 = kapalı**. */
    var batteryWarnPercent: Int
        get() = prefs.getInt(KEY_WARN, DEFAULT_WARN)
        private set(value) = prefs.edit().putInt(KEY_WARN, value).apply()

    /** Hangi pil yüzdesinde tünel kendiliğinden kapanıyor; **0 = kapalı**. */
    var batteryStopPercent: Int
        get() = prefs.getInt(KEY_STOP, DEFAULT_STOP)
        private set(value) = prefs.edit().putInt(KEY_STOP, value).apply()

    /**
     * Doğrular ve kaydeder. Doğrulama **burada**, Dart'ta değil — `GroupSettings`'le aynı
     * gerekçe: kuralı dayatan taraf bilginin kaynağıdır.
     *
     * Fırlatılan tip `IllegalArgumentException`: `ControlChannelHandler` onu zaten
     * yakalayıp `invalidSettings` koduna çeviriyor, yani köprüde yeni hata yolu
     * gerekmiyor ve Dart'taki `InvalidSettingsException` olduğu gibi çalışıyor.
     *
     * @throws InvalidPowerSettings mesajı kullanıcıya gösterilmek üzere.
     */
    fun update(idleMinutes: Int, warnPercent: Int, stopPercent: Int) {
        if (idleMinutes !in IDLE_CHOICES) {
            throw InvalidPowerSettings("Boşta süresi şunlardan biri olmalı: ${IDLE_CHOICES.joinToString()}")
        }
        if (warnPercent != 0 && warnPercent !in WARN_RANGE) {
            throw InvalidPowerSettings("Uyarı eşiği %${WARN_RANGE.first}-${WARN_RANGE.last} arası olmalı")
        }
        if (stopPercent != 0 && stopPercent !in STOP_RANGE) {
            throw InvalidPowerSettings("Kapanma eşiği %${STOP_RANGE.first}-${STOP_RANGE.last} arası olmalı")
        }
        // İkisi de açıkken kapanma uyarının altında olmalı, yoksa uyarı hiç görünmez:
        // tünel uyarı eşiğine inmeden kapanırdı.
        if (warnPercent != 0 && stopPercent != 0 && stopPercent >= warnPercent) {
            throw InvalidPowerSettings("Kapanma eşiği uyarı eşiğinin altında olmalı")
        }
        idleShutdownMinutes = idleMinutes
        batteryWarnPercent = warnPercent
        batteryStopPercent = stopPercent
    }

    fun toMap(): Map<String, Any?> = mapOf(
        KEY_IDLE to idleShutdownMinutes,
        KEY_WARN to batteryWarnPercent,
        KEY_STOP to batteryStopPercent,
        // Sınırlar native'den geliyor: ekran kuralın kopyasını tutmuyor.
        "idleChoices" to IDLE_CHOICES.toList(),
        "warnMin" to WARN_RANGE.first,
        "warnMax" to WARN_RANGE.last,
        "stopMin" to STOP_RANGE.first,
        "stopMax" to STOP_RANGE.last,
    )

    private companion object {
        /** `GroupSettings` ve `UsageStore` ile aynı dosya. */
        const val PREFS = "proxcell"

        const val KEY_IDLE = "idleShutdownMinutes"
        const val KEY_WARN = "batteryWarnPercent"
        const val KEY_STOP = "batteryStopPercent"

        /** 0 = kapalı. §7 "10-15 dakika" diyor; 30 uzun oturumlar için kullanıcı isteği. */
        val IDLE_CHOICES = intArrayOf(0, 10, 15, 30)
        val WARN_RANGE = 5..50
        val STOP_RANGE = 3..30

        const val DEFAULT_IDLE = 15
        const val DEFAULT_WARN = 20
        const val DEFAULT_STOP = 10
    }
}
