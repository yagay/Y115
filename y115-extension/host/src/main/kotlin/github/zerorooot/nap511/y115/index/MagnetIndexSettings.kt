package github.zerorooot.nap511.y115

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import github.zerorooot.nap511.data.model.FileBean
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
    val ed2k=remember(context){Ed2kHistory.get(context)}
    var ed2kEnabled by remember{mutableStateOf(ed2k.enabled())}
    var ed2kBridge by remember{mutableStateOf(ed2k.bridgeEnabled())}
    val ed2kVersion by Ed2kHistory.changes.collectAsState()
    var ed2kCounts by remember{mutableStateOf(Ed2kHistory.Counts(0,0,0,0))}
    var count by remember{mutableIntStateOf(0)}
    var historyCount by remember{mutableIntStateOf(0)}
    var note by remember{mutableStateOf("")}
    var submitting by remember{mutableStateOf(false)}
    var last by remember{mutableStateOf<MagnetIndex.RebuildOutcome?>(null)}
    val scope=rememberCoroutineScope()
    val account=UserSessionManager.uid
    LaunchedEffect(account,ed2kVersion){
        ed2kCounts=withContext(Dispatchers.IO){
            ed2k.restoreQueue(account,OfflineUrlQueue(context).items(account))
            ed2k.counts(account)
        }
    }
    val cleanupConfirmation=remember(account){CleanupConfirmation()}
    cleanupConfirmation.Dialog()
    var scopePaused by remember(account){mutableStateOf(historyPrefs.getBoolean("scope_paused_"+account,false))}
    var scopeResult by remember(account){mutableStateOf<MagnetIndexProgress?>(null)}
    var scopeResultTime by remember(account){mutableLongStateOf(0L)}
    var scopedAuto by remember(account){mutableStateOf(historyPrefs.getBoolean("scope_auto_"+account,false))}
    var minimal by remember(account){mutableStateOf(MaintenanceReads.minimal(account))}
    var cleanupAuto by remember(account){mutableStateOf(context.getSharedPreferences("y115_cleanup_maintenance",0).getBoolean("auto_"+account,false))}
    var maintenanceLimit by remember(account){mutableIntStateOf(MaintenanceReads.limit(account))}
    var scopedRepair by remember(account){mutableStateOf(historyPrefs.getBoolean("scope_repair_"+account,true))}
    var recursive by remember(account){mutableStateOf(historyPrefs.getBoolean("scope_recursive_"+account,true))}
    var minutes by remember(account){mutableStateOf(historyPrefs.getInt("scope_minutes_"+account,60).coerceIn(60,1440).toString())}
    var pages by remember(account){mutableStateOf(historyPrefs.getInt("scope_pages_"+account,8).coerceIn(1,24).toString())}
    var delaySeconds by remember(account){mutableStateOf(historyPrefs.getInt("scope_delay_"+account,3).coerceIn(3,60).toString())}
    var pickerOpen by remember(account){mutableStateOf(false)}
    var advancedRoots by remember(account){mutableStateOf(false)}
    var folderNames by remember(account){mutableStateOf(runCatching{
        val json=org.json.JSONObject(historyPrefs.getString("scope_names_"+account,"{}").orEmpty())
        json.keys().asSequence().associateWith{json.getString(it)}
    }.getOrDefault(emptyMap<String,String>()))}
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
                val pages=withContext(MaintenanceBudget(account,false,24)){
                    service.syncCloudHistory(account,full,allowSync={
                        UserSessionManager.uid==account&&!DirectoryRequestGuard.blocked()&&!TransferGuard.active(context,account)
                    },onProgress={cloudNote=it})
                }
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
    val cleanupFlow=remember(manager){manager.getWorkInfosForUniqueWorkFlow(TempCategoryWorker.MANUAL)}
    val cleanupWork by cleanupFlow.collectAsStateWithLifecycle(initialValue=emptyList())
    val cleanupActive=cleanupWork.firstOrNull{!it.state.isFinished}
    val cleanupLast=cleanupWork.firstOrNull{it.state.isFinished}
    val pendingCleanup=remember(account,cleanupWork){PreviewStore(context).activeRecords(account).count{it.oldCleanupKeys.orEmpty().isNotEmpty()}}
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
    LaunchedEffect(account,manual,periodic){
        scopeResult=runCatching{com.google.gson.Gson().fromJson(historyPrefs.getString("scope_result_"+account,null),MagnetIndexProgress::class.java)}.getOrNull()
        scopeResultTime=historyPrefs.getLong("scope_result_time_"+account,0L)
    }
    suspend fun enqueue(manualRebuild:Boolean=false,historyOnly:Boolean=false,scopeOnly:Boolean=false,latestHistory:Boolean=false){
        submitting=true;note=""
        try{
            withContext(Dispatchers.IO){MagnetIndexWorker.schedule(context,true,manualRebuild,historyOnly,scopeOnly,latestHistory)?.result?.await()}
        }catch(e:CancellationException){throw e}
        catch(e:Exception){note="无法启动重建任务："+LogSafety.errorType(e)}
        finally{submitting=false}
    }
    Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text("请求保护与后台维护",style=MaterialTheme.typography.titleMedium)
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("最少请求模式（推荐）",Modifier.weight(1f))
            Switch(minimal,{value->
                minimal=value
                MaintenanceReads.setMinimal(account,value)
                TempCategoryWorker.schedule(context)
                MagnetIndexWorker.schedule(context)
                CloudHistoryWorker.schedule(context,account,autoCloud)
                if(value){
                    manager.cancelUniqueWork("y115-preview-cleanup")
                    manager.cancelUniqueWork("y115-magnet-quick-"+account)
                }else PreviewCleanupWorker.schedule(context)
            },enabled=account.isNotBlank())
        }
        Text("默认开启：关闭非必要后台维护、历史补扫和自动分类复核；优先本地记录。活动下载仍可更新，手动同步、播放及删除前的核实保留。",style=MaterialTheme.typography.bodySmall)
        if(minimal)Text("以下自动维护开关已暂停；关闭最少请求模式后恢复原设置。",style=MaterialTheme.typography.bodySmall)
        Text("目录、离线历史和索引共用后台读取预算。自动维护每10分钟最多 $maintenanceLimit 次实际请求；达到预算即停止，不会自动重试。手动维护单次最多24次。",style=MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
            listOf(4,8,12,16,24).forEach{n->
                FilterChip(selected=maintenanceLimit==n,enabled=account.isNotBlank(),onClick={maintenanceLimit=n;MaintenanceReads.setLimit(account,n)},label={Text(n.toString())})
            }
        }
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("后台核实并清理旧下载",Modifier.weight(1f))
            Switch(cleanupAuto&&!minimal,{value->cleanupAuto=value;TempCategoryWorker.setEnabled(context,account,value)},enabled=account.isNotBlank()&&!minimal)
        }
        Text("默认关闭。开启后最多每6小时核实一条旧任务；核实失败保留文件，6小时内不重复核实。待处理记录：$pendingCleanup",style=MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            TextButton(enabled=cleanupActive==null&&pendingCleanup>0&&account.isNotBlank(),onClick={
                cleanupConfirmation.request("核实并清理旧下载？","本轮最多处理2条旧任务。仅在新旧文件及目录归属全部核实后，才将旧副本移入回收站；不确定的文件会保留。"){
                    TempCategoryWorker.manual(context,account)
                }
            }){Text("手动核实并清理")}
            if(cleanupActive!=null)TextButton(onClick={manager.cancelUniqueWork(TempCategoryWorker.MANUAL)}){Text("停止")}
        }
        if(cleanupActive!=null){
            LinearProgressIndicator(modifier=Modifier.fillMaxWidth())
            Text("已核实 ${cleanupActive.progress.getInt("checked",0)} 条 · 已清理 ${cleanupActive.progress.getInt("deleted",0)} 个目录",style=MaterialTheme.typography.bodySmall)
        }else cleanupLast?.let{
            Text(if(it.state==WorkInfo.State.CANCELLED)"上次手动清理已取消，待核实记录保留"
                else "上次核实 ${it.outputData.getInt("checked",0)} 条 · 清理 ${it.outputData.getInt("deleted",0)} 个 · 剩余 ${it.outputData.getInt("pending",pendingCleanup)} 条"+if(it.outputData.getBoolean("paused",false))" · 已暂停" else "",
                style=MaterialTheme.typography.bodySmall)
        }
        HorizontalDivider()
        Text("云下载历史数据库",style=MaterialTheme.typography.titleMedium)
        Text("磁力：$cloudCount 个不同 Hash · $cloudRows 条任务快照 · LTX 索引 $cloudLtxCount 条")
        Text("电驴：${ed2kCounts.cloudLinks} 个不同链接 · ${ed2kCounts.cloudRows} 条云任务快照")
        Text("电驴已完成永久历史：${ed2kCounts.history} 条",style=MaterialTheme.typography.bodySmall)
        Text("两种协议独立保存，完整同步及增量同步同时读取两种协议。",style=MaterialTheme.typography.bodySmall)
        if(cloudSummary.isNotBlank())Text(cloudSummary,style=MaterialTheme.typography.bodySmall)
        Text(if(cloudTime==0L)"尚未手动同步" else "上次同步："+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(cloudTime)),style=MaterialTheme.typography.bodySmall)
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("优先使用本地历史",Modifier.weight(1f))
            Switch(preferLocal||minimal,{preferLocal=it;index.setPreferLocalHistory(account,it)},enabled=!cloudBusy&&!minimal)
        }
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("自动增量同步云历史",Modifier.weight(1f))
            Switch(autoCloud&&!minimal,{value->
                autoCloud=value;historyPrefs.edit().putBoolean("auto_"+account,value).apply()
                CloudHistoryWorker.schedule(context,account,value)
            },enabled=account.isNotBlank()&&!minimal)
        }
        Text("普通云历史查询自动保存；删除云端任务不会删除本地记录。完整同步分批保留断点，不扫描文件夹；手动增量每类最多3页，后台每类最多1页。",style=MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            TextButton(enabled=!cloudBusy&&account.isNotBlank(),onClick={startCloudSync(true)}){Text("完整同步 / 继续")}
            TextButton(enabled=!cloudBusy&&account.isNotBlank(),onClick={startCloudSync(false)}){Text("增量同步")}
            if(cloudBusy)TextButton(onClick={cloudJob?.cancel()}){Text("暂停")}
        }
        if(cloudBusy)LinearProgressIndicator(modifier=Modifier.fillMaxWidth())
        if(cloudNote.isNotBlank())Text(cloudNote,style=MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        Text("115 磁力 / 电驴索引联动",style=MaterialTheme.typography.titleMedium)
        val savedRoots=historyPrefs.getString("scope_"+account,"").orEmpty().split(",").filter{DirectoryScope.validId(it)&&it!="0"}.distinct()
        Text("同步根目录（${savedRoots.size}）",style=MaterialTheme.typography.titleSmall)
        if(savedRoots.isEmpty())Text("尚未选择文件夹",style=MaterialTheme.typography.bodySmall)
        savedRoots.forEach{cid->
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text(folderNames[cid]?: "目录 $cid")
                    Text("CID: $cid",style=MaterialTheme.typography.bodySmall)
                }
                TextButton(enabled=!busy,onClick={
                    cleanupConfirmation.request("移除同步目录？",(folderNames[cid]?:cid)+"\n仅取消该目录的同步范围，保留网盘文件及永久历史。"){
                    val remaining=historyPrefs.getString("scope_"+account,"").orEmpty().split(",").filter{it.isNotBlank()&&it!=cid}
                    folderNames=folderNames.filterKeys{it in remaining}
                    syncRoots=remaining.joinToString(",")
                    historyPrefs.edit().putString("scope_"+account,syncRoots)
                        .putString("scope_names_"+account,org.json.JSONObject(folderNames).toString()).apply()
                    note="同步范围已更新"
                    }
                }){Text("移除")}
            }
        }
        Button(enabled=!busy&&account.isNotBlank(),onClick={pickerOpen=true}){Text("选择网盘文件夹")}
        TextButton(enabled=!busy,onClick={advancedRoots=!advancedRoots}){Text(if(advancedRoots)"收起手动 CID" else "手动输入 CID（高级）")}
        if(advancedRoots){
            OutlinedTextField(value=syncRoots,onValueChange={syncRoots=it},label={Text("同步根目录 CID（逗号分隔）")},modifier=Modifier.fillMaxWidth(),enabled=!busy)
            TextButton(enabled=account.isNotBlank()&&!busy,onClick={
                val roots=syncRoots.split(Regex("[,，\\s]+")).filter{it.isNotBlank()}.distinct()
                if(roots.any{!DirectoryScope.validId(it)||it=="0"})note="请输入有效的非根目录 CID"
                else {
                    syncRoots=roots.joinToString(",")
                    folderNames=folderNames.filterKeys{it in roots}
                    historyPrefs.edit().putString("scope_"+account,syncRoots)
                        .putString("scope_names_"+account,org.json.JSONObject(folderNames).toString()).apply()
                    note="同步范围已保存"
                }
            }){Text("保存同步目录")}
        }
        if(pickerOpen){
            ScopedRootPicker(account,savedRoots.associateWith{folderNames[it]?: "目录 $it"},onDismiss={pickerOpen=false},
                onSave={chosen->
                    folderNames=chosen.toMap()
                    syncRoots=chosen.keys.joinToString(",")
                    historyPrefs.edit().putString("scope_"+account,syncRoots)
                        .putString("scope_names_"+account,org.json.JSONObject(folderNames).toString()).apply()
                    pickerOpen=false
                    note="已保存 ${chosen.size} 个同步目录"
                    // Saving the selection does not start a manual job; use the explicit sync button.
                })
        }
        HorizontalDivider()
        Text("指定目录同步",style=MaterialTheme.typography.titleSmall)
        val scopedLive=taskProgress?.takeIf{it.scoped&&running}
        val displayedScope=scopedLive?:scopeResult
        val remaining=historyPrefs.getString("scope_queue_"+account,"").orEmpty().split(",").count{it.isNotBlank()}
        Text(when{
            scopePaused->if(scopedLive!=null)"正在暂停，等待当前请求结束" else "已暂停（包括自动目录同步）"
            scopedLive!=null->scopedLive.stage
            displayedScope!=null->displayedScope.stage
            else->"尚未开始手动同步"
        },style=MaterialTheme.typography.bodyMedium)
        if(scopedLive!=null){
            if(scopedLive.total>0){
                LinearProgressIndicator(progress={ (scopedLive.done.toFloat()/scopedLive.total).coerceIn(0f,1f) },modifier=Modifier.fillMaxWidth())
                Text("本轮请求：${scopedLive.done} / ${scopedLive.total}（请求预算，非全量百分比）",style=MaterialTheme.typography.bodySmall)
            }else LinearProgressIndicator(modifier=Modifier.fillMaxWidth())
        }
        displayedScope?.let{p->
            if(p.current.isNotBlank())Text("当前目录："+p.current,style=MaterialTheme.typography.bodySmall)
            Text("本轮已读取 ${p.done} 页 · 已完成目录 ${p.directories} 个 · 待处理 "+(if(scopedLive!=null&&p.pending>=0)p.pending else remaining)+" 个",style=MaterialTheme.typography.bodySmall)
            Text("本轮已检查文件 ${p.files} 个 · 关联核实 ${p.recovered} 条 · 异常 ${p.errors} 次",style=MaterialTheme.typography.bodySmall)
            if(p.reason.isNotBlank())Text(p.reason,style=MaterialTheme.typography.bodySmall)
            if(scopedLive==null&&scopeResultTime>0)Text("最后更新："+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(scopeResultTime)),style=MaterialTheme.typography.bodySmall)
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Button(enabled=enabled&&!busy&&!cloudBusy&&savedRoots.isNotEmpty()&&account.isNotBlank(),onClick={
                scopePaused=false
                historyPrefs.edit().putBoolean("scope_paused_"+account,false).apply()
                scope.launch{enqueue(scopeOnly=true)}
            }){Text(if(remaining>0||scopePaused)"继续同步" else "立即手动同步")}
            TextButton(enabled=scopedLive!=null&&!scopePaused,onClick={
                scopePaused=true
                historyPrefs.edit().putBoolean("scope_paused_"+account,true).apply()
            }){Text("暂停")}
        }
        if(!enabled)Text("请先开启下方磁力索引联动。",style=MaterialTheme.typography.bodySmall)
        Text("手动同步仅检查已选目录，不先读取云下载历史；每轮达到请求上限后保留断点。",style=MaterialTheme.typography.bodySmall)
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("自动同步指定目录",Modifier.weight(1f))
            Switch(scopedAuto&&!minimal,{scopedAuto=it;historyPrefs.edit().putBoolean("scope_auto_"+account,it).apply();MagnetIndexWorker.schedule(context)},enabled=!busy&&!minimal)
        }
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("自动修复磁力与 CID 关联",Modifier.weight(1f))
            Switch(scopedRepair,{scopedRepair=it;historyPrefs.edit().putBoolean("scope_repair_"+account,it).apply()},enabled=!busy)
        }
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("包含子目录",Modifier.weight(1f))
            Switch(recursive,{recursive=it;historyPrefs.edit().putBoolean("scope_recursive_"+account,it).apply()},enabled=!busy)
        }
        OutlinedTextField(minutes,{minutes=it},label={Text("同步间隔（60–1440分钟）")},enabled=!busy,singleLine=true)
        OutlinedTextField(pages,{pages=it},label={Text("每轮目录请求上限（1–24）")},enabled=!busy,singleLine=true)
        OutlinedTextField(delaySeconds,{delaySeconds=it},label={Text("目录请求间隔（3–60秒）")},enabled=!busy,singleLine=true)
        TextButton(enabled=!busy&&account.isNotBlank(),onClick={
            val m=minutes.toIntOrNull();val p=pages.toIntOrNull();val d=delaySeconds.toIntOrNull()
            if(m==null||m !in 60..1440||p==null||p !in 1..24||d==null||d !in 3..60)note="同步参数超出范围"
            else {
                historyPrefs.edit().putInt("scope_minutes_"+account,m).putInt("scope_pages_"+account,p).putInt("scope_delay_"+account,d).apply()
                MagnetIndexWorker.schedule(context)
                note="同步参数已保存"
            }
        }){Text("保存同步参数")}
        Text("保留移出目录的永久磁力历史：开启 · 断点续扫：开启 · 每日范围内补偿校验",style=MaterialTheme.typography.bodySmall)
        TextButton(enabled=!busy&&account.isNotBlank(),onClick={
            cleanupConfirmation.request("重置扫描断点？","下次同步将重新扫描已选目录，永久磁力历史不受影响。"){
            historyPrefs.edit().remove("scope_queue_"+account).remove("scope_seen_"+account).remove("scope_signature_"+account).remove("scope_parents_"+account).remove("scope_full_"+account).remove("scope_page_ids_"+account).apply()
            note="扫描断点已重置，永久磁力历史不受影响"
            }
        }){Text("重置扫描断点")}
        Text("未配置根目录时，仅同步历史，不扫描任何网盘目录。",style=MaterialTheme.typography.bodySmall)
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("允许 YProjectJAV / YJavDB 读取磁力资源及已完成下载历史的 Hash",Modifier.weight(1f))
            Switch(checked=enabled,onCheckedChange={value->
                enabled=value;index.setEnabled(value)
                scope.launch{
                    if(value)withContext(Dispatchers.IO){MagnetIndexWorker.schedule(context)} else withContext(Dispatchers.IO){MagnetIndexWorker.cancel(context)}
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
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("允许 YProjectJAV / YJavDB 读取电驴资源及已完成下载历史",Modifier.weight(1f))
            Switch(ed2kEnabled,{ed2kEnabled=it;ed2k.setEnabled(it)})
        }
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("允许 JavDB115 插件查询已核实电驴及下载历史",Modifier.weight(1f))
            Switch(ed2kBridge,{ed2kBridge=it;ed2k.setBridgeEnabled(it)})
        }
        Text("电驴采用独立 Hash + 文件大小身份；只对准确绑定且近期核实的文件标记当前可用，历史已下载永久保留。关闭授权不会删除记录。",style=MaterialTheme.typography.bodySmall)
        Text("当前已核实：${ed2kCounts.verified} 条电驴",style=MaterialTheme.typography.titleSmall)
        Text("永久历史索引：${ed2kCounts.history} 条电驴",style=MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            TextButton(enabled=!cloudBusy&&account.isNotBlank(),onClick={startCloudSync(false)}){Text("同步最新电驴历史")}
            TextButton(enabled=!cloudBusy&&account.isNotBlank(),onClick={startCloudSync(true)}){Text("恢复电驴历史")}
        }
        Text("电驴与磁力共用云端历史分页，并分别保存；无需重复扫描。",style=MaterialTheme.typography.bodySmall)
        Text("永久历史标记不需要目录扫描。默认后台只读取一页完成任务；实时索引24小时过期。",style=MaterialTheme.typography.bodySmall)
        Text("遇405/429/503暂停，保留已保存的同步断点。",style=MaterialTheme.typography.bodySmall)
        Text("当前已核实："+(if(running&&taskProgress!=null&&taskProgress.stage.isNotBlank())taskProgress.verified else count)+" 条磁力",
            style=MaterialTheme.typography.titleSmall)
        Text("永久历史索引：$historyCount 条磁力",style=MaterialTheme.typography.titleSmall)
        if(enabled&&(busy||manualActive!=null)&&taskProgress?.scoped!=true){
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
            last?.takeIf{!it.progress.stage.startsWith("指定目录")&&!it.progress.stage.startsWith("目录同步")&&!it.progress.stage.startsWith("本轮结束")}?.let{outcome->
                val p=outcome.progress
                Text(p.stage,style=MaterialTheme.typography.titleSmall)
                Text("已核实磁力 ${p.verified} 条 · 目录 ${p.checked} 个 · 未匹配 ${p.unresolved} · 异常 ${p.errors}",style=MaterialTheme.typography.bodySmall)
                if(p.reason.isNotBlank())Text(p.reason,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error)
                Text("上次结束："+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(outcome.time)),style=MaterialTheme.typography.bodySmall)
            }
            if(last==null&&manual.any{it.state==WorkInfo.State.FAILED})Text("重建失败，请检查网络及账号后重试",color=MaterialTheme.colorScheme.error)
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            TextButton(enabled=enabled&&account.isNotBlank()&&!busy,onClick={scope.launch{enqueue(latestHistory=true)}}){Text("同步最新历史")}
            TextButton(enabled=enabled&&account.isNotBlank()&&!busy,onClick={scope.launch{enqueue(historyOnly=true)}}){Text("恢复历史")}

            if(manualActive!=null)TextButton(onClick={scope.launch{withContext(Dispatchers.IO){MagnetIndexWorker.cancelRebuild(context).result.await()};note="手动重建已取消"}}){Text("取消重建")}
        }
        if(note.isNotBlank())Text(note,style=MaterialTheme.typography.bodySmall)
    }
}


/** User-driven directory navigation; no recursive listing or file mutations. */
@Composable
internal fun ScopedRootPicker(account:String,initial:Map<String,String>,onDismiss:()->Unit,onSave:(Map<String,String>)->Unit,single:Boolean=false,allowCreate:Boolean=false){
    val context=LocalContext.current.applicationContext
    val selected=remember(account){mutableStateMapOf<String,String>().apply{putAll(initial)}}
    var trail by remember(account){mutableStateOf(listOf("0" to "我的网盘"))}
    val cid=trail.last().first
    var entries by remember(account,cid){mutableStateOf(emptyList<FileBean>())}
    var offset by remember(account,cid){mutableIntStateOf(0)}
    var total by remember(account,cid){mutableIntStateOf(0)}
    var more by remember(account,cid){mutableStateOf(false)}
    var loading by remember(account,cid){mutableStateOf(true)}
    var error by remember(account,cid){mutableStateOf("")}
    var request by remember(account,cid){mutableIntStateOf(0)}
    var retry by remember(account,cid){mutableIntStateOf(0)}
    var creating by remember(account,cid){mutableStateOf(false)}
    var folderName by remember(account,cid){mutableStateOf("")}
    var createBusy by remember(account,cid){mutableStateOf(false)}
    val pickerScope=rememberCoroutineScope()
    LaunchedEffect(account,cid,request,retry){
        loading=true;error=""
        try{
            check(AccountRuntime.awaitReady()){"账号尚未准备好"}
            val session=SessionGuard.capture(account)
            session.requireValid()
            val access=dagger.hilt.android.EntryPointAccessors.fromApplication(context,CategorySettingsAccess::class.java)
            val page=withContext(Dispatchers.IO){access.categoryFileRepository().getFiles(cid=cid,limit=200,offset=request,fcMix=0)}
            session.requireValid()
            check(page.isSuccess&&DirectoryScope.matches(cid,page.cid,page.path.lastOrNull()?.cid)){"目录响应不一致"}
            val folders=page.fileBeanList.filter{it.fileId.isBlank()&&DirectoryScope.childFolder(cid,it.categoryId,it.parentId)}
            entries=((if(request==0)emptyList() else entries)+folders).distinctBy{it.categoryId}
            offset=request+page.fileBeanList.size
            total=page.count
            more=page.fileBeanList.isNotEmpty()&&offset<total&&offset>request
        }catch(e:CancellationException){throw e}
        catch(e:Exception){error=if(DirectoryRequestGuard.stop(e))"目录接口暂时限流" else "读取目录失败："+LogSafety.errorType(e)}
        finally{loading=false}
    }
    fun toggle(id:String,name:String){if(id in selected)selected.remove(id) else {if(single)selected.clear();selected[id]=name}}
    AlertDialog(onDismissRequest=onDismiss,title={Text(if(single)"选择网盘文件夹" else "选择同步文件夹（${selected.size}）")},
        text={Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(6.dp)){
            Text(trail.joinToString(" / "){it.second},style=MaterialTheme.typography.bodySmall)
            Row(verticalAlignment=Alignment.CenterVertically){
                TextButton(enabled=trail.size>1,onClick={trail=trail.dropLast(1)}){Text("上一级")}
                if(cid!="0")TextButton(onClick={toggle(cid,if(allowCreate)trail.joinToString("/"){it.second} else trail.last().second)}){Text(if(cid in selected)"取消当前目录" else "选择当前目录")}
            }
            if(allowCreate)TextButton(enabled=!loading&&!createBusy,onClick={creating=true}){Text("新建文件夹")}
            if(loading)LinearProgressIndicator(modifier=Modifier.fillMaxWidth())
            if(error.isNotBlank()){
                Text(error,color=MaterialTheme.colorScheme.error)
                TextButton(onClick={retry++},enabled=!loading){Text("重试")}
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max=320.dp)){
                items(entries,key={it.categoryId}){folder->
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Checkbox(folder.categoryId in selected,{toggle(folder.categoryId,if(allowCreate)(trail.map{it.second}+folder.name).joinToString("/") else folder.name)})
                        Column(Modifier.weight(1f).clickable{trail=trail+(folder.categoryId to folder.name)}.padding(vertical=12.dp)){
                            Text(folder.name)
                            Text("进入子目录",style=MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick={trail=trail+(folder.categoryId to folder.name)}){Text("进入")}
                    }
                    HorizontalDivider()
                }
                if(more)item{TextButton(enabled=!loading,onClick={request=offset}){Text("加载更多")}}
            }
            if(entries.isEmpty()&&!loading&&error.isBlank())Text("当前页没有子文件夹")
            if(selected.isNotEmpty()){
                Text("已选目录",style=MaterialTheme.typography.titleSmall)
                LazyColumn(Modifier.heightIn(max=100.dp)){
                    items(selected.entries.toList(),key={it.key}){item->
                        Row(verticalAlignment=Alignment.CenterVertically){
                            Text(item.value,Modifier.weight(1f))
                            TextButton(onClick={selected.remove(item.key)}){Text("移除")}
                        }
                    }
                }
            }
            Text("只读取你打开的目录；不会自动遍历整个网盘。",style=MaterialTheme.typography.bodySmall)
        }},
        confirmButton={TextButton(enabled=UserSessionManager.uid==account&&(!single||selected.size==1),onClick={onSave(selected.toMap())}){Text("保存选择")}},
        dismissButton={TextButton(onClick=onDismiss){Text("取消")}})
    if(creating)AlertDialog(onDismissRequest={if(!createBusy)creating=false},title={Text("新建文件夹")},
        text={OutlinedTextField(folderName,{folderName=it},label={Text("文件夹名称")},singleLine=true)},
        confirmButton={TextButton(enabled=!createBusy&&CloudDirectoryPolicy.validName(folderName.trim()),onClick={
            createBusy=true
            pickerScope.launch{
                try{
                    val session=SessionGuard.capture(account)
                    val access=dagger.hilt.android.EntryPointAccessors.fromApplication(context,CategorySettingsAccess::class.java)
                    val created=access.categoryFileRepository().createFolder(cid,folderName.trim())
                    session.requireValid()
                    check(created.state&&DirectoryScope.childFolder(cid,created.cid,cid)){"创建目录失败"}
                    verifyOfflineFolder(access.categoryFileRepository(),account,created.cid)
                    if(single){selected.clear();selected[created.cid]=folderName.trim()}
                    creating=false;folderName="";request=0;retry++
                }catch(e:CancellationException){throw e}
                catch(e:Exception){error="无法创建或核实目录";creating=false}
                finally{createBusy=false}
            }
        }){Text("创建")}},dismissButton={TextButton(enabled=!createBusy,onClick={creating=false}){Text("取消")}})
}
