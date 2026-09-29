package com.nibbl4.proxcell.bridge

/**
 * Köprünün motordan beklediği tek şey.
 *
 * [ControlChannelHandler] bu arayüze karşı yazılır, arkasında kimin durduğunu
 * bilmez. Adım 2'de [FakeGroupController], Adım 3'te gerçek `P2pGroupManager`.
 * Durum bu arayüzden dönmez — [StateEventStreamer] üzerinden yukarı akar (§3).
 */
interface GroupController {

    /** Grubu kurmaya başla. Uzun sürer; sonuç durum akışından gelir. */
    fun start()

    /** Grubu kaldır. */
    fun stop()

    /** Flutter yeni açıldığında "şu an ne haldeyiz" sorusunun cevabı. */
    fun currentState(): Map<String, Any?>

    /** Activity ölürken çağrılır: receiver'lar, callback'ler, kanallar bırakılır. */
    fun dispose()
}
