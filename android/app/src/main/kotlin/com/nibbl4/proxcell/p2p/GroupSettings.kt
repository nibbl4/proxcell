package com.nibbl4.proxcell.p2p

import android.content.Context
import java.security.SecureRandom

/** Kullanıcının girdiği ad/parola kabul edilemez. Mesajı doğrudan ekranda gösteriliyor. */
class InvalidGroupSettings(message: String) : IllegalArgumentException(message)

/**
 * Grubun adı ve parolası — **kalıcı**, `SharedPreferences`'ta.
 *
 * **Neden native tarafta.** ARCHITECTURE.md §3 Flutter'a yalnız arayüzü veriyor ve grubu kuran
 * [P2pGroupManager]. Aşama 4'te motor ön plan servisine taşınınca grup, Flutter hiç
 * açılmadan da kurulabilmeli (servis yeniden doğduğunda kullanıcı ekranda olmayabilir) —
 * ayarların sahibi o yüzden Kotlin. Flutter yalnızca okuyup yazıyor.
 *
 * **Parola neden artık rastgele değil.** Aşama 1-3 boyunca her `start()` yeni parola
 * üretiyordu. Güvenlik açısından iyi ama iki maliyeti vardı: kullanıcı her başlatmada
 * parolayı dizüstüne yeniden giriyordu ve ölçüm betikleri parolayı telefon ekranından
 * okumak zorundaydı (`dumpsys wifip2p` vermiyor, `<empty>` dönüyor). Artık parola bir kez
 * üretilip saklanıyor; kullanıcı istediğinde değiştiriyor.
 */
class GroupSettings(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * SSID'nin kullanıcıya ait kuyruğu (`Proxcell`), öneki değil.
     *
     * Wi-Fi Direct standardı SSID'nin `DIRECT-xy` ile başlamasını şart koşuyor ve Android
     * `setNetworkName`'de bunu doğruluyor. Kullanıcıya tam SSID yazdırmak, kaydedilemeyen
     * bir değer üretmesine açık kapı bırakırdı; [PREFIX] sabit, kuyruk serbest.
     */
    var groupName: String
        get() = prefs.getString(KEY_NAME, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_NAME
        private set(value) = prefs.edit().putString(KEY_NAME, value).apply()

    /**
     * WPA2 parolası. İlk okuyuşta yoksa bir kez üretilip saklanıyor — "parola yok" diye
     * bir hal olmasın: grup o zaman kurulamazdı.
     */
    var passphrase: String
        get() {
            prefs.getString(KEY_PASS, null)?.takeIf { it.length >= MIN_PASS }?.let { return it }
            val generated = generatePassphrase()
            prefs.edit().putString(KEY_PASS, generated).apply()
            return generated
        }
        private set(value) = prefs.edit().putString(KEY_PASS, value).apply()

    /** `P2pGroupManager`'ın `setNetworkName`'e verdiği tam değer. */
    val networkName: String get() = PREFIX + groupName

    /**
     * Doğrular ve kaydeder. Doğrulama **burada**, Dart'ta değil: kuralları dayatan
     * `WifiP2pConfig`, yani bilginin kaynağı bu taraf.
     *
     * @throws InvalidGroupSettings mesajı kullanıcıya gösterilmek üzere.
     */
    fun update(name: String, pass: String) {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) throw InvalidGroupSettings("Ağ adı boş olamaz")
        if (trimmedName.length > MAX_NAME) {
            throw InvalidGroupSettings("Ağ adı en çok $MAX_NAME karakter olabilir")
        }
        // SSID 32 bayt sınırına girmeli; ASCII dışı karakter o sınırı sessizce aşırıyor
        // ve bazı istemcilerde ağ adı bozuk görünüyor.
        if (!trimmedName.all { it.isLetterOrDigit() || it == '-' || it == '_' }) {
            throw InvalidGroupSettings("Ağ adında yalnız harf, rakam, - ve _ olabilir")
        }
        if (pass.length < MIN_PASS || pass.length > MAX_PASS) {
            throw InvalidGroupSettings("Parola $MIN_PASS-$MAX_PASS karakter olmalı")
        }
        // WPA2-PSK parolası yazdırılabilir ASCII olmak zorunda.
        if (pass.any { it.code < 32 || it.code > 126 }) {
            throw InvalidGroupSettings("Parolada yalnız yazdırılabilir ASCII karakter olabilir")
        }
        groupName = trimmedName
        passphrase = pass
    }

    fun toMap(): Map<String, Any?> = mapOf(
        KEY_NAME to groupName,
        KEY_PASS to passphrase,
        "prefix" to PREFIX,
        "maxNameLength" to MAX_NAME,
        "minPassphraseLength" to MIN_PASS,
    )

    private companion object {
        const val PREFS = "proxcell"
        const val KEY_NAME = "groupName"
        const val KEY_PASS = "passphrase"

        /**
         * `DIRECT-` standardın şartı; `px-` Proxcell'in imzası ve Aşama 1'den beri
         * ölçümlerde bu SSID kullanılıyor (`macnet.conf`, betiklerdeki
         * `removepreferredwirelessnetwork` çağrısı).
         */
        const val PREFIX = "DIRECT-px-"
        const val DEFAULT_NAME = "Proxcell"

        /** `PREFIX` 10 karakter; 32 baytlık SSID sınırına rahat pay bırakıyor. */
        const val MAX_NAME = 20
        const val MIN_PASS = 8
        const val MAX_PASS = 63

        /** Karıştırılması kolay karakterler (0/O, 1/l/I) elendi — parola elle giriliyor. */
        const val ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789"
        const val PASSPHRASE_LENGTH = 12

        fun generatePassphrase(): String {
            val random = SecureRandom()
            return buildString(PASSPHRASE_LENGTH) {
                repeat(PASSPHRASE_LENGTH) { append(ALPHABET[random.nextInt(ALPHABET.length)]) }
            }
        }
    }
}
