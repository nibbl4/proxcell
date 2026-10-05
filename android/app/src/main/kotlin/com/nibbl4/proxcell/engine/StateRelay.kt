package com.nibbl4.proxcell.engine

import java.util.concurrent.CopyOnWriteArrayList

/**
 * Motorun tek sink'i, birden çok dinleyici.
 *
 * **Niçin var (Aşama 4 / Adım 0).** [ProxcellEngine] tek bir `(Map) -> Unit` sink'e
 * yazıyor ve Aşama 3'e kadar o sink Activity'nin `StateEventStreamer`'ıydı. Motor artık
 * Activity'den uzun yaşıyor, yani durumu iki yerin birden dinlemesi gerekiyor:
 *
 * | Dinleyici | Ömrü |
 * | --- | --- |
 * | Servis — bildirim metni | Servis ayakta olduğu sürece |
 * | `StateEventStreamer` — Flutter ekranı | Activity ayakta olduğu sürece |
 *
 * **Son durumu tutuyor ve yeni dinleyiciye anında basıyor.** Activity yeniden kurulduğunda
 * (arka plandan dönüş, hot restart) dinleyici sıfırdan başlar; son durum saklanmazsa ekran
 * grup ayaktayken "kapalı" gösterir. `StateEventStreamer` aynı sorunu kendi katmanında
 * zaten çözüyordu — aynı kural bir katman aşağıda da gerekiyor, çünkü artık motor
 * Activity'den önce ayağa kalkıyor.
 *
 * `io.flutter`'dan hiçbir şey import etmiyor: ARCHITECTURE.md §8'in `engine/` ve `net/`
 * paketleri için koyduğu kural.
 */
class StateRelay {

    /**
     * `CopyOnWriteArrayList`: yayın her thread'den geliyor (selector, ConnectivityService,
     * ana looper), abonelik değişimi ise Activity/servis yaşam döngüsünden. İki listeden
     * biri okunurken diğeri değişebilir; kilit almaya değmeyecek kadar küçük bir liste.
     */
    private val listeners = CopyOnWriteArrayList<StateListener>()

    /** En son yayınlanan durum; yeni dinleyicinin başlangıç değeri. */
    @Volatile
    var last: Map<String, Any?>? = null
        private set

    /**
     * Dinleyici ekler ve **son durumu hemen** ona basar.
     *
     * **Tuzak:** [remove] eşitlik üzerinden çalışıyor ve `nesne::metot` her yazıldığında
     * yeni bir referans üretiyor. Çağıran, verdiği referansı bir alanda tutmalı — satır
     * içinde yazılırsa abonelik hiç düşmez ve ölü bir Activity'ye durum basılmaya devam
     * eder.
     */
    fun add(listener: StateListener) {
        listeners += listener
        last?.let(listener)
    }

    fun remove(listener: StateListener) {
        listeners -= listener
    }

    /** Motorun sink'i. Her thread'den çağrılabilir. */
    fun emit(state: Map<String, Any?>) {
        last = state
        // Bir dinleyicinin patlaması diğerini sessizce susturmasın: durum akışı bu
        // uygulamanın tek teşhis yüzeyi (§7).
        listeners.forEach { runCatching { it(state) } }
    }
}

/** Okunabilirlik için: imza üç yerde birden geçiyor (relay, servis, Activity). */
typealias StateListener = (Map<String, Any?>) -> Unit
