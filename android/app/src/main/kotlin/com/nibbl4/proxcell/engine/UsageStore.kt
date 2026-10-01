package com.nibbl4.proxcell.engine

import android.content.Context
import android.util.Log

/**
 * Taşınan baytların **kalıcı** toplamı.
 *
 * `TrafficCounters` proxy nesnesine bağlı: `ensureProxy()` grup adresi değişince yeni
 * sunucu kuruyor ve sayaçlar sıfırlanıyor, uygulama öldürülünce de her şey gidiyor. Oysa
 * sorulan soru "bugüne kadar ne kadar veri yaktım" — yani değerin proxy'den, gruptan ve
 * süreçten uzun yaşaması gerekiyor.
 *
 * **Çalışma şekli.** Proxy sayaçları monoton artan; bu sınıf en son gördüğü değeri
 * ([baseUp]/[baseDown]) saklıyor ve yalnız **farkı** topluyor. Proxy değiştiğinde
 * [onProxyReplaced] taban sıfırlanıyor, yoksa fark negatife düşer ve toplam geri gider.
 *
 * **Diske yazma seyrek** ([COMMIT_INTERVAL_MS]): §7 bu uygulamanın öldürülebileceğini
 * varsayıyor, yani yalnız kapanışta yazmak kabul edilemez (ölümde oturum verisi kaybolur);
 * ama 2 saniyede bir `getState` çağrısında disk yazmak da gereksiz I/O. Ara değerler
 * RAM'de, dakikada bir commit ediliyor, durdurmada zorla.
 */
class UsageStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Volatile
    var totalUp: Long = prefs.getLong(KEY_UP, 0L)
        private set

    @Volatile
    var totalDown: Long = prefs.getLong(KEY_DOWN, 0L)
        private set

    /** Bu `start()`'tan beri taşınan — ekranda "bu oturum" satırı. */
    @Volatile
    var sessionUp: Long = 0L
        private set

    @Volatile
    var sessionDown: Long = 0L
        private set

    private var baseUp = 0L
    private var baseDown = 0L
    private var lastCommit = 0L
    private var dirty = false

    /** Başlat'a basıldı: oturum sayacı sıfırdan başlıyor, kalıcı toplam korunuyor. */
    fun startSession() {
        sessionUp = 0L
        sessionDown = 0L
        onProxyReplaced()
    }

    /** Yeni bir proxy nesnesi kuruldu: sayaçları sıfırdan sayıyor. */
    fun onProxyReplaced() {
        baseUp = 0L
        baseDown = 0L
    }

    /**
     * Proxy sayaçlarının o anki değeri. Farkı toplamlara ekler.
     *
     * `getState` yolundan (2 sn) ve proxy kapanmadan önce çağrılıyor; ikisi de aynı
     * thread'de değil, o yüzden `synchronized` — fark hesabı okuma+yazma.
     */
    @Synchronized
    fun observe(proxyUp: Long, proxyDown: Long) {
        val deltaUp = proxyUp - baseUp
        val deltaDown = proxyDown - baseDown
        if (deltaUp <= 0 && deltaDown <= 0) return
        baseUp = proxyUp
        baseDown = proxyDown
        if (deltaUp > 0) {
            totalUp += deltaUp
            sessionUp += deltaUp
        }
        if (deltaDown > 0) {
            totalDown += deltaDown
            sessionDown += deltaDown
        }
        dirty = true
        val now = System.currentTimeMillis()
        if (now - lastCommit >= COMMIT_INTERVAL_MS) commit(now)
    }

    /** Durdurmada ve `dispose`'da: biriken fark diske yazılır. */
    @Synchronized
    fun flush() {
        if (dirty) commit(System.currentTimeMillis())
    }

    @Synchronized
    fun reset() {
        totalUp = 0L
        totalDown = 0L
        sessionUp = 0L
        sessionDown = 0L
        onProxyReplaced()
        dirty = false
        lastCommit = System.currentTimeMillis()
        prefs.edit().putLong(KEY_UP, 0L).putLong(KEY_DOWN, 0L).apply()
        Log.i(TAG, "veri sayacı sıfırlandı")
    }

    private fun commit(now: Long) {
        lastCommit = now
        dirty = false
        prefs.edit().putLong(KEY_UP, totalUp).putLong(KEY_DOWN, totalDown).apply()
    }

    private companion object {
        const val PREFS = "proxcell"
        const val KEY_UP = "totalBytesUp"
        const val KEY_DOWN = "totalBytesDown"
        const val COMMIT_INTERVAL_MS = 60_000L
        const val TAG = "Proxcell"
    }
}
