package com.nibbl4.proxcell.power

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

/**
 * Pil eşikleri — §7'nin "%20'de uyarı, %10'da otomatik kapanma" maddesi.
 *
 * **Okuma `getIntProperty`, receiver değil.** `ACTION_BATTERY_CHANGED` yayını yüzde
 * değişmeden de düşüyor (voltaj, sıcaklık) — dakikada birkaç kez, her biri servisin
 * looper'ında bir callback. §7'nin "uyanan thread/çağrı sayısını artırmama" disiplinine
 * aykırı ve kazancı yok: bu yük altında pil yüzde başına ~4-5 dakika harcıyor, yani
 * servisin mevcut 60 saniyelik tick'i eşik kararı için fazlasıyla keskin. Yeni bir
 * uyanma kaynağı eklenmiyor.
 *
 * **"Şarjda askıya al" değil, "pil düşmüyorsa askıya al".** İki yanlıştan kaçınıyor:
 *
 * 1. Şarjdayken %10'da kapatmak **hatalı**: %8'deki telefon yarım saat sonra %30'da
 *    olacak. Üstelik §7'nin kendi sonucu *"şarjda kullanılacak bir uygulama"* —
 *    birincil kullanım senaryosunda ateş eden bir kural hatadır.
 * 2. Ama "takılı = güvende" de yanlış ve bu projede somut: telefon dizüstüne USB ile
 *    takılıyken 5G + AP modu yükü şarj akımını aşabiliyor, yani `isCharging == true`
 *    iken pil **düşüyor**. Saf "şarjdaysa askıya al" o halde kuralı tamamen kaldırır ve
 *    telefon sıfıra iner.
 *
 * Çözüm elimizdeki dakikalık örnek: son [WINDOW] örnek tutuluyor, `şarjda **ve** pencere
 * boyunca düşmemiş` ise kurallar askıda. Düşüyorsa normal işliyor ve mesaj bunu söylüyor.
 */
class BatteryPolicy(context: Context) {

    private val appContext = context.applicationContext

    private val manager =
        appContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager

    /** Son okunan yüzde; **-1 = okunamadı**. */
    var level: Int = UNKNOWN
        private set

    var charging: Boolean = false
        private set

    /** Kurallar askıda mı (şarjda ve pil düşmüyor) — `[health]` satırı bunu yazıyor. */
    var suspended: Boolean = false
        private set

    /**
     * Son [WINDOW] örnek. Trend kontrolünün tamamı bu: başı ile sonu karşılaştırılıyor.
     */
    private val samples = ArrayDeque<Int>()

    /** Uyarı verildi mi — histerezis için (bkz. [HYSTERESIS]). */
    private var warned = false

    fun reset() {
        samples.clear()
        warned = false
        suspended = false
    }

    /**
     * Pili okur ve kararı verir.
     *
     * @param warnPercent uyarı eşiği; **0 ise kapalı**.
     * @param stopPercent kapanma eşiği; **0 ise kapalı**.
     */
    fun sample(warnPercent: Int, stopPercent: Int): BatteryDecision {
        val read = readLevel()
        val plugged = readCharging()
        charging = plugged
        if (read == UNKNOWN) {
            // Seviye okunamıyorsa karar verilmiyor: tahminle tünel kapatmak,
            // çözmeye çalıştığımız sessiz başarısızlığın daha kötü hali olurdu.
            level = UNKNOWN
            suspended = false
            return BatteryDecision.None
        }
        level = read

        samples.addLast(read)
        while (samples.size > WINDOW) samples.removeFirst()

        // **Pencere dolmadan şarja şüphe duyulmuyor.** İlk taslak bunun tersini yapıyordu
        // (`samples.size < WINDOW` → "düşüyor" sayılıyordu) ve o, kaçınılmak istenen
        // hatanın zamanla sınırlı hali oluyordu: telefon %9'da şarja takılıyken ilk on
        // dakika boyunca kural ateşler, yani kullanıcının fişe taktığı cihazda tünel
        // kapanırdı. Kullanıcı fişe takmakla niyetini açıkça söylüyor; kuralı ancak
        // **düşüşün kanıtı** varken uygulamak doğru olan.
        val draining = samples.size >= WINDOW && read < samples.first()
        suspended = plugged && !draining
        if (suspended) {
            val hadWarned = warned
            warned = false
            return if (hadWarned) BatteryDecision.Cleared else BatteryDecision.None
        }

        if (stopPercent > 0 && read <= stopPercent) {
            return BatteryDecision.Shutdown(read, plugged)
        }

        if (warnPercent > 0 && read <= warnPercent) {
            if (warned) return BatteryDecision.None
            warned = true
            return BatteryDecision.Warn(read, plugged)
        }

        // Histerezis: uyarı ancak eşiğin belirgin üstüne çıkınca sıfırlanıyor. Tam
        // eşikte sıfırlamak %20 ↔ %21 salınımında bildirimi döverdi.
        if (warned && warnPercent > 0 && read >= warnPercent + HYSTERESIS) {
            warned = false
            return BatteryDecision.Cleared
        }
        return BatteryDecision.None
    }

    /**
     * Bildirime eklenecek satır — **yalnız eşik altındayken**.
     *
     * Normalde null dönüyor ve bildirim dar kalıyor; HTTP portu satırının mantığıyla
     * aynı (`NotificationFactory.readyLine`). Metni politika üretiyor çünkü eşiği ve
     * askıya alma kuralını bilen taraf burası.
     */
    fun note(warnPercent: Int): String? {
        if (level == UNKNOWN || warnPercent <= 0 || level > warnPercent) return null
        return when {
            suspended -> "Pil %$level — şarjda, kural askıda"
            charging -> "Pil %$level — şarjda ama düşüyor"
            else -> "Pil %$level"
        }
    }

    /** `[health]` satırının `batt=` alanı. */
    fun describe(): String {
        if (level == UNKNOWN) return "?"
        val suffix = when {
            suspended -> "/charging"
            charging -> "/charging-draining"
            else -> ""
        }
        return "$level$suffix"
    }

    private fun readLevel(): Int {
        val fromManager = manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if (fromManager != null && fromManager in 0..100) return fromManager
        // Yedek: yapışkan intent'i **receiver kaydetmeden** okumak — tek senkron çağrı,
        // callback yok, yani §7'nin uyanma disiplini bozulmuyor.
        val sticky = runCatching {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return UNKNOWN
        val raw = sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = sticky.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (raw < 0 || scale <= 0) return UNKNOWN
        return raw * 100 / scale
    }

    private fun readCharging(): Boolean {
        manager?.isCharging?.let { return it }
        val sticky = runCatching {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return false
        return sticky.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
    }

    private companion object {
        const val UNKNOWN = -1

        /**
         * Trend penceresi — örnek sayısı, yani dakika (tick 60 sn).
         *
         * On dakika: 5G + AP yükü altında pil yüzde başına ~4-5 dakika harcıyor, yani
         * pencere gerçek bir düşüşü yakalayacak kadar uzun ve kararı geciktirmeyecek
         * kadar kısa. **Pencerenin doğru boy olduğu ölçülmedi** — Adım 4'ün turu bunu
         * da gösterecek.
         */
        const val WINDOW = 10

        /** Uyarının yeniden kurulması için eşiğin kaç puan üstüne çıkılması gerekiyor. */
        const val HYSTERESIS = 3
    }
}

/** [BatteryPolicy.sample] sonucu. */
sealed interface BatteryDecision {

    data object None : BatteryDecision

    /** Eşiğin üstüne çıkıldı ya da kural askıya alındı: bekleyen uyarı kaldırılmalı. */
    data object Cleared : BatteryDecision

    data class Warn(val level: Int, val charging: Boolean) : BatteryDecision

    data class Shutdown(val level: Int, val charging: Boolean) : BatteryDecision
}
