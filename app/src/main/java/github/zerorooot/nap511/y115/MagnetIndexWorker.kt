package github.zerorooot.nap511.y115

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.*
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.data.repository.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

@HiltWorker
class MagnetIndexWorker @AssistedInject constructor(
    @Assisted context:Context,@Assisted params:WorkerParameters,
    private val repo:FileRepository,private val settings:SettingsRepository
):CoroutineWorker(context,params){
    override suspend fun doWork():Result=withContext(Dispatchers.IO){
        val index=MagnetIndex.get(applicationContext)
        val manualRebuild=inputData.getBoolean("manual_rebuild",false)
        val historyOnly=inputData.getBoolean("history_only",false)
        val action=if(manualRebuild)"目录核实" else "历史同步"
        var account=""
        var latest=MagnetIndexProgress("正在初始化账号")
        suspend fun publish(progress:MagnetIndexProgress){
            latest=progress.copy(verified=if(account.isBlank())0 else index.verifiedCount(account))
            setProgress(latest.data())
        }
        fun finish(progress:MagnetIndexProgress,failed:Boolean=false):Result{
            if(account.isNotBlank()&&UserSessionManager.uid==account)index.saveOutcome(account,progress)
            return if(failed)Result.failure(progress.data()) else Result.success(progress.data())
        }
        try{
            if(!index.enabled())return@withContext finish(MagnetIndexProgress("联动已关闭"))
            publish(latest)
            if(!AccountRuntime.awaitReady()){
                return@withContext finish(MagnetIndexProgress(action+"失败",reason="账号初始化失败或正在切换"),true)
            }
            val state=settings.settingUiStateFlow.first{it.isLoaded}
            account=state.uid
            if(account.isBlank()||UserSessionManager.uid!=account||state.cookie.isBlank()){
                return@withContext finish(MagnetIndexProgress(action+"失败",reason="请先登录115账号"),true)
            }
            val service=PreviewRepository(repo,PreviewStore(applicationContext)).apply{layout=state.cloudLayout()}
            index.markAttempted(account)
            val rootConfig=applicationContext.getSharedPreferences("y115_cloud_history_settings",0)
                .getString("scope_"+account,"").orEmpty()
            val scoped=rootConfig.isNotBlank()
            val historyBudget=IndexScanPolicy.historyBudget(manualRebuild||historyOnly,state.magnetHistoryPages)
            index.migrateCompletedPreviews(account)
            val report=withContext(DirectoryBudget(if(manualRebuild)100 else 24)){
                if(manualRebuild&&!scoped)service.rebuildMagnetIndex(account,historyBudget,1,completionPages=historyBudget){publish(it)}
                else service.syncMagnetHistory(account,if(historyOnly)historyBudget else 1,
                    incremental=!scoped&&!historyOnly&&index.incrementalEnabled()){publish(it)}
            }
            if(scoped&&!historyOnly&&(manualRebuild||inputData.getBoolean("scope_manual",false)||applicationContext.getSharedPreferences("y115_cloud_history_settings",0).getBoolean("scope_auto_"+account,true))){
                val prefs=applicationContext.getSharedPreferences("y115_cloud_history_settings",0)
                val roots=rootConfig.split(",").filter{DirectoryScope.validId(it)&&it!="0"}.distinct()
                val key="scope_queue_"+account
                val signature="scope_signature_"+account
                val queue=ArrayDeque<String>()
                val saved=if(prefs.getString(signature,"")==rootConfig)prefs.getString(key,"").orEmpty() else ""
                queue.addAll(if(saved.isBlank())roots.map{"$it:0"} else saved.split(","))
                val session=SessionGuard.capture(account)
                var checked=0
                val known=index.cloudHistory(account,completedOnly=true).map{it.task}.groupBy{it.fileId}
                val seenKey="scope_seen_"+account
                val seen=if(saved.isBlank())mutableSetOf<String>() else prefs.getStringSet(seenKey,emptySet()).orEmpty().toMutableSet()
                while(queue.isNotEmpty()&&checked<20){
                    session.requireValid()
                    check(prefs.getString("scope_"+account,"")==rootConfig){"同步范围已改变"}
                    DirectoryRequestGuard.checkReady()
                    val item=queue.first().split(":")
                    val cid=item[0]
                    val offset=item[1].toInt()
                    kotlinx.coroutines.delay(2000)
                    val page=withContext(DirectoryBudget(1)){repo.getFiles(cid=cid,limit=200,offset=offset,fcMix=1)}
                    session.requireValid()
                    check(page.isSuccess&&DirectoryScope.matches(cid,page.cid,page.path.lastOrNull()?.cid)){"目录响应不一致"}
                    check(page.path.any{it.cid in roots}||cid in roots){"目录已移出同步范围"}
                    val items=page.fileBeanList
                    check(items.isNotEmpty()||offset>=page.count){"目录分页不完整"}
                    val epoch=MagnetIndex.epoch()
                    for(f in items){
                        if(f.fileId.isBlank()&&DirectoryScope.childFolder(cid,f.categoryId,f.parentId)){
                            val child=f.categoryId+":0"
                            if(f.categoryId !in seen&&child !in queue)queue.addLast(child)
                        }else if(f.fileId.isNotBlank()&&DirectoryScope.fileBelongs(cid,f.parentId,f.categoryId)){
                            val hashes=(known[f.fileId].orEmpty().map{it.infoHash}+index.reverseHashes(account,f.fileId,false,f.pickCode)).distinct()
                            if(prefs.getBoolean("scope_repair_"+account,true))for(hash in hashes)index.recordScan(account,hash,cid,PreviewScan(listOf(PreviewEntry(f,cid,f.name)),true),epoch)
                        }
                    }
                    queue.removeFirst()
                    if(items.isNotEmpty()&&offset+items.size<page.count)queue.addFirst(cid+":"+(offset+items.size)) else seen.add(cid)
                    prefs.edit().putString(signature,rootConfig).putString(key,queue.joinToString(",")).putStringSet(seenKey,seen.toSet()).commit()
                    checked++
                    publish(MagnetIndexProgress("指定目录校验",done=checked,checked=checked,pending=queue.size))
                }
                return@withContext finish(latest.copy(stage=if(queue.isEmpty())"指定目录本轮校验完成" else "指定目录已保存断点",reason="生活事件接口尚未接入；使用分批目录校验"))
            }
            if(report.complete)index.markRebuilt(account)
            val final=MagnetIndexProgress(if(report.complete)action+"完成" else action+"结束（部分待核实）",
                checked=report.checked,unresolved=report.unresolved,errors=report.errors,
                verified=index.verifiedCount(account),reason=if(scoped)listOf(report.reason,"指定目录模式：旧版无范围核实已停用").filter{it.isNotBlank()}.joinToString("；") else report.reason)
            UnifiedLog.event("magnet_index",if(report.complete)"rebuild_complete" else "rebuild_partial",code=final.verified)
            finish(final)
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            UnifiedLog.event("magnet_index","rebuild_failed",error=e)
            finish(latest.copy(stage=action+"失败",reason=when{
                !index.enabled()->"联动已关闭"
                account.isNotBlank()&&UserSessionManager.uid!=account->"账号已切换"
                DirectoryRequestGuard.stop(e)->"目录接口暂停或本次预算用完；已保存进度，稍后继续"
                e is java.io.IOException->"网络请求失败，请检查网络后重试"
                else->"索引或云端读取失败："+LogSafety.errorType(e)
            }),true)
        }
    }
    companion object{
        const val PERIODIC="y115-magnet-index-periodic"
        const val IMMEDIATE="y115-magnet-index-rebuild"
        private fun constraints()=Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        fun schedule(context:Context,immediate:Boolean=false,manualRebuild:Boolean=false,historyOnly:Boolean=false):Operation?{
            if(!MagnetIndex.get(context).enabled())return null
            val manager=WorkManager.getInstance(context)
            manager.enqueueUniquePeriodicWork(PERIODIC,ExistingPeriodicWorkPolicy.UPDATE,PeriodicWorkRequestBuilder<MagnetIndexWorker>(15,TimeUnit.MINUTES).setInitialDelay(15,TimeUnit.MINUTES).setConstraints(constraints()).build())
            return if(immediate)manager.enqueueUniqueWork(IMMEDIATE,ExistingWorkPolicy.KEEP,OneTimeWorkRequestBuilder<MagnetIndexWorker>().setInputData(workDataOf("manual_rebuild" to manualRebuild,"history_only" to historyOnly,"scope_manual" to true)).setConstraints(constraints()).build()) else null
        }
        fun cancelRebuild(context:Context)=WorkManager.getInstance(context).cancelUniqueWork(IMMEDIATE)
        fun cancel(context:Context){
            val manager=WorkManager.getInstance(context)
            manager.cancelUniqueWork(PERIODIC);manager.cancelUniqueWork(IMMEDIATE)
        }
    }
}
