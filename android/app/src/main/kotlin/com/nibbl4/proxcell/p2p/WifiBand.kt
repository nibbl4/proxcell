package com.nibbl4.proxcell.p2p

/**
 * The band the user asks the group to use. [key] is what is stored and crosses the bridge.
 *
 * 5 GHz stays the default (ARCHITECTURE.md section 7: less energy per byte). 2.4 GHz is there for
 * clients that cannot see a 5 GHz network at all.
 */
enum class WifiBand(val key: String) {
    AUTO("auto"),
    GHZ_5("5"),
    GHZ_2("2.4");

    companion object {
        fun parse(key: String?): WifiBand = entries.firstOrNull { it.key == key } ?: GHZ_5

        /** What the group really runs on, from its frequency - not what was asked for. */
        fun label(frequencyMhz: Int): String? = when (frequencyMhz) {
            in 2412..2472 -> "2.4 GHz · ch ${(frequencyMhz - 2407) / 5}"
            2484 -> "2.4 GHz · ch 14"
            in 5160..5885 -> "5 GHz · ch ${(frequencyMhz - 5000) / 5}"
            else -> if (frequencyMhz > 0) "$frequencyMhz MHz" else null
        }
    }
}
