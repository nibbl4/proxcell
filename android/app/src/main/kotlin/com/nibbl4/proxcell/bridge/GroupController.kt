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

    /** Kayıtlı ağ adı, parola ve ekranın doğrulama için ihtiyaç duyduğu sınırlar. */
    fun settings(): Map<String, Any?>

    /**
     * Ayarları kaydeder. Grup ayaktaysa yeni ad/parolayla **yeniden kurulur** — bağlı
     * dizüstü düşer, ekran bunu önceden yazıyor.
     *
     * @throws IllegalArgumentException doğrulama hatasında; mesajı ekranda gösteriliyor.
     */
    fun saveSettings(groupName: String, passphrase: String)

    /** Kalıcı veri sayacını sıfırlar. */
    fun resetUsage()

    /** Activity ölürken çağrılır: receiver'lar, callback'ler, kanallar bırakılır. */
    fun dispose()
}
