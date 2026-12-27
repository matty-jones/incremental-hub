package com.example.hub.games

/**
 * Header rules from Ethereal Farm `decState`. The body stays opaque. Hub does
 * not implement the game's LZ77 codec.
 *
 * A current save is `EF`, four version characters, one ticks-code character,
 * the compressed body, and a 16-character checksum. When the first version
 * character is `A` or `B`, the game still uses the older three-character
 * version and the ticks code moves one character left.
 *
 * Structural recognition accepts any header above [MIN_EXCLUSIVE_VERSION].
 * [LAST_OBSERVED_VERSION] is diagnostic. A newer version is still a native
 * save; Hub does not claim that an older game build can load it.
 */
internal object EtherealFarmSave {
    const val PREFIX = "ef_state"
    const val TITLE_PREFIX = "Ethereal Farm"
    const val LAST_OBSERVED_VERSION = 525445
    const val MIN_EXCLUSIVE_VERSION = 4096 + 7
    const val PRIMARY = "ef_state"
    const val UNDO = "ef_state_undo"
    const val SUCCESS = "ef_state_success"
    const val PREV_VERSION = "ef_state_prev_version"
    const val RECOVER = "ef_state_recover"
    const val DAILY1 = "ef_state_daily1"
    const val DAILY2 = "ef_state_daily2"

    val BACKUPS: List<String> = listOf(UNDO, SUCCESS, PREV_VERSION, RECOVER, DAILY1, DAILY2)

    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private const val MIN_LENGTH = 22
    private const val MAX_LENGTH = 10_000_000

    data class Header(
        val version: Int,
        val ticksCode: Int,
    ) {
        val newerThanObserved: Boolean
            get() = version > LAST_OBSERVED_VERSION
    }

    fun acceptable(payload: String): Boolean = header(payload) != null

    fun header(payload: String): Header? {
        if (payload.length < MIN_LENGTH || payload.length > MAX_LENGTH) return null
        if (payload.length < 6 || payload[0] != 'E' || payload[1] != 'F') return null
        for (char in payload) {
            if (ALPHABET.indexOf(char) < 0) return null
        }
        val first = digit(payload[2])
        val second = digit(payload[3])
        val third = digit(payload[4])
        val fourth = digit(payload[5])
        val legacy = first < 2
        val version = if (legacy) {
            first * 4096 + second * 64 + third
        } else {
            first * 262144 + second * 4096 + third * 64 + fourth
        }
        if (version <= MIN_EXCLUSIVE_VERSION) return null
        val ticksIndex = if (legacy) 5 else 6
        if (payload.length <= ticksIndex) return null
        return Header(version, digit(payload[ticksIndex]))
    }

    fun fresh(payload: String): Boolean = header(payload)?.ticksCode == 0

    fun titleLooksLikeGame(title: String?): Boolean {
        val text = title?.trim().orEmpty()
        return text.startsWith(TITLE_PREFIX) || text.startsWith("Beta $TITLE_PREFIX")
    }

    private fun digit(char: Char): Int = ALPHABET.indexOf(char)
}
