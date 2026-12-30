package github.zerorooot.nap511.y115

/** Tracks received wire messages. Libtorrent still owns assembly and info-hash validation. */
class MagnetMetadataBlocks {
    private var advertisedBytes: Int? = null
    var conflictingSize = false
        private set
    private val received = sortedSetOf<Int>()
    private val duplicate = sortedSetOf<Int>()
    private val rejected = sortedSetOf<Int>()
    var duplicateCount = 0
        private set

    fun advertise(message: String) {
        val size = metadataSize.find(message)?.groupValues?.get(1)?.toIntOrNull() ?: return
        if (size !in 1..MAX_BYTES) return
        val previous = advertisedBytes
        if (previous == null) advertisedBytes = size
        else if (previous != size) conflictingSize = true
    }

    fun receive(piece: Int) {
        if (piece !in 0 until MAX_BLOCKS) return
        if (!received.add(piece)) {
            duplicate.add(piece)
            duplicateCount++
        }
    }

    fun reject(piece: Int) {
        if (piece in 0 until MAX_BLOCKS) rejected.add(piece)
    }

    val totalBlocks: Int?
        get() = advertisedBytes?.takeUnless { conflictingSize }?.let { (it + BLOCK_BYTES - 1) / BLOCK_BYTES }
    val receivedCount: Int get() = received.size
    val receivedRanges: List<IntRange> get() = ranges(received)
    val duplicateRanges: List<IntRange> get() = ranges(duplicate)
    val rejectedRanges: List<IntRange> get() = ranges(rejected)
    val missingRanges: List<IntRange>?
        get() = totalBlocks?.let { total -> ranges((0 until total).filterNot(received::contains)) }

    private fun ranges(blocks: Iterable<Int>): List<IntRange> = buildList {
        for (index in blocks) {
            val previous = lastOrNull()
            if (previous != null && index == previous.last + 1) {
                this[lastIndex] = previous.first..index
            } else {
                add(index..index)
            }
        }
    }

    companion object {
        const val MAX_BYTES = 4 * 1024 * 1024
        private const val BLOCK_BYTES = 16 * 1024
        private const val MAX_BLOCKS = MAX_BYTES / BLOCK_BYTES
        private val metadataSize = Regex("""['"]metadata_size['"]\s*:\s*(\d+)\s*(?=[,}])""")
        private val pieceNumber = Regex("""^type: \d+ (?:\([^)]+\) )?piece: (\d+)$""")

        fun pieceNumber(message: String): Int? =
            pieceNumber.matchEntire(message)?.groupValues?.get(1)?.toIntOrNull()
    }
}
