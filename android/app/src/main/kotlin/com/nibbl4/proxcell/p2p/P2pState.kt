package com.nibbl4.proxcell.p2p

import com.nibbl4.proxcell.bridge.Channels

/**
 * Motorun durumu. Köprüye [toMap] ile serileşir; anahtarlar [Channels.StateKey].
 */
sealed interface P2pState {

    fun toMap(): Map<String, Any?>

    /** Grup yok. Başlangıç hali ve `stop()` sonrası. */
    data object Idle : P2pState {
        override fun toMap(): Map<String, Any?> = mapOf(
            Channels.StateKey.STATUS to Channels.Status.IDLE,
            Channels.StateKey.DEVICE_COUNT to 0,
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
