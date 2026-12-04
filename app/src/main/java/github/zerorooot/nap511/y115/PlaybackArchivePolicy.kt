package github.zerorooot.nap511.y115

internal enum class PlaybackArchiveDecision {
    CONFIRMED, LOADING, FILE_MISMATCH, SOURCE_MISMATCH, NOT_PLAYING, NO_PROGRESS, NO_VIDEO_TRACK
}

/** Archive eligibility is based on current playback evidence, not selection or preloading. */
internal object PlaybackArchivePolicy {
    fun evaluate(playing:Boolean,position:Long,video:Boolean,loading:Boolean,identity:Boolean,source:Boolean):PlaybackArchiveDecision =
        when {
            loading -> PlaybackArchiveDecision.LOADING
            !identity -> PlaybackArchiveDecision.FILE_MISMATCH
            !source -> PlaybackArchiveDecision.SOURCE_MISMATCH
            !playing -> PlaybackArchiveDecision.NOT_PLAYING
            position<=0 -> PlaybackArchiveDecision.NO_PROGRESS
            !video -> PlaybackArchiveDecision.NO_VIDEO_TRACK
            else -> PlaybackArchiveDecision.CONFIRMED
        }
}
