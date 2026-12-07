package github.zerorooot.nap511.y115

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.data.repository.SettingsRepository
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.ui.model.SettingUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@EntryPoint
@InstallIn(SingletonComponent::class)
interface CategorySettingsAccess{
    fun categoryFileRepository():FileRepository
    fun categorySettingsRepository():SettingsRepository
}

@Composable
fun TempCategorySettings(uiState:SettingUiState){
    val context=LocalContext.current.applicationContext
    val account=uiState.uid
    val store=remember(context){PreviewStore(context)}
    val scope=rememberCoroutineScope()
    val prefs=remember(context){context.getSharedPreferences("y115_precise_category",0)}
    var useLocal by remember(account){mutableStateOf(prefs.getBoolean("local_"+account,true))}
    var useHistory by remember(account){mutableStateOf(prefs.getBoolean("history_"+account,false))}
    var inspectUnknown by remember(account){mutableStateOf(prefs.getBoolean("inspect_"+account,false))}
    var pages by remember(account){mutableIntStateOf(prefs.getInt("pages_"+account,3).coerceIn(1,20))}
    var busy by remember(account){mutableStateOf(false)}
    var message by remember(account){mutableStateOf("")}
    var plan by remember(account,uiState.cloudLayout()){mutableStateOf<List<PreviewRepository.CategoryRepair>?>(null)}
    var job by remember(account){mutableStateOf<Job?>(null)}
    val layout=uiState.cloudLayout()
    val enabled=uiState.magnetClassifyTemp&&account.isNotBlank()
    var repairStatus by remember(account){mutableStateOf<PreviewRepository.CategoryRepairProgress?>(null)}
    var repairResult by remember(account){mutableStateOf(prefs.getString("repair_result_"+account,"").orEmpty())}
    var applyingRepair by remember(account){mutableStateOf(false)}
    val detailGson=remember{com.google.gson.Gson()}
    val detailType=remember{object:com.google.gson.reflect.TypeToken<List<PreviewRepository.RepairDetail>>(){}.type}
    val detailKey="repair_details_"+account
    val repairDetails=remember(account,layout){
        mutableStateMapOf<String,PreviewRepository.RepairDetail>().apply{
            runCatching{
                if(prefs.getString("repair_details_layout_"+account,null)==layout.toString())
                    detailGson.fromJson<List<PreviewRepository.RepairDetail>>(prefs.getString(detailKey,"[]"),detailType).orEmpty()
                else emptyList()
            }.getOrDefault(emptyList()).forEach{put(it.cid,it)}
        }
    }
    var detailReason by remember(account){mutableStateOf<PreviewRepository.RepairReason?>(null)}
    fun persistDetails(){
        prefs.edit().putString(detailKey,detailGson.toJson(repairDetails.values.toList()))
            .putString("repair_details_layout_"+account,layout.toString()).apply()
    }
    val unknownIds=repairDetails.values.filter{it.reason.unknown}.map{it.cid}.toSet()
    val detailCounts=repairDetails.values.groupingBy{it.reason}.eachCount()

    fun saveRepairResult(value:String){
        repairResult=value
        prefs.edit().putString("repair_result_"+account,value).apply()
    }
    fun start(apply:List<PreviewRepository.CategoryRepair>?=null,onlyUnknown:Boolean=false){
        if(busy||!enabled)return
        val selectedIds=if(onlyUnknown)unknownIds.toSet() else null
        if(selectedIds!=null&&selectedIds.isEmpty())return
        if(apply==null&&!onlyUnknown)repairDetails.clear()
        busy=true
        applyingRepair=apply!=null
        message=""
        repairResult=""
        repairStatus=PreviewRepository.CategoryRepairProgress(
            if(apply==null)"正在准备修复名单" else "正在准备移动",
            total=apply?.distinctBy{it.cid}?.take(30)?.size?:0)
        job=scope.launch{
            try{
                check(kotlinx.coroutines.withTimeoutOrNull(15000L){AccountRuntime.awaitReady()}==true){"账号初始化未完成"}
                val access=EntryPointAccessors.fromApplication(context,CategorySettingsAccess::class.java)
                val service=PreviewRepository(access.categoryFileRepository(),store).apply{this.layout=layout}
                suspend fun blockedReason():String?{
                    val latest=access.categorySettingsRepository().settingUiStateFlow.value
                    return when{
                        latest.uid!=account||UserSessionManager.uid!=account||latest.cloudLayout()!=layout->"账号或目录设置已变化"
                        PreviewUse.busy()->"请关闭播放器或磁力窗口"
                        TransferGuard.active(context,account)->"存在上传或下载传输任务"
                        DirectoryRequestGuard.blocked()->"115目录接口暂时限流"
                        else->null
                    }
                }
                val initialBlock=blockedReason()
                check(initialBlock==null){initialBlock?:"当前无法修复"}
                if(apply==null){
                    val entries=service.previewPreciseCategoryRepair(account,useLocal=useLocal,historyPages=if(useHistory)pages else 0,
                        inspectUnknown=inspectUnknown||onlyUnknown,allowMove={blockedReason()==null},onStatus={repairStatus=it},onlyCids=selectedIds,
                        onDetail={repairDetails[it.cid]=it})
                    val status=repairStatus
                    saveRepairResult((status?.stage?:"检查完成")+"\n"+status?.summary.orEmpty())
                    plan=entries.takeIf{it.isNotEmpty()}
                }else{
                    val moved=service.applyPreciseCategoryRepair(account,apply,allowMove={blockedReason()==null},onStatus={repairStatus=it},onDetail={repairDetails[it.cid]=it})
                    val remaining=(apply.distinctBy{it.cid}.size-30).coerceAtLeast(0)
                    saveRepairResult("本轮已移动 $moved 个目录"+(if(remaining>0)"；另有 $remaining 个候选未进入本轮，请重新生成名单继续" else "")+"\n"+repairStatus?.summary.orEmpty())
                }
            }catch(e:CancellationException){
                saveRepairResult("已停止；已完成的移动和待核实记录保留。\n"+repairStatus?.summary.orEmpty())
                throw e
            }catch(e:Exception){
                val reason=if(DirectoryRequestGuard.stop(e))"目录接口限流或本轮请求预算已用完"
                    else e.message?.take(100)?:LogSafety.errorType(e)
                saveRepairResult("修复暂停：$reason\n"+repairStatus?.summary.orEmpty())
            }finally{persistDetails();busy=false;applyingRepair=false;job=null}
        }
    }
    var converting by remember(account){mutableStateOf(false)}
    var conversionStatus by remember(account){mutableStateOf<PreviewRepository.BatchConversionProgress?>(null)}
    var conversionResult by remember(account){mutableStateOf(prefs.getString("batch_result_"+account,"").orEmpty())}
    fun saveConversionResult(value:String){
        conversionResult=value
        prefs.edit().putString("batch_result_"+account,value).apply()
    }
    fun convertOldBatches(){
        if(busy||account.isBlank())return
        busy=true;converting=true
        conversionResult=""
        conversionStatus=PreviewRepository.BatchConversionProgress("正在准备账号和本地索引")
        job=scope.launch{
            try{
                check(kotlinx.coroutines.withTimeoutOrNull(15000L){AccountRuntime.awaitReady()}==true){"账号初始化未完成"}
                val access=EntryPointAccessors.fromApplication(context,CategorySettingsAccess::class.java)
                val service=PreviewRepository(access.categoryFileRepository(),store).apply{this.layout=layout}
                suspend fun blockedReason():String?{
                    val latest=access.categorySettingsRepository().settingUiStateFlow.value
                    return when{
                        latest.uid!=account||UserSessionManager.uid!=account||latest.cloudLayout()!=layout->"账号或目录设置已变化"
                        PreviewUse.busy()->"请关闭播放器和磁力窗口"
                        TransferGuard.active(context,account)->"存在上传或下载传输任务"
                        DirectoryRequestGuard.blocked()->"115目录接口暂时限流"
                        else->null
                    }
                }
                val initialBlock=blockedReason()
                check(initialBlock==null){initialBlock?:"当前无法转换"}
                service.convertHistoricalBatches(account,maxRecords=20,allowMove={blockedReason()==null},
                    onStatus={conversionStatus=it})
                val status=conversionStatus
                if(status!=null){
                    val reason=if(status.paused)blockedReason()?.let{"；原因：$it"}.orEmpty() else ""
                    saveConversionResult(status.stage+reason+"\n"+status.summary)
                }
            }catch(e:CancellationException){
                saveConversionResult("已停止转换，已完成的移动和转换记录保留。\n"+conversionStatus?.summary.orEmpty())
                throw e
            }catch(e:Exception){
                val reason=if(DirectoryRequestGuard.stop(e))"目录接口限流或本轮预算已用完，稍后继续"
                    else e.message?.take(100)?:LogSafety.errorType(e)
                saveConversionResult("转换暂停：$reason\n"+conversionStatus?.summary.orEmpty())
            }finally{busy=false;converting=false;job=null}
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        Text("批量下载目录转换",style=MaterialTheme.typography.titleSmall)
        Text("新批次完成后自动拆分。旧批次按本地历史定位，不下载文件、不扫描整个网盘；每轮最多20个。",style=MaterialTheme.typography.bodySmall)
        TextButton(onClick={convertOldBatches()},enabled=!busy&&account.isNotBlank()){Text("转换旧批次 / 继续")}
        if(converting){
            val status=conversionStatus
            Text(status?.stage?:"正在准备转换",style=MaterialTheme.typography.bodyMedium)
            val denominator=if((status?.limit?:0)>0)status?.limit?:0 else status?.total?:0
            val numerator=if((status?.limit?:0)>0)status?.processed?:0 else status?.inspected?:0
            if(denominator>0){
                LinearProgressIndicator(progress={ (numerator.toFloat()/denominator).coerceIn(0f,1f) },modifier=Modifier.fillMaxWidth())
                Text("当前阶段：$numerator / $denominator",style=MaterialTheme.typography.labelMedium)
            }else LinearProgressIndicator(modifier=Modifier.fillMaxWidth())
            status?.let{
                Text(it.summary,style=MaterialTheme.typography.bodySmall)
                if(it.current.isNotBlank())Text("当前磁力："+it.current,style=MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick={job?.cancel()}){Text("停止转换")}
        }
        if(conversionResult.isNotBlank())Text(conversionResult,style=MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        Text("旧任务不再后台自动扫描。可在临时目录的文件夹菜单直接分类。",style=MaterialTheme.typography.bodySmall)
        Text("精准历史分类修复",style=MaterialTheme.typography.titleSmall)
        Row(verticalAlignment=Alignment.CenterVertically){
            Checkbox(useLocal,{useLocal=it;prefs.edit().putBoolean("local_"+account,it).apply()},enabled=!busy)
            Text("使用本地磁力索引")
        }
        Row(verticalAlignment=Alignment.CenterVertically){
            Checkbox(useHistory,{useHistory=it;prefs.edit().putBoolean("history_"+account,it).apply()},enabled=!busy)
            Text("补充查询云下载历史")
        }
        if(useHistory)Row(verticalAlignment=Alignment.CenterVertically){
            Text("历史页数：$pages",Modifier.weight(1f))
            listOf(1,3,5,10,20).forEach{n->
                TextButton(enabled=!busy,onClick={pages=n;prefs.edit().putInt("pages_"+account,n).apply()}){Text(n.toString())}
            }
        }
        Row(verticalAlignment=Alignment.CenterVertically){
            Checkbox(inspectUnknown,{inspectUnknown=it;prefs.edit().putBoolean("inspect_"+account,it).apply()},enabled=!busy)
            Text("检查未知文件夹内容")
        }
        Text("仅修复有 LTX 正面证据的已完成任务；跳过手动分类。预览默认不访问网盘，每批最多30个目录。",style=MaterialTheme.typography.bodySmall)
        TextButton(onClick={start()},enabled=enabled&&!busy&&(useLocal||useHistory||inspectUnknown)){Text("生成修复名单")}
        if(unknownIds.isNotEmpty()){
            TextButton(onClick={start(onlyUnknown=true)},enabled=enabled&&!busy){Text("仅核实未知任务（${unknownIds.size}）")}
            Text("仅重新检查上次待核实的任务，包含最多30个指定目录内容检查；云历史仍按上方开关。",style=MaterialTheme.typography.bodySmall)
        }
        if(busy&&!converting){
            val status=repairStatus
            Text(if(applyingRepair)"正在执行分类移动" else "正在生成修复名单",style=MaterialTheme.typography.titleSmall)
            Text(status?.stage?:"正在准备",style=MaterialTheme.typography.bodyMedium)
            val history=(status?.historyPages?:0)>0
            val denominator=if(history)status?.historyPages?:0 else status?.total?:0
            val numerator=if(history)status?.historyPage?:0 else status?.processed?:0
            if(denominator>0){
                LinearProgressIndicator(progress={ (numerator.toFloat()/denominator).coerceIn(0f,1f) },modifier=Modifier.fillMaxWidth())
                Text((if(history)"历史页数：" else "当前阶段：")+"$numerator / $denominator",style=MaterialTheme.typography.labelMedium)
            }else LinearProgressIndicator(modifier=Modifier.fillMaxWidth())
            status?.let{
                Text(it.summary,style=MaterialTheme.typography.bodySmall)
                if(it.current.isNotBlank())Text("当前任务："+it.current,style=MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick={job?.cancel()}){Text(if(applyingRepair)"停止移动" else "停止检查")}
        }
        if(repairResult.isNotBlank())Text(repairResult,style=MaterialTheme.typography.bodySmall)
        if(detailCounts.isNotEmpty()){
            Text("任务最近检查结果（点击查看明细）",style=MaterialTheme.typography.titleSmall)
            PreviewRepository.RepairReason.entries.forEach{reason->
                val count=detailCounts[reason]?:0
                if(count>0)TextButton(onClick={detailReason=reason}){Text("${reason.label}：$count")}
            }
        }
    }
    detailReason?.let{reason->
        val details=repairDetails.values.filter{it.reason==reason}.sortedBy{it.name}
        AlertDialog(onDismissRequest={detailReason=null},title={Text("${reason.label}（${details.size}）")},
            text={LazyColumn(Modifier.heightIn(max=380.dp)){
                items(details,key={it.cid}){entry->
                    Column(Modifier.fillMaxWidth().padding(vertical=7.dp)){
                        Text(entry.name,style=MaterialTheme.typography.bodyMedium)
                        Text("CID："+entry.cid,style=MaterialTheme.typography.bodySmall)
                        Text("Hash："+entry.hash,style=MaterialTheme.typography.bodySmall)
                        Text(reason.label,style=MaterialTheme.typography.labelSmall)
                        entry.explanation?.takeIf{it.isNotBlank()}?.let{Text(it,style=MaterialTheme.typography.bodySmall)}
                    }
                    HorizontalDivider()
                }
            }},confirmButton={TextButton(onClick={detailReason=null}){Text("关闭")}})
    }
    plan?.let{entries->
        AlertDialog(onDismissRequest={plan=null},title={Text("确认分类移动")},
            text={Column{
                Text("候选 ${entries.size} 个任务；本次最多核实并移动30个，未核实项保留原位。")
                LazyColumn(Modifier.heightIn(max=320.dp)){items(entries.take(30)){entry->
                    Text("${entry.evidence} → ${entry.target}",Modifier.padding(vertical=4.dp))
                }}
            }},
            confirmButton={TextButton(enabled=entries.isNotEmpty()&&!busy,onClick={plan=null;start(entries)}){Text("确认批量移动")}},
            dismissButton={TextButton(onClick={plan=null}){Text("取消")}})
    }
}
