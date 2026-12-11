package com.nibbl4.proxcell.power

/**
 * Boşta otomatik kapanma — **§7'nin en etkili optimizasyon kalemi**
 * ("10-15 dakika trafiksizlikte grubu kapatmak, diğer bütün optimizasyonların
 * toplamından fazla kazandırır").
 *
 * **Saf karar, Android API'si yok.** Girdi üç sayı, çıktı bir karar; zamanı ve baytı
 * çağıran veriyor. Böylece eşik mantığı cihaz olmadan okunabilir ve `Context` tutmuyor.
 *
 * **"Boşta" = bayt, bağlantı değil.** Bağlantı sayısına bakan bir eşik hiç ateşlemezdi:
 * Aşama 3 / Adım 0'da trafik bittikten 60 saniye sonra **20 tünel hâlâ açıktı**
 * (tarayıcılar keep-alive'ı dakikalarca tutuyor). §7 de "trafiksizlik" diyor, "bağlantısız"
 * demiyor. Bağlı dizüstünün varlığı da veto etmiyor — uyuyan bir laptop gruba bağlı
 * kalıyor ve hiç bayt taşımıyor; §7'nin kapatmak istediği tam olarak bu hal.
 *
 * **Bu, tünel başına boşta zaman aşımından ayrı bir katman.**
 * `NioProxyServer.IDLE_TIMEOUT_MS` (5 dk) tek bir sessiz **tüneli** kapatıyor; bu ise
 * trafik hiç yoksa **erişim noktasını** kapatıyor. O sabite dokunulmuyor.
 *
 * **Kabul edilen davranış bedeli:** keep-alive'ı olmayan uzun bir SSH ya da IMAP oturumu
 * eşik kadar sessiz kalırsa tünelle birlikte düşüyor. Varsayılan 15 dakika ve ayar
 * sayfasındaki yardımcı satır bu yüzden var; kullanıcı 30'a çıkarabiliyor ya da
 * kapatabiliyor.
 */
class IdleShutdownWatcher {

    private var lastBytes = -1L

    /** Sessizliğin başladığı an (`elapsedRealtime`). */
    private var quietSince = 0L

    /** Uyarı bu sessizlik penceresinde verildi mi — bir kez veriliyor. */
    private var warned = false

    /** Son örnekte ölçülen sessizlik süresi; `[health]` satırının `quiet=` alanı. */
    var quietMs: Long = 0L
        private set

    /** Yeni oturum: sessizlik sayacı sıfırdan başlıyor. */
    fun reset(nowElapsed: Long) {
        lastBytes = -1L
        quietSince = nowElapsed
        warned = false
        quietMs = 0L
    }

    /**
     * Bir örnek al ve kararı ver.
     *
     * @param totalBytes oturumda taşınan toplam bayt (`ProxcellEngine.sessionBytes()`).
     *   Monoton artıyor ve proxy yenilenmesinde sıfırlanmıyor, yani yeni bir sayaç
     *   gerekmiyor.
     * @param nowElapsed `SystemClock.elapsedRealtime()`. **Duvar saati değil:** servisin
     *   tick'i `uptimeMillis` tabanlı `postDelayed` ile kuruluyor ve derin uykuda
     *   geciyor, yani "15 tick geçti = 15 dakika" yanlış. `elapsedRealtime` farkı ile
     *   eşik asla **erken** ateşlemiyor; gecikiyor, ve muhasebe doğru kalıyor.
     * @param thresholdMinutes kullanıcının seçtiği süre; **0 ise kapalı**.
     */
    fun sample(totalBytes: Long, nowElapsed: Long, thresholdMinutes: Int): IdleDecision {
        if (thresholdMinutes <= 0) {
            // Kapalı: sayacı da sıfırda tut, yoksa kullanıcı ayarı açtığı an birikmiş
            // bir sessizlikle karşılaşıp tünel anında kapanırdı.
            lastBytes = totalBytes
            quietSince = nowElapsed
            quietMs = 0L
            val hadWarned = warned
            warned = false
            return if (hadWarned) IdleDecision.Cleared else IdleDecision.None
        }

        // İlk örnek: taban al, karar verme.
        if (lastBytes < 0) {
            lastBytes = totalBytes
            quietSince = nowElapsed
            quietMs = 0L
            return IdleDecision.None
        }

        if (totalBytes != lastBytes) {
            lastBytes = totalBytes
            quietSince = nowElapsed
            quietMs = 0L
            // Trafik geri geldi: bekleyen uyarı artık yanlış bilgi, kaldırılması gerekiyor.
            // Bırakılsa "2 dakika içinde kapanacak" bildirimi kapanma iptal edildikten
            // sonra da asılı kalırdı — teşhisin tersi.
            val hadWarned = warned
            warned = false
            return if (hadWarned) IdleDecision.Cleared else IdleDecision.None
        }

        val threshold = thresholdMinutes * 60_000L
        quietMs = nowElapsed - quietSince
        if (quietMs >= threshold) return IdleDecision.Shutdown(thresholdMinutes)

        if (!warned && quietMs >= threshold - WARN_LEAD_MS) {
            warned = true
            return IdleDecision.Warn(WARN_LEAD_MS / 60_000)
        }
        return IdleDecision.None
    }

    /**
     * Kalıcı bildirime eklenecek satır — **yalnız kapanma yakınken**.
     *
     * [sample] `Warn`'ı bir kez döndürüyor (olay), bu ise o anki hali veriyor (durum):
     * bildirim her tikte yeniden çiziliyor ve satırın orada kalması gerekiyor. Durumdan
     * yeniden hesaplanıyor, ayrı bir bayrak tutulmuyor.
     */
    fun pendingNote(thresholdMinutes: Int): String? {
        if (thresholdMinutes <= 0) return null
        val threshold = thresholdMinutes * 60_000L
        if (quietMs < threshold - WARN_LEAD_MS) return null
        val leftMs = (threshold - quietMs).coerceAtLeast(0L)
        // Yukarı yuvarlanıyor: "0 dakika içinde kapanacak" bilgi değil.
        val leftMin = (leftMs + 59_999L) / 60_000L
        return "Trafik yok — $leftMin dakika içinde kapanacak"
    }

    private companion object {
        /**
         * Kapanmadan ne kadar önce uyarılıyor.
         *
         * **Sabit, orantılı değil.** 30 dakikanın %10'u 3 dakika olurdu; kazancı yok,
         * mantığı karmaşıklaştırırdı. İki dakika kullanıcının gerçek bir eylem yapmasına
         * yetiyor (dizüstünde bir sayfa açmak sayacı sıfırlıyor).
         *
         * Uyarı §7'nin "sessiz başarısızlığı önlemek" maddesi: eylemsiz kapanma, kullanıcı
         * açısından tünelin kendi kendine ölmesinden ayırt edilemez.
         */
        const val WARN_LEAD_MS = 2 * 60 * 1000L
    }
}

/** [IdleShutdownWatcher.sample] sonucu. */
sealed interface IdleDecision {

    /** Yapılacak bir şey yok. */
    data object None : IdleDecision

    /** Trafik geri geldi (ya da ayar kapandı): bekleyen uyarı kaldırılmalı. */
    data object Cleared : IdleDecision

    /** @param minutes kaç dakika sonra kapanacak. */
    data class Warn(val minutes: Long) : IdleDecision

    /** @param thresholdMinutes kullanıcının seçtiği süre — mesajda geçiyor. */
    data class Shutdown(val thresholdMinutes: Int) : IdleDecision
}
