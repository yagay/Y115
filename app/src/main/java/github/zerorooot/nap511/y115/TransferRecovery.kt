package github.zerorooot.nap511.y115

import android.content.Context
import androidx.work.*
import androidx.concurrent.futures.await
import com.google.gson.Gson
import java.util.UUID
import kotlinx.coroutines.sync.withLock

data class RecoverableDownload(val key:String,val account:String,val uri:String,val name:String,
    val pick:String,val fid:String,val size:Long,val currentWork:String)

class TransferRecovery(private val context:Context) {
    private val prefs=context.getSharedPreferences("y115_transfer_recovery",0)
    private val gson=Gson()
    private val manager=WorkManager.getInstance(context)
    fun get(key:String):RecoverableDownload? = try {
        gson.fromJson(prefs.getString(key,null),RecoverableDownload::class.java)
    } catch(_:Exception){null}
    fun save(item:RecoverableDownload){
        check(prefs.edit().putString(item.key,gson.toJson(item)).commit()){"无法保存恢复记录"}
    }
    fun forWork(work:WorkInfo,account:String):RecoverableDownload? {
        val key=work.tags.firstOrNull{it.startsWith("recovery:")}?.removePrefix("recovery:")?:return null
        return get(key)?.takeIf{it.account==account && it.currentWork==work.id.toString()}
    }
    suspend fun retry(work:WorkInfo,account:String) = recoveryLock.withLock {
        val session=SessionGuard.capture(account)
        val item=forWork(work,account)?:error("没有可用的恢复记录")
        check(work.state==WorkInfo.State.FAILED || work.state==WorkInfo.State.CANCELLED)
        val current=manager.getWorkInfoById(work.id).await()
        check(current?.state?.isFinished==true){"旧任务尚未结束"}
        val data=workDataOf("type" to "download","account" to item.account,"uri" to item.uri,"name" to item.name,
            "pick" to item.pick,"fid" to item.fid,"size" to item.size,"recovery" to item.key)
        session.requireValid()
        TransferWorker.enqueue(context,data,item.name)
        Unit
    }
    suspend fun remove(work:WorkInfo,account:String)=recoveryLock.withLock {
        SessionGuard.capture(account).requireValid()
        check("account:$account" in work.tags && work.state.isFinished)
        val current=manager.getWorkInfoById(work.id).await()
        check(current?.state?.isFinished==true)
        forWork(work,account)?.let{
            TransferCheckpoint(context,it.key).forget()
            prefs.edit().remove(it.key).apply()
        }
        // WorkManager prunes terminal rows itself; suppress only this history row locally.
        context.getSharedPreferences("y115_transfer_hidden",0).edit().putBoolean(work.id.toString(),true).apply()
    }
    companion object { private val recoveryLock=kotlinx.coroutines.sync.Mutex() }
    fun visible(work:WorkInfo)=!context.getSharedPreferences("y115_transfer_hidden",0).getBoolean(work.id.toString(),false)
}
