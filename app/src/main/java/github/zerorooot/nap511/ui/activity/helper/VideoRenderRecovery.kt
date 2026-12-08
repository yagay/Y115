package github.zerorooot.nap511.ui.activity.helper

import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import github.zerorooot.nap511.ui.player.MyGSYVideoPlayer
import github.zerorooot.nap511.y115.UnifiedLog

/** Foreground-only render watchdog. GSY owns all surfaces; never replace the media source here. */
@OptIn(UnstableApi::class)
internal class VideoRenderRecovery {
    private var engine: ExoPlayer? = null
    private var generation = -1L
    private var graceSince = 0L
    private var badSince = 0L
    private var lastAttempt = 0L
    private var attempts = 0
    private var lastLog = 0L
    private var frameBaseline: Int? = null
    private var frameBaselineAt = 0L
    private var firstFrame = false
    private val listener = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            firstFrame = true
            UnifiedLog.event("player", "render_first_frame")
        }
    }

    fun reset() {
        engine?.removeListener(listener)
        engine = null
        generation = -1L
        graceSince = 0L
        badSince = 0L
        lastAttempt = 0L
        attempts = 0
        lastLog = 0L
        firstFrame = false
        frameBaseline = null
        frameBaselineAt = 0L
    }

    fun geometryChanged() {
        // Let the framework finish rotation/layout and surface replacement before judging health.
        graceSince = 0L
        badSince = 0L
        frameBaseline = null
    }

    fun manualRepair(view: MyGSYVideoPlayer): Boolean {
        val success = runCatching { view.repairVideoSurface(true) }
            .onFailure { UnifiedLog.event("player", "render_manual_failed", error = it) }
            .getOrDefault(false)
        if (success) {
            geometryChanged()
            firstFrame = false
            UnifiedLog.event("player", "render_manual_recreate")
        }
        return success
    }

    fun sample(view: MyGSYVideoPlayer, player: ExoPlayer, playing: Boolean, now: Long, frames: Int?): Boolean {
        if (engine !== player) {
            reset()
            engine = player
            player.addListener(listener)
        }
        if (generation != view.renderGeneration || graceSince == 0L) {
            generation = view.renderGeneration
            graceSince = now
            badSince = 0L
            firstFrame = false
            frameBaseline = frames
            frameBaselineAt = now
            UnifiedLog.event("player", "render_surface_generation", code = generation.toInt())
        }
        val valid = view.hasValidVideoSurface()
        val visible = view.isVideoRenderVisible
        val cover = view.isVideoCoverVisible
        val texture = view.isTextureRender
        val lastUpdate = view.lastTextureUpdateMs
        // A TextureView's actual update callbacks are more informative than decoded frame counts.
        // No pixel-content heuristic: intentionally dark scenes are not playback failures.
        val advancing = frames != null && frameBaseline != null && frames > frameBaseline!!
        val textureStalled = texture && advancing && now - frameBaselineAt >= 3000L &&
            now - maxOf(lastUpdate, graceSince) >= 4000L
        if (now - lastLog >= 5000L || lastLog == 0L) {
            lastLog = now
            UnifiedLog.event("player", "render_surface_valid", code = if (valid) 1 else 0)
            UnifiedLog.event("player", "render_view_visible", code = if (visible) 1 else 0)
            UnifiedLog.event("player", "render_cover_visible", code = if (cover) 1 else 0)
            UnifiedLog.event("player", "render_texture", code = if (texture) 1 else 0)
            UnifiedLog.event("player", "render_first_frame_seen", code = if (firstFrame) 1 else 0)
        }
        if (!playing || player.videoSize.width <= 0 || player.videoSize.height <= 0 ||
            now - graceSince < 3500L) {
            badSince = 0L
            frameBaseline = frames
            frameBaselineAt = now
            return false
        }
        if (now - frameBaselineAt >= 5000L) {
            frameBaseline = frames
            frameBaselineAt = now
        }
        val bad = !valid || !visible || cover || textureStalled
        if (!bad) {
            badSince = 0L
            return false
        }
        if (badSince == 0L) badSince = now
        if (now - badSince < 2500L || attempts >= 2 ||
            (lastAttempt != 0L && now - lastAttempt < 8000L)) return false
        lastAttempt = now
        attempts++
        val recreate = !valid || textureStalled || attempts > 1
        UnifiedLog.event("player", if (recreate) "render_auto_recreate" else "render_auto_rebind", code = attempts)
        val repaired = runCatching { view.repairVideoSurface(recreate) }
            .onFailure { UnifiedLog.event("player", "render_auto_failed", error = it) }
            .getOrDefault(false)
        geometryChanged()
        return repaired
    }
}
