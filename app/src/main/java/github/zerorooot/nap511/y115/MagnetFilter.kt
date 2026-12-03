package github.zerorooot.nap511.y115

import java.util.Locale

/** Shared selection policy, sizes in MiB. Filtering never deletes files. */
object MagnetFilter {
    private val videoExtensions = setOf("mp4", "mkv", "avi", "mov", "webm", "m4v", "wmv", "flv", "ts", "m2ts", "mpg", "mpeg", "rmvb", "3gp", "vob", "asf", "ogv", "mts")
    fun isVideo(name: String, serverVideo: Boolean = false): Boolean =
        serverVideo || name.substringAfterLast('.', "").lowercase(Locale.ROOT) in videoExtensions
    fun matches(name: String, size: Long, minMiB: Int, videoOnly: Boolean, serverVideo: Boolean = false): Boolean =
        size >= minMiB.coerceIn(0, 500).toLong() * 1024 * 1024 && (!videoOnly || isVideo(name, serverVideo))
}
