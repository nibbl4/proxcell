package com.nibbl4.proxcell.bridge

/**
 * Köprünün motordan beklediği tek şey.
 *
 * [ControlChannelHandler] bu arayüze karşı yazılır, arkasında kimin durduğunu
 * bilmez: Aşama 1'de sahte bir denetleyici, Aşama 2-3'te doğrudan `ProxcellEngine`,
 * Aşama 4'ten beri `ProxyServiceClient` (komut servise, sorgu motora).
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

    /** Boşta kapanma süresi, pil eşikleri ve ekranın ihtiyaç duyduğu sınırlar. */
    fun powerSettings(): Map<String, Any?>

    /**
     * Güç ayarlarını kaydeder. [saveSettings]'in aksine **grubu yeniden kurmuyor**:
     * eşikler bir sonraki servis tikinde okunuyor, bağlı dizüstü düşmüyor.
     *
     * @throws IllegalArgumentException doğrulama hatasında; mesajı ekranda gösteriliyor.
     */
    fun savePowerSettings(idleMinutes: Int, warnPercent: Int, stopPercent: Int)

    /** Kalıcı veri sayacını sıfırlar. */
    fun resetUsage()

    /**
     * Activity ölürken çağrılır.
     *
     * **Aşama 4 / Adım 0'dan beri motoru yıkmıyor.** Motorun ömrü ön plan servisine ait;
     * Activity'nin ölmesi grubu, dinleyiciyi ve açık tünelleri etkilemiyor. Uygulama
     * ekranda değilken proxy'nin hizmet vermeye devam etmesinin sebebi bu.
     */
    fun dispose()
}
