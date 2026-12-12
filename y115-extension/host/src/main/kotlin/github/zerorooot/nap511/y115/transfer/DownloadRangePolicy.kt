package github.zerorooot.nap511.y115

/** Pure validation: append only a matching byte range of the same strong ETag. */
object DownloadRangePolicy {
    fun strongTag(value: String?): String? = value?.takeIf {
        it.length >= 2 && it.startsWith('"') && it.endsWith('"') && !it.substring(1,it.length-1).contains('"')
    }
    fun validatedTotal(range: String?, offset: Long, previousTag: String?, responseTag: String?, expected: Long, length: Long): Long? {
        if (offset <= 0 || strongTag(previousTag) == null || previousTag != responseTag) return null
        val match = Regex("bytes (\\d+)-(\\d+)/(\\d+)").matchEntire(range.orEmpty()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val total = match.groupValues[3].toLongOrNull() ?: return null
        if (start != offset || end < start || end >= total || (expected >= 0 && expected != total)) return null
        if (length >= 0 && length != end - start + 1) return null
        return total
    }
}
