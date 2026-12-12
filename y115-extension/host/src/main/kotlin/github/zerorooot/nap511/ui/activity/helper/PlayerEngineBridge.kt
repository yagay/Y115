package github.zerorooot.nap511.ui.activity.helper

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import github.zerorooot.nap511.ui.player.MyGSYVideoPlayer
import github.zerorooot.nap511.y115.UnifiedLog
import tv.danmaku.ijk.media.exo2.Exo2PlayerManager
import tv.danmaku.ijk.media.exo2.IjkExo2MediaPlayer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * GSY 14.0.0 returns an IMediaPlayer wrapper, not Media3 ExoPlayer.
 * That version exposes mInternalPlayer as a protected field without a getter.
 * Resolve that exact field once; do not cache a player across source changes.
 * The existing GSY exo2 keep rule preserves the field in release builds.
 */
@OptIn(UnstableApi::class)
internal object PlayerEngineBridge {
    data class Snapshot(val player:ExoPlayer,val source:String?)
    private val failed=AtomicBoolean(false)
    private val ready=AtomicBoolean(false)
    private val internalField by lazy {
        runCatching {
            IjkExo2MediaPlayer::class.java.getDeclaredField("mInternalPlayer").apply {
                check(ExoPlayer::class.java.isAssignableFrom(type))
                isAccessible=true
            }
        }.onFailure{reportFailure(it)}.getOrNull()
    }
    private fun reportFailure(error:Throwable){
        if(failed.compareAndSet(false,true))UnifiedLog.event("player","engine_bridge_failed",error=error)
    }
    private fun wrapper(view:MyGSYVideoPlayer):IjkExo2MediaPlayer? =
        (view.gsyVideoManager.player as? Exo2PlayerManager)?.mediaPlayer as? IjkExo2MediaPlayer

    fun current(view:MyGSYVideoPlayer):Snapshot? {
        val media=wrapper(view)?:return null
        val field=internalField?:return null
        return runCatching {
            val engine=field.get(media) as? ExoPlayer ?: return null
            check(engine.applicationLooper==Looper.myLooper()){ "Wrong player thread" }
            if(ready.compareAndSet(false,true))UnifiedLog.event("player","engine_bridge_ready")
            Snapshot(engine,media.dataSource)
        }.onFailure{reportFailure(it)}.getOrNull()
    }

    fun player(view:MyGSYVideoPlayer):ExoPlayer?=current(view)?.player

    fun seek(view:MyGSYVideoPlayer,position:Long):Boolean {
        val engine=player(view)?:return false
        engine.seekTo(position)
        return true
    }
}
