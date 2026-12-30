package github.zerorooot.nap511.y115

/** Interpret the compact dictionary emitted by libtorrent for a received BEP 10 handshake. */
object MagnetMetadataNegotiation {
    enum class Offer { ADVERTISED, NOT_ADVERTISED, UNREADABLE }

    private val mappingKey = Regex("""['"]m['"]\s*:""")
    private val mapping = Regex("""['"]m['"]\s*:\s*\{([^{}]*)\}""")
    private val metadataKey = Regex("""['"]ut_metadata['"]\s*:""")
    private val metadataId = Regex("""['"]ut_metadata['"]\s*:\s*(-?\d+)\s*(?=,|$)""")

    fun read(message: String): Offer {
        val text = message.trim()
        if (!text.startsWith('{') || !text.endsWith('}')) return Offer.UNREADABLE
        val extensions = mapping.find(text)?.groupValues?.get(1)
            ?: return if (mappingKey.containsMatchIn(text)) Offer.UNREADABLE else Offer.NOT_ADVERTISED
        val id = metadataId.find(extensions)?.groupValues?.get(1)?.toIntOrNull()
            ?: return if (metadataKey.containsMatchIn(extensions)) Offer.UNREADABLE else Offer.NOT_ADVERTISED
        return when (id) {
            0 -> Offer.NOT_ADVERTISED
            in 1..255 -> Offer.ADVERTISED
            else -> Offer.UNREADABLE
        }
    }
}
