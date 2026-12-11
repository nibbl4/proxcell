package com.nibbl4.proxcell.net

import java.net.InetAddress
import java.nio.ByteBuffer

/**
 * İstemcinin bağlanmak istediği hedef.
 *
 * [host] ve [literal]'den tam olarak biri dolu: ad geldiyse [host] (çözümleme hücresel
 * ağa mühürlü resolver'ın işi — [CellularBinder.resolve]), IP literal geldiyse [literal]
 * (ham baytlardan ya da sayısal metinden kuruldu, DNS'e hiç gidilmedi).
 *
 * Aşama 3 / Adım 3'e kadar adı `Socks5Target`'tı; artık iki protokol birden üretiyor.
 */
data class ProxyTarget(
    val host: String?,
    val literal: InetAddress?,
    val port: Int,
) {
    val label: String get() = "${host ?: literal?.hostAddress}:$port"
}

/**
 * Sunucunun **iç hata dili** — RFC 1928'in REP kodları.
 *
 * `NioProxyServer` hatayı bu kodlarla konuşuyor (`rejectUpstream` istisnaları bunlara
 * eşliyor) ve tel biçimini hiç bilmiyor: her el sıkışma kodu kendi diline çeviriyor —
 * SOCKS5'te 10 baytlık cevap, HTTP'de durum satırı. Kodların SOCKS'tan gelmesi tarihsel,
 * ama vokabüler olarak yeterli: "ağ yok", "host'a ulaşılamadı", "reddedildi", "komut
 * desteklenmiyor" ikisinde de aynı şeyi anlatıyor.
 */
object Rep {
    const val SUCCESS = 0x00
    const val GENERAL_FAILURE = 0x01
    const val NETWORK_UNREACHABLE = 0x03
    const val HOST_UNREACHABLE = 0x04
    const val CONNECTION_REFUSED = 0x05
    const val COMMAND_NOT_SUPPORTED = 0x07
    const val ADDRESS_NOT_SUPPORTED = 0x08

    /** Gerçek bir REP değil: "cevap yazma, sessizce kapat". */
    const val SILENT = -1
}

/**
 * Bir istemci el sıkışmasının sözleşmesi — **bloklamadan, soket görmeden.**
 *
 * Tek girdisi bir [ByteBuffer], tek çıktısı bir [Step]. Soket açmaz, [CellularBinder]'ı
 * tanımaz, röle bilmez. Selector döngüsünde bloklamak yasak: tek thread bütün bağlantılara
 * hizmet veriyor, bir istemcinin yarım gönderdiği selam hepsini kitlerdi — eksik bayt
 * gelince [Step.NeedMore] dönülüp tampon olduğu gibi bırakılıyor.
 *
 * İki uygulaması var ve `NioProxyServer` ikisini de aynı şekilde sürüyor:
 * [Socks5Handshake] (port 1080) ve [HttpProxyHandshake] (port 8080).
 *
 * Çağrı sözleşmesi: [feed]'e verilen tampon **drain modunda** (flip'lenmiş) olmalı.
 * Ayrıştırıcı tükettiği kadarını ilerletir; yetmeyen bir mesajda `position`'ı mesajın
 * başına geri alır, yani çağıran tamponu `compact()` ile doldurmaya devam edebilir.
 */
interface ProxyHandshake {

    /** [feed]'in tek turda verdiği sonuç. */
    sealed interface Step {
        /** Mesaj yarım geldi; tampon dokunulmadı. Daha fazla bayt oku, tekrar çağır. */
        data object NeedMore : Step

        /**
         * İstemciye yazılacak ara cevap. Yazıldıktan sonra [feed] yine çağrılmalı:
         * istemci birden fazla mesajı aynı TCP segmentinde gönderebiliyor (SOCKS5'te
         * selam + istek; curl tam bunu yapıyor).
         */
        class Write(val bytes: ByteArray) : Step

        /** El sıkışma tamam; sırada upstream var. */
        class Ready(val target: ProxyTarget) : Step

        /**
         * Reddedildi.
         *
         * @param rep istemciye yazılacak [Rep] kodu; [Rep.SILENT] ise cevap yazılmaz.
         * @param preface REP'ten önce yazılacak ham bayt (SOCKS5'te yöntem reddi `05 FF`).
         */
        class Reject(val rep: Int, val message: String, val preface: ByteArray? = null) : Step

        /**
         * İstek proxy'nin kendisine: hazır cevabı yaz ve kapat. Upstream açılmıyor.
         * Yalnız HTTP portunda, [SetupPages]'in iki yolu için.
         */
        class Serve(val bytes: ByteArray, val message: String) : Step
    }

    /**
     * El sıkışma tamponunun boyutu — protokole göre değişiyor.
     *
     * SOCKS5'in en büyük mesajı 262 bayt, HTTP'nin başlık bloğu kilobaytlar sürebiliyor.
     * `NioProxyServer` tamponu bu değerle ayırıyor, yani tavan dolu bir SOCKS bağlantısı
     * HTTP'nin tamponunu ödemiyor.
     */
    val bufferSize: Int

    /**
     * İstemciye yazılacak **kontrol** baytlarının tamponu (ara cevap + ret).
     *
     * **Cihazda öğrenildi (Adım 3a).** Bu değer SOCKS5'in en kötü haline göre 16 bayta
     * sabitlenmişti (yöntem cevabı 2 + REP 10). HTTP'nin ret cevabı durum satırı +
     * başlık + gövde, yani yüzlerce bayt: ilk düz HTTP isteği `BufferOverflowException`
     * ile **bütün süreci** öldürdü. Boyut artık protokolün kendi bildiği bir şey.
     */
    val controlBufferSize: Int

    /** Reddedilmeyen ama kayda değer bir tuhaflık varsa burada. */
    val lastWarning: String? get() = null

    /** Tampondaki baytları tüketir. Her mesaj ya tamamen okunur ya da hiç. */
    fun feed(buffer: ByteBuffer): Step

    /** [Rep] kodunu protokolün tel biçimine çevirir. */
    fun reply(rep: Int): ByteArray

    /**
     * Tünel kurulduğunda **istemciye** yazılacak cevap.
     *
     * SOCKS5'te `REP 0x00`, HTTP CONNECT'te `200 Connection Established`. Düz HTTP'de
     * **boş**: cevabı biz değil, hedef sunucu yazıyor.
     */
    fun replySuccess(): ByteArray

    /**
     * Tünel kurulduğunda **upstream'e**, istemciden artan baytlardan önce yazılacak veri.
     *
     * Yalnız düz HTTP'de dolu: absolute-form istek satırı origin-form'a çevrilip
     * başlıklar yeniden yazılıyor ve sonuç buradan çıkıyor. SOCKS5 ve CONNECT'te boş —
     * ikisi de kör röle.
     */
    fun upstreamPrefix(): ByteArray = EMPTY

    companion object {
        val EMPTY = ByteArray(0)
    }
}
