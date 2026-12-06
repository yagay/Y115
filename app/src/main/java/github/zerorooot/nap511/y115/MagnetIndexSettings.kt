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
    var javDbBridge by remember { mutableStateOf(index.javDbBridgeEnabled()) }
    var parallelism by remember{mutableIntStateOf(index.scanParallelism())}
    var count by remember{mutableIntStateOf(0)}
    var historyCount by remember{mutableIntStateOf(0)}
    var note by remember{mutableStateOf("")}
    var submitting by remember{mutableStateOf(false)}
    var last by remember{mutableStateOf<MagnetIndex.RebuildOutcome?>(null)}
    val scope=rememberCoroutineScope()
    val account=UserSessionManager.uid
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
    suspend fun enqueue(manualRebuild:Boolean=false){
        submitting=true;note=""
        try{
            withContext(Dispatchers.IO){MagnetIndexWorker.schedule(context,true,manualRebuild)?.result?.await()}
        }catch(e:CancellationException){throw e}
        catch(e:Exception){note="无法启动重建任务："+LogSafety.errorType(e)}
        finally{submitting=false}
    }
    Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text("115 磁力索引联动",style=MaterialTheme.typography.titleMedium)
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
        Text("只共享经核实的磁力 Hash 与状态，不共享账号凭证。实时核实状态24小时过期；已确认的历史记录永久保存。后台复核目录并读取一页完成任务；手动重建按历史任务页数恢复。",style=MaterialTheme.typography.bodySmall)
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("索引并发任务：$parallelism",Modifier.weight(1f))
            TextButton(enabled=!busy&&parallelism>1,onClick={parallelism--;index.setScanParallelism(parallelism)}){Text("−")}
            TextButton(enabled=!busy&&parallelism<IndexScanPolicy.MAX_PARALLELISM,onClick={parallelism++;index.setScanParallelism(parallelism)}){Text("+")}
        }
        Text("不同目录并发读取；同目录顺序分页，遇到限流自动降为单任务。",style=MaterialTheme.typography.bodySmall)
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
            TextButton(enabled=enabled&&account.isNotBlank()&&!busy,onClick={scope.launch{enqueue(false)}}){Text("复核索引")}
            TextButton(enabled=enabled&&account.isNotBlank()&&!busy,onClick={scope.launch{enqueue(true)}}){Text("重建磁力索引")}
            if(manualActive!=null)TextButton(onClick={scope.launch{withContext(Dispatchers.IO){MagnetIndexWorker.cancelRebuild(context).result.await()};note="手动重建已取消"}}){Text("取消重建")}
        }
        if(note.isNotBlank())Text(note,style=MaterialTheme.typography.bodySmall)
    }
}
