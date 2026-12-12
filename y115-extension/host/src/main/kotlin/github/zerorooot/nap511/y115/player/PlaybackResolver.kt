package github.zerorooot.nap511.y115

import android.os.SystemClock
import github.zerorooot.nap511.data.model.VideoBean
import github.zerorooot.nap511.data.model.VideoInfoBean
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.repository.FileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest

/** One address resolver for browser, magnet and next/previous. No URL persistence. */
class PlaybackResolver(private val repo:FileRepository) {
    private data class Key(val session:String,val pick:String,val fid:String,val transcode:Boolean)
    private fun session():String {
        val uid=UserSessionManager.uid
        val cookie=UserSessionManager.cookie
        check(uid.isNotBlank()&&cookie.isNotBlank()&&!AccountRuntime.switching.get()){"请先登录115"}
        return MessageDigest.getInstance("SHA-256").digest((uid+"\u0000"+cookie).toByteArray()).joinToString(""){"%02x".format(it.toInt() and 255)}
    }
    private fun secureAddress(raw:String):String {
        val url=raw.toHttpUrlOrNull()?:return ""
        return if(url.isHttps)raw else if(url.host=="115.com"||url.host.endsWith(".115.com"))url.newBuilder().scheme("https").build().toString() else ""
    }
    suspend fun resolve(file:VideoBean,index:Int,forceTranscode:Boolean=false,fresh:Boolean=false,originalOnly:Boolean=false):VideoInfoBean=withContext(Dispatchers.IO) {
        require(file.pickCode.isNotBlank()){"视频提取码缺失"}
        val key=Key(session(),file.pickCode,file.fileId,forceTranscode)
        val lock=locks[(key.hashCode() and Int.MAX_VALUE)%locks.size]
        lock.withLock {
            check(session()==key.session){"账号凭证已变化"}
            require(!originalOnly||!forceTranscode)
            if(!fresh)cache.get(key)?.takeIf{!originalOnly||it.sourceMode=="original"}?.let{return@withLock it.copy(index=index,fileName=file.name.ifBlank{it.fileName})}
            else cache.remove(key)
            val fallback=VideoInfoBean(index=index,fileName=file.name,pickCode=file.pickCode,fileId=file.fileId,
                videoUrl="https://115.com/api/video/m3u8/${file.pickCode}.m3u8",sourceMode="transcode")
            if(!forceTranscode&&file.fileId.isNotBlank()){
                val original=try{secureAddress(repo.getDownloadUrl(file.pickCode,file.fileId).orEmpty())}
                    catch(e:CancellationException){throw e}catch(_:Exception){""}
                check(session()==key.session){"账号凭证已变化"}
                if(original.isNotBlank()){
                    val result=fallback.copy(videoUrl=original,sourceMode="original")
                    cache.put(key,result);return@withLock result
                }
            }
            check(!originalOnly){"无法获取原画地址，未切换转码"}
            val parsed=try{repo.video(file.pickCode)}catch(e:CancellationException){throw e}catch(_:Exception){null}
            check(session()==key.session){"账号凭证已变化"}
            val address=parsed?.let{secureAddress(it.videoUrl)}.orEmpty()
            if(address.isBlank())fallback else parsed!!.copy(index=index,fileName=parsed.fileName.ifBlank{file.name},
                pickCode=file.pickCode,fileId=file.fileId.ifBlank{parsed.fileId},videoUrl=address,sourceMode="transcode").also{cache.put(key,it)}
        }
    }
    fun invalidate(file:VideoBean){
        val session=runCatching{session()}.getOrNull()?:return
        cache.remove(Key(session,file.pickCode,file.fileId,false));cache.remove(Key(session,file.pickCode,file.fileId,true))
    }
    companion object {
        private val cache=ExpiringCache<Key,VideoInfoBean>(12,30000L,SystemClock::elapsedRealtime)
        private val locks=Array(16){Mutex()}
    }
}
