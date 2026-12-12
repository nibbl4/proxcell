package com.nibbl4.proxcell.p2p

import android.content.Context
import java.security.SecureRandom

/** The name/passphrase entered by the user cannot be accepted. Its message is shown directly on screen. */
class InvalidGroupSettings(message: String) : IllegalArgumentException(message)

/**
 * The group's name and passphrase - **persistent**, in `SharedPreferences`.
 *
 * **Why on the native side.** ARCHITECTURE.md section 3 gives Flutter only the UI, and the group
 * is created by [P2pGroupManager]. When the engine moves into the foreground service in Stage 4
 * the group must be creatable without Flutter being opened at all (when the service is reborn
 * the user may not be on screen) - so the owner of the settings is Kotlin. Flutter only reads and writes.
 *
 * **Why the passphrase is no longer random.** Through Stages 1-3 every `start()` generated a new
 * passphrase. Good for security but with two costs: the user re-entered the passphrase on the
 * laptop at every start, and measurement scripts had to read the passphrase off the phone
 * screen (`dumpsys wifip2p` does not give it, returns `<empty>`). The passphrase is now
 * generated once and stored; the user changes it when they want.
 */
class GroupSettings(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * The user-owned tail of the SSID (`Proxcell`), not the prefix.
     *
     * The Wi-Fi Direct standard requires the SSID to begin with `DIRECT-xy` and Android validates
     * this in `setNetworkName`. Making the user type the full SSID would leave the door open to
     * producing a value that cannot be saved; [PREFIX] is fixed, the tail is free.
     */
    var groupName: String
        get() = prefs.getString(KEY_NAME, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_NAME
        private set(value) = prefs.edit().putString(KEY_NAME, value).apply()

    /**
     * The WPA2 passphrase. If absent on first read it is generated once and stored - there
     * should be no "no passphrase" state: the group could not be created then.
     */
    var passphrase: String
        get() {
            prefs.getString(KEY_PASS, null)?.takeIf { it.length >= MIN_PASS }?.let { return it }
            val generated = generatePassphrase()
            prefs.edit().putString(KEY_PASS, generated).apply()
            return generated
        }
        private set(value) = prefs.edit().putString(KEY_PASS, value).apply()

    /** The band the next group is created on. */
    var band: WifiBand
        get() = WifiBand.parse(prefs.getString(KEY_BAND, null))
        private set(value) = prefs.edit().putString(KEY_BAND, value.key).apply()

    /** The full value `P2pGroupManager` gives to `setNetworkName`. */
    val networkName: String get() = PREFIX + groupName

    /**
     * Validates and saves. Validation is **here**, not in Dart: `WifiP2pConfig` enforces the
     * rules, so this side is the source of truth.
     *
     * @throws InvalidGroupSettings with a message to be shown to the user.
     */
    fun update(name: String, pass: String, bandKey: String? = null) {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) throw InvalidGroupSettings("The network name cannot be empty")
        if (trimmedName.length > MAX_NAME) {
            throw InvalidGroupSettings("The network name can be at most $MAX_NAME characters")
        }
        // The SSID must fit the 32-byte limit; non-ASCII characters silently exceed that limit
        // and on some clients the network name looks corrupted.
        if (!trimmedName.all { it.isLetterOrDigit() || it == '-' || it == '_' }) {
            throw InvalidGroupSettings("The network name may contain only letters, digits, - and _")
        }
        if (pass.length < MIN_PASS || pass.length > MAX_PASS) {
            throw InvalidGroupSettings("The passphrase must be $MIN_PASS-$MAX_PASS characters")
        }
        // A WPA2-PSK passphrase has to be printable ASCII.
        if (pass.any { it.code < 32 || it.code > 126 }) {
            throw InvalidGroupSettings("The passphrase may contain only printable ASCII characters")
        }
        groupName = trimmedName
        passphrase = pass
        if (bandKey != null) band = WifiBand.parse(bandKey)
    }

    fun toMap(): Map<String, Any?> = mapOf(
        KEY_NAME to groupName,
        KEY_PASS to passphrase,
        KEY_BAND to band.key,
        "prefix" to PREFIX,
        "maxNameLength" to MAX_NAME,
        "minPassphraseLength" to MIN_PASS,
    )

    private companion object {
        const val PREFS = "proxcell"
        const val KEY_NAME = "groupName"
        const val KEY_PASS = "passphrase"
        const val KEY_BAND = "band"

        /**
         * `DIRECT-` is the standard's requirement; `px-` is Proxcell's signature and this SSID
         * has been used in measurements since Stage 1 (`macnet.conf`, the
         * `removepreferredwirelessnetwork` call in the scripts).
         */
        const val PREFIX = "DIRECT-px-"
        const val DEFAULT_NAME = "Proxcell"

        /** `PREFIX` is 10 characters; it leaves comfortable room under the 32-byte SSID limit. */
        const val MAX_NAME = 20
        const val MIN_PASS = 8
        const val MAX_PASS = 63

        /** Easily confused characters (0/O, 1/l/I) were dropped - the passphrase is typed by hand. */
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
