package com.nibbl4.proxcell.engine

import android.content.Context

/**
 * Names the user gave to client devices in the Devices tab, keyed by IP.
 *
 * The phone cannot learn a laptop's name: the P2P layer gives MAC addresses (section 4.3) and
 * there is no DNS in the group to ask. The group's DHCP tends to hand the same laptop the same
 * address, so a name typed once is usually right next time; when it is not, renaming is one tap.
 */
class ClientNames(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun nameOf(ip: String): String? = prefs.getString(ip, null)

    /** A blank name removes the entry. */
    fun rename(ip: String, name: String) {
        val trimmed = name.trim().take(MAX_LENGTH)
        prefs.edit().apply {
            if (trimmed.isEmpty()) remove(ip) else putString(ip, trimmed)
        }.apply()
    }

    private companion object {
        const val PREFS = "proxcell_client_names"
        const val MAX_LENGTH = 40
    }
}
