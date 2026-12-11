package com.nibbl4.proxcell.p2p

import com.nibbl4.proxcell.bridge.Channels

/**
 * Tünelin niçin kapandığı — [P2pState.Idle]'ın taşıdığı açıklama.
 *
 * **Niçin `Failed` değil (Aşama 4 / Adım 3'ün en kritik kararı).** Boşta kapanma ve pil
 * eşiği bir **hata değil**, başarılı bir politika uygulaması: §7 boşta otomatik kapanmayı
 * "diğer bütün optimizasyonların toplamından fazla kazandıran" kalem diye yazıyor. Ekran
 * `Failed`'i kırmızı "Hata" olarak çiziyor ve [Channels.ErrorCode]'un sözleşmesi "her kod
 * ekranda bir çözüm düğmesi üstlenir" — çözümü olmayan bir kodu o listeye sokmak kuralı
 * çürütürdü.
 *
 * `Idle` ise yalan söylemiyor: kapanmadan sonra gerçekten grup yok. Eklenen tek şey
 * "niçin yok". Ekrandaki etiket "Kapalı" kalıyor, değişen yalnız altındaki cümle —
 * Dart tarafındaki tükenmiş `status` switch'lerine hiç dokunulmuyor.
 *
 * @param reason kullanıcıya gösterilecek insan cümlesi.
 * @param code [Channels.CloseCode] değerlerinden biri; makine okunur kimlik.
 */
data class ShutdownNotice(val reason: String, val code: String)

/**
 * Motorun durumu. Köprüye [toMap] ile serileşir; anahtarlar [Channels.StateKey].
 */
sealed interface P2pState {

    fun toMap(): Map<String, Any?>

    /**
     * Grup yok. Başlangıç hali ve `stop()` sonrası.
     *
     * [notice] yalnız otomatik kapanmalarda dolu (boşta, pil). Kullanıcının bastığı
     * Durdur'da null: niçin kapandığını kendisi biliyor, cümle fazlalık olurdu.
     *
     * **Anahtarlar her yayında yazılıyor, `notice` null olsa bile.** Harita yama değil
     * tam durum: `CLOSE_REASON` atlanırsa bir önceki kapanmanın cümlesi Dart tarafında
     * ayakta kalır ve kullanıcı Başlat'a bastıktan sonra bile "boşta kapandı" okur.
     */
    data class Idle(val notice: ShutdownNotice? = null) : P2pState {
        override fun toMap(): Map<String, Any?> = mapOf(
            Channels.StateKey.STATUS to Channels.Status.IDLE,
            Channels.StateKey.DEVICE_COUNT to 0,
            Channels.StateKey.CLOSE_REASON to notice?.reason,
            Channels.StateKey.CLOSE_CODE to notice?.code,
        )
    }

    /** `createGroup` çağrıldı, sonuç bekleniyor. Saniyeler sürebilir. */
    data object Starting : P2pState {
        override fun toMap(): Map<String, Any?> = mapOf(
            Channels.StateKey.STATUS to Channels.Status.STARTING,
            Channels.StateKey.DEVICE_COUNT to 0,
        )
    }

    /**
     * Grup ayakta.
     *
     * [ownerAddress] null olabilir: grup kurulduktan sonra bağlantı bilgisi
     * birkaç yüz ms gecikebiliyor. Aşama 2'de proxy'nin bind edeceği adres bu —
     * null'ken bind edilmemeli.
     */
    data class Active(
        val ssid: String,
        val passphrase: String,
        val ownerAddress: String?,
        val deviceCount: Int,
        val band: String,
    ) : P2pState {
        override fun toMap(): Map<String, Any?> = mapOf(
            Channels.StateKey.STATUS to Channels.Status.ACTIVE,
            Channels.StateKey.SSID to ssid,
            Channels.StateKey.PASSPHRASE to passphrase,
            Channels.StateKey.OWNER_ADDRESS to ownerAddress,
            Channels.StateKey.DEVICE_COUNT to deviceCount,
            Channels.StateKey.BAND to band,
        )
    }

    /**
     * @param reason kullanıcıya gösterilecek **insan cümlesi**. Ham sebep (`BUSY` gibi)
     *   cümlenin içinde parantezle duruyor: teşhisi atmadan okunur olmak gerekiyor.
     * @param code ekranın çözüm düğmesi seçmesi için [Channels.ErrorCode]. Metni
     *   ayrıştırmak kırılgan olurdu.
     */
    data class Failed(
        val reason: String,
        val code: String = Channels.ErrorCode.UNKNOWN,
    ) : P2pState {
        override fun toMap(): Map<String, Any?> = mapOf(
            Channels.StateKey.STATUS to Channels.Status.FAILED,
            Channels.StateKey.DEVICE_COUNT to 0,
            Channels.StateKey.ERROR to reason,
            Channels.StateKey.ERROR_CODE to code,
        )
    }
}
