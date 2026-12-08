package github.zerorooot.nap511.y115

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.concurrent.futures.await
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import github.zerorooot.nap511.data.network.client.UserSessionManager

@Composable
fun MagnetIndexSettings(){
    val context=LocalContext.current
    val index=remember(context){MagnetIndex.get(context)}
    var enabled by remember{mutableStateOf(index.enabled())}
    val historyPrefs=remember(context){context.getSharedPreferences("y115_cloud_history_settings",0)}
    var cloudCount by remember{mutableIntStateOf(0)}
    var cloudRows by remember{mutableIntStateOf(0)}
    var cloudSummary by remember{mutableStateOf("")}
    var cloudLtxCount by remember{mutableIntStateOf(0)}
    var cloudTime by remember{mutableLongStateOf(0L)}
    var cloudBusy by remember{mutableStateOf(false)}
    var cloudJob by remember{mutableStateOf<kotlinx.coroutines.Job?>(null)}
    var cloudNote by remember{mutableStateOf("")}

    var javDbBridge by remember { mutableStateOf(index.javDbBridgeEnabled()) }
    var incremental by remember{mutableStateOf(index.incrementalEnabled())}
    var count by remember{mutableIntStateOf(0)}
    var historyCount by remember{mutableIntStateOf(0)}
    var note by remember{mutableStateOf("")}
    var submitting by remember{mutableStateOf(false)}
    var last by remember{mutableStateOf<MagnetIndex.RebuildOutcome?>(null)}
    val scope=rememberCoroutineScope()
    val account=UserSessionManager.uid
    var scopedAuto by remember(account){mutableStateOf(historyPrefs.getBoolean("scope_auto_"+account,true))}
    var scopedRepair by remember(account){mutableStateOf(historyPrefs.getBoolean("scope_repair_"+account,true))}
    var syncRoots by remember(account){mutableStateOf(historyPrefs.getString("scope_"+account,"").orEmpty())}
    var preferLocal by remember(account){mutableStateOf(index.preferLocalHistory(account))}
    var autoCloud by remember(account){mutableStateOf(historyPrefs.getBoolean("auto_"+account,false))}
    suspend fun refreshCloudCounts(){
        val values=withContext(Dispatchers.IO){Triple(index.cloudHistoryCount(account),index.ltxHashes(account).size,index.historySyncTime(account))}
        cloudCount=values.first;cloudLtxCount=values.second;cloudTime=values.third
        cloudRows=withContext(Dispatchers.IO){index.cloudHistoryRowCount(account)}
        cloudSummary=index.historySyncSummary(account)
    }
    LaunchedEffect(account){refreshCloudCounts()}
    fun startCloudSync(full:Boolean){
        if(cloudBusy||account.isBlank())return
        cloudBusy=true;cloudNote="正在读取云下载历史"
        cloudJob=scope.launch{
            try{
                check(AccountRuntime.awaitReady()){"账号尚未准备好"}
                val access=dagger.hilt.android.EntryPointAccessors.fromApplication(context.applicationContext,CategorySettingsAccess::class.java)
                val service=PreviewRepository(access.categoryFileRepository(),PreviewStore(context))
                val pages=service.syncCloudHistory(account,full,allowSync={
                    UserSessionManager.uid==account&&!DirectoryRequestGuard.blocked()&&!TransferGuard.active(context,account)
                },onProgress={cloudNote=it})
                cloudNote="本轮读取 $pages 页，具体覆盖情况见下方统计"
            }catch(e:CancellationException){cloudNote="已暂停，已保存的记录及完整同步进度保留";throw e}
            catch(e:Exception){cloudNote="同步中止，已保存进度："+LogSafety.errorType(e)}
            finally{cloudBusy=false;cloudJob=null}
            refreshCloudCounts()
        }
    }
    val manager=remember(context){WorkManager.getInstance(context.applicationContext)}
    val manualFlow=remember(manager){manager.getWorkInfosForUniqueWorkFlow(MagnetIndexWorker.IMMEDIATE)}
    val periodicFlow=remember(manager){manager.getWorkInfosForUniqueWorkFlow(MagnetIndexWorker.PERIODIC)}
    val manual by manualFlow.collectAsStateWithLifecycle(initialValue=emptyList())
    val periodic by periodicFlow.collectAsStateWithLifecycle(initialValue=emptyList())
    val manualActive=manual.firstOrNull{!it.state.isFinished}
    val periodicRunning=periodic.firstOrNull{it.state==WorkInfo.State.RUNNING}
    val active=manualActive?.takeIf{it.state==WorkInfo.State.RUNNING}?:periodicRunning?:manualActive
    val taskProgress=active?.let{MagnetIndexProgress.from(it.progress)}
    val running=active?.state==WorkInfo.State.RUNNING
    val busy=submitting||active!=null
    LaunchedEffect(account,enabled,manual,periodic){
        val values=withContext(Dispatchers.IO){index.migrateCompletedPreviews(account);Triple(index.verifiedCount(account),index.lastOutcome(account),index.historyCount(account))}
        count=values.first;last=values.second;historyCount=values.third
    }
    suspend fun enqueue(manualRebuild:Boolean=false,historyOnly:Boolean=false){
        submitting=true;note=""
        try{
            withContext(Dispatchers.IO){MagnetIndexWorker.schedule(context,true,manualRebuild,historyOnly)?.result?.await()}
        }catch(e:CancellationException){throw e}
        catch(e:Exception){note="无法启动重建任务："+LogSafety.errorType(e)}
        finally{submitting=false}
    }
    Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text("云下载历史数据库",style=MaterialTheme.typography.titleMedium)
        Text("本地永久保存 · $cloudCount 个不同 Hash · $cloudRows 条任务快照 · LTX 索引 $cloudLtxCount 条")
        if(cloudSummary.isNotBlank())Text(cloudSummary,style=MaterialTheme.typography.bodySmall)
        Text(if(cloudTime==0L)"尚未手动同步" else "上次同步："+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(cloudTime)),style=MaterialTheme.typography.bodySmall)
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("优先使用本地历史",Modifier.weight(1f))
            Switch(preferLocal,{preferLocal=it;index.setPreferLocalHistory(account,it)},enabled=!cloudBusy)
        }
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("自动增量同步云历史",Modifier.weight(1f))
            Switch(autoCloud,{value->
                autoCloud=value;historyPrefs.edit().putBoolean("auto_"+account,value).apply()
                CloudHistoryWorker.schedule(context,account,value)
            },enabled=account.isNotBlank())
        }
        Text("普通云历史查询自动保存；删除云端任务不会删除本地记录。完整同步不扫描文件夹，增量每类最多3页。",style=MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            TextButton(enabled=!cloudBusy&&account.isNotBlank(),onClick={startCloudSync(true)}){Text("完整同步 / 继续")}
            TextButton(enabled=!cloudBusy&&account.isNotBlank(),onClick={startCloudSync(false)}){Text("增量同步")}
            if(cloudBusy)TextButton(onClick={cloudJob?.cancel()}){Text("暂停")}
        }
        if(cloudBusy)LinearProgressIndicator(modifier=Modifier.fillMaxWidth())
        if(cloudNote.isNotBlank())Text(cloudNote,style=MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        Text("115 磁力索引联动",style=MaterialTheme.typography.titleMedium)
        OutlinedTextField(value=syncRoots,onValueChange={syncRoots=it},label={Text("同步根目录 CID（逗号分隔）")},modifier=Modifier.fillMaxWidth(),enabled=!busy)
        TextButton(enabled=account.isNotBlank()&&!busy,onClick={
            val roots=syncRoots.split(Regex("[,，\\s]+")).filter{it.isNotBlank()}.distinct()
            if(roots.any{!DirectoryScope.validId(it)||it=="0"})note="请输入有效的非根目录 CID"
            else {
                historyPrefs.edit().putString("scope_"+account,roots.joinToString(",")).apply()
                note="同步范围已保存"
            }
        }){Text("保存同步目录")}
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("自动同步指定目录（15分钟）",Modifier.weight(1f))
            Switch(scopedAuto,{scopedAuto=it;historyPrefs.edit().putBoolean("scope_auto_"+account,it).apply()},enabled=!busy)
        }
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("自动恢复已知 FileID 的磁力关联",Modifier.weight(1f))
            Switch(scopedRepair,{scopedRepair=it;historyPrefs.edit().putBoolean("scope_repair_"+account,it).apply()},enabled=!busy)
        }
        Text("包含子目录 · 永久保留磁力历史 · 每轮最多20页 · 请求间隔2秒",style=MaterialTheme.typography.bodySmall)
        Text("生活事件增量同步尚未接入，目前使用分批目录校验。",style=MaterialTheme.typography.bodySmall)
        TextButton(enabled=!busy&&account.isNotBlank(),onClick={
            historyPrefs.edit().remove("scope_queue_"+account).remove("scope_seen_"+account).remove("scope_signature_"+account).apply()
            note="扫描断点已重置，永久磁力历史不受影响"
        }){Text("重置扫描断点")}
        Text("设置指定目录后，旧版无范围目录核实将被停用，历史同步仍可使用。",style=MaterialTheme.typography.bodySmall)
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("允许 YProjectJAV / YJavDB 读取资源 Hash",Modifier.weight(1f))
            Switch(checked=enabled,onCheckedChange={value->
                enabled=value;index.setEnabled(value)
                scope.launch{
                    if(value)enqueue() else withContext(Dispatchers.IO){MagnetIndexWorker.cancel(context)}
                }
            })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("允许 JavDB115 插件匹配已确认的磁力", Modifier.weight(1f))
            Switch(checked = javDbBridge, enabled = enabled, onCheckedChange = {
                javDbBridge = it
                index.setJavDbBridgeEnabled(it)
            })
        }
        Text("永久历史标记不需要目录扫描。默认后台只读取一页完成任务；实时索引24小时过期。",style=MaterialTheme.typography.bodySmall)
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("增量核实目录（可选）",Modifier.weight(1f))
            Switch(incremental,{incremental=it;index.setIncrementalEnabled(it)},enabled=enabled)
        }
        Text("开启后每次最多核实5个变化任务；后台24次目录请求上限，手动核实100次，遇405/429/503暂停。",style=MaterialTheme.typography.bodySmall)
        Text("当前已核实："+(if(running&&taskProgress!=null&&taskProgress.stage.isNotBlank())taskProgress.verified else count)+" 条磁力",
            style=MaterialTheme.typography.titleSmall)
        Text("永久历史索引：$historyCount 条磁力",style=MaterialTheme.typography.titleSmall)
        if(enabled&&(busy||manualActive!=null)){
            val stage=when{
                submitting->"正在提交索引任务"
                running->taskProgress?.stage?.ifBlank{"正在启动扫描"}?:"正在启动扫描"
                manualActive?.state==WorkInfo.State.BLOCKED->"等待其他任务"
                else->"等待网络或系统调度"
            }
            Text(stage,style=MaterialTheme.typography.bodyMedium)
            if(running&&taskProgress!=null&&taskProgress.total>0){
                LinearProgressIndicator(progress={ (taskProgress.done.toFloat()/taskProgress.total).coerceIn(0f,1f) },modifier=Modifier.fillMaxWidth())
                Text(if(taskProgress.stage=="查询历史离线任务")"已扫描 ${taskProgress.done} / ${taskProgress.total} 页" else "${taskProgress.done} / ${taskProgress.total}（当前阶段）",style=MaterialTheme.typography.bodySmall)
            }else{
                LinearProgressIndicator(modifier=Modifier.fillMaxWidth())
                if(running&&taskProgress!=null&&taskProgress.done>0)Text(if(taskProgress.stage=="查询历史离线任务")"已扫描 ${taskProgress.done} 页" else "已处理 ${taskProgress.done} 个目录",style=MaterialTheme.typography.bodySmall)
            }
            if(running&&taskProgress!=null){
                val pending=if(taskProgress.pending>=0)"待匹配目录 ${taskProgress.pending}" else "未匹配 ${taskProgress.unresolved}"
                Text("已核实目录 ${taskProgress.checked} · $pending · 异常 ${taskProgress.errors}",style=MaterialTheme.typography.bodySmall)
                if(taskProgress.reason.isNotBlank())Text(taskProgress.reason,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error)
            }
        }
        if(!busy&&enabled){
            val ended=manual.firstOrNull{it.state==WorkInfo.State.CANCELLED}
            if(last==null&&ended!=null)Text("手动重建已取消",style=MaterialTheme.typography.bodySmall)
            last?.let{outcome->
                val p=outcome.progress
                Text(p.stage,style=MaterialTheme.typography.titleSmall)
                Text("已核实磁力 ${p.verified} 条 · 目录 ${p.checked} 个 · 未匹配 ${p.unresolved} · 异常 ${p.errors}",style=MaterialTheme.typography.bodySmall)
                if(p.reason.isNotBlank())Text(p.reason,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error)
                Text("上次结束："+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(outcome.time)),style=MaterialTheme.typography.bodySmall)
            }
            if(last==null&&manual.any{it.state==WorkInfo.State.FAILED})Text("重建失败，请检查网络及账号后重试",color=MaterialTheme.colorScheme.error)
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            TextButton(enabled=enabled&&account.isNotBlank()&&!busy,onClick={scope.launch{enqueue(false)}}){Text("同步最新历史")}
            TextButton(enabled=enabled&&account.isNotBlank()&&!busy,onClick={scope.launch{enqueue(historyOnly=true)}}){Text("恢复历史")}
            TextButton(enabled=enabled&&account.isNotBlank()&&!busy,onClick={scope.launch{enqueue(true)}}){Text("核实目录 / 继续")}
            if(manualActive!=null)TextButton(onClick={scope.launch{withContext(Dispatchers.IO){MagnetIndexWorker.cancelRebuild(context).result.await()};note="手动重建已取消"}}){Text("取消重建")}
        }
        if(note.isNotBlank())Text(note,style=MaterialTheme.typography.bodySmall)
    }
}
