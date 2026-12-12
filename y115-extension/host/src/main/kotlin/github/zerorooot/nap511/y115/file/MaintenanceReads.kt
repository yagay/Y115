package github.zerorooot.nap511.y115

import android.content.Context
import android.os.SystemClock
import github.zerorooot.nap511.data.network.client.UserSessionManager
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** One budget for actual directory AND offline reads; nested DirectoryBudget cannot reset it. */
internal class MaintenanceBudget(val account:String,val automatic:Boolean,val maxReads:Int=MaintenanceReadPolicy.DEFAULT_BATCH):
    AbstractCoroutineContextElement(Key){
    companion object Key:CoroutineContext.Key<MaintenanceBudget>
    private val used=AtomicInteger()
    fun take(){if(used.incrementAndGet()>maxReads)throw DirectoryScanStopped("本轮维护请求预算已用完")}
}
internal object MaintenanceReads {
    private val start=Mutex()
    private val maintenance=Mutex()
    private val foreground=AtomicInteger()
    private var lastStart=0L
    @Volatile private var prefs:android.content.SharedPreferences?=null
    fun initialize(context:Context){prefs=context.applicationContext.getSharedPreferences("y115_maintenance_reads",0)}
    // Account scoped, default on even for accounts upgraded from an older release.
    fun minimal(account:String)=prefs?.getBoolean("minimal_"+account,true)?:true
    fun setMinimal(account:String,value:Boolean){if(account.isNotBlank())prefs?.edit()?.putBoolean("minimal_"+account,value)?.apply()}
    fun automaticAllowed(account:String)=account.isNotBlank()&&!minimal(account)
    fun limit(account:String)=MaintenanceReadPolicy.limit(prefs?.getInt("limit_"+account,MaintenanceReadPolicy.DEFAULT_LIMIT)?:MaintenanceReadPolicy.DEFAULT_LIMIT)
    fun setLimit(account:String,value:Int){if(account.isNotBlank())prefs?.edit()?.putInt("limit_"+account,MaintenanceReadPolicy.limit(value))?.apply()}
    private fun consumeWindow(account:String){
        val p=prefs?:throw DirectoryScanStopped("维护预算尚未初始化")
        val now=System.currentTimeMillis()
        val key="window_"+account
        val old=p.getLong(key,0L)
        val reset=old==0L||now-old>=MaintenanceReadPolicy.WINDOW_MS
        val from=if(reset)now else old
        val used=if(reset)0 else p.getInt("used_"+account,0)
        if(!MaintenanceReadPolicy.available(now,from,used,limit(account)))throw DirectoryScanStopped("后台维护请求额度已用完")
        check(p.edit().putLong(key,from).putInt("used_"+account,used+1).commit()){"无法保存维护请求预算"}
    }
    private suspend fun before(budget:MaintenanceBudget?){
        start.withLock{
            DirectoryRequestGuard.checkReady()
            if(budget!=null){
                if(UserSessionManager.uid!=budget.account||AccountRuntime.switching.get())throw DirectoryScanStopped("账号已切换")
                if(budget.automatic&&(!automaticAllowed(budget.account)||foreground.get()>0||PreviewUse.busy()||MagnetParsePriority.active(budget.account)))
                    throw DirectoryScanStopped("前台操作优先，后台维护暂停")
            }
            val wait=(if(budget==null)750L else 2000L)-(SystemClock.elapsedRealtime()-lastStart)
            if(wait>0)delay(wait)
            DirectoryRequestGuard.checkReady()
            if(budget!=null){
                if(UserSessionManager.uid!=budget.account||AccountRuntime.switching.get())throw DirectoryScanStopped("账号已切换")
                if(budget.automatic&&(!automaticAllowed(budget.account)||foreground.get()>0||PreviewUse.busy()||MagnetParsePriority.active(budget.account)))
                    throw DirectoryScanStopped("前台操作优先，后台维护暂停")
                budget.take()
                if(budget.automatic)consumeWindow(budget.account)
            }
            lastStart=SystemClock.elapsedRealtime()
        }
    }
    suspend fun <T> read(call:suspend ()->T):T{
        val budget=currentCoroutineContext()[MaintenanceBudget]
        if(budget!=null)return maintenance.withLock{before(budget);call()}
        foreground.incrementAndGet()
        try{before(null);return call()}finally{foreground.decrementAndGet()}
    }
}
