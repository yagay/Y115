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
import github.zerorooot.nap511.data.model.FileBean
import github.zerorooot.nap511.data.repository.FileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.lifecycle.repeatOnLifecycle

/** A snapshot of the explicit multi-selection, never a new cloud-download batch. */
internal data class BatchCategoryRequest(
    val account:String,val parentCid:String,val layout:CloudDirectoryLayout,
    val folders:List<FileBean>,val excluded:Int,val nested:Boolean=false
)
internal enum class BatchCategoryScope(val label:String){
    SELECTED("仅检测已选择文件夹"),ALL("检测当前目录全部文件夹"),MISSING("补充检测遗漏（跳过同目录同分类方式已检查项目）")
}
private enum class BatchCategoryTarget(val label:String,val category:String?){
    LTX("移动到 LTX",TempCategoryPolicy.LTX),
    OTHER("移动到其他",TempCategoryPolicy.OTHER),
    AUTO("自动检测分类（磁力名称、文件身份及子目录）",null)
}
@Composable
internal fun BatchCategoryDialog(
    request:BatchCategoryRequest,repository:FileRepository,stillCurrent:()->Boolean,
    onDismiss:()->Unit,onFinished:()->Unit
){
    val context=LocalContext.current.applicationContext
    var target by remember(request){mutableStateOf(BatchCategoryTarget.AUTO)}
    var notice by remember(request){mutableStateOf("")}
    var recheckManual by remember(request){mutableStateOf(true)}
    var scope by remember(request){mutableStateOf(if(request.folders.isEmpty())BatchCategoryScope.ALL else BatchCategoryScope.SELECTED)}
    val folders=request.folders.distinctBy{it.categoryId}
    AlertDialog(onDismissRequest=onDismiss,title={Text("批量重新分类")},text={
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("已选择 ${folders.size} 个任务文件夹")
            if(request.excluded>0)Text("另有 ${request.excluded} 个普通文件或未加载选项；可选择整个目录重新读取")
            BatchCategoryScope.entries.forEach{choice->
                Row(verticalAlignment=Alignment.CenterVertically){RadioButton(scope==choice,{scope=choice},enabled=choice!=BatchCategoryScope.SELECTED||folders.isNotEmpty());Text(choice.label)}
            }
            if(scope!=BatchCategoryScope.SELECTED)Text("先完整分页读取当前目录，再开始分类；不会递归扫描整个网盘。")
            BatchCategoryTarget.entries.forEach{choice->
                Row(verticalAlignment=Alignment.CenterVertically){RadioButton(target==choice,{target=choice});Text(choice.label)}
            }
            if(target==BatchCategoryTarget.AUTO)Row(verticalAlignment=Alignment.CenterVertically){
                Checkbox(checked=recheckManual,onCheckedChange={recheckManual=it});Text("重新检测手动分类的文件夹（仅有明确 LTX 证据时改类）")
            }
            Text("使用独立前台服务顺序分类，可缩小窗口、切换其他应用；通知栏显示进度。")
            if(scope==BatchCategoryScope.SELECTED)LazyColumn(Modifier.heightIn(max=120.dp)){items(folders,key={it.categoryId}){Text(it.name,Modifier.padding(vertical=3.dp))}}
            if(notice.isNotBlank())Text(notice)
        }
    },confirmButton={TextButton(onClick={
        if(!stillCurrent()){notice="账号或当前目录已变化";return@TextButton}
        try{
            val job=CategoryJobs(context).submit(request,target.category,scope,recheckManual&&target==BatchCategoryTarget.AUTO)
            if(job==null){notice="没有可登记的文件夹，或当前目录已有未结束任务";return@TextButton}
            CategoryForegroundService.start(context,request.account)
            onFinished()
            onDismiss()
        }catch(e:Exception){notice=e.message?.take(180)?:"任务登记失败"}
    }){Text("开始分类")}},dismissButton={TextButton(onClick=onDismiss){Text("取消")}})
}

private fun categoryState(job:CategoryJob)=when(job.state){
    "queued"->"等待";"running"->"分类中";"paused"->"已暂停";"cancelled"->"已取消";"review"->"有未完成项目"
    else->if(job.unresolved>0||job.remaining>0)"有未完成项目" else "本轮结束"
}
private fun categoryCounts(job:CategoryJob)="实际移动 ${job.results.count{it.status=="moved"}} · 已在目标 ${job.results.count{it.status=="already"}} · 已展开容器 ${job.results.count{it.status=="expanded"||it.status=="container_pending"}} · 旧版确认 ${job.results.count{it.status=="success"}} · 跳过 ${job.results.count{it.status=="skipped"&&!it.needsReview}} · 待磁力/视频归档 ${job.results.count{it.status=="archive_pending"}} · 其他待核实 ${job.unresolved-job.results.count{it.status=="archive_pending"}} · 未检查 ${job.remaining}"

@Composable
private fun CategoryJobProgress(job:CategoryJob,store:CategoryJobs,details:Boolean=false){
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
        Text(categoryState(job),style=MaterialTheme.typography.titleSmall)
        if(job.discovering){
            val scan=job.discovery!!
            LinearProgressIndicator(progress={scan.offset.toFloat()/(scan.total?:1).coerceAtLeast(1)},modifier=Modifier.fillMaxWidth())
            Text("读取目录清单 ${scan.offset}/${scan.total?.toString()?:"?"} · 尚未开始移动")
        }else{
            LinearProgressIndicator(progress={job.results.size.toFloat()/job.folders.size.coerceAtLeast(1)},modifier=Modifier.fillMaxWidth())
            Text("已检查 ${job.results.size}/${job.folders.size}（已登记文件夹）")
        }
        job.discovery?.let{scan->
            Text("目录文件夹 ${scan.offset-scan.files} · 普通文件 ${scan.files} · 登记 ${job.folders.size}",style=MaterialTheme.typography.bodySmall)
            Text("已检查过 ${scan.previouslyChecked} · 旧版排除 ${scan.excluded} · 其他任务占用 ${scan.occupied} · 无效CID ${scan.invalid}",style=MaterialTheme.typography.bodySmall)
        }
        job.registration?.let{reg->Text("原选择 ${reg.requested} · 普通文件或未加载 ${reg.excluded} · 重复 ${reg.duplicate} · 无效CID ${reg.invalid} · 其他任务占用 ${reg.occupied}",style=MaterialTheme.typography.bodySmall)}
        Text(categoryCounts(job),style=MaterialTheme.typography.bodySmall)
        if(job.current.isNotBlank())Text("当前："+job.current,style=MaterialTheme.typography.bodySmall)
        if(job.notice.isNotBlank())Text(job.notice,style=MaterialTheme.typography.bodySmall)
        job.archiveTotal?.let{total->
            Text("当前目录视频归档：${job.archiveDone?:0}/$total")
            LinearProgressIndicator(progress={(job.archiveDone?:0).toFloat()/total.coerceAtLeast(1)},modifier=Modifier.fillMaxWidth())
        }
        Row{
            if(!job.terminal){
                TextButton(onClick={store.control(job.account,job.id,if(job.state=="paused")"queued" else "paused")}){Text(if(job.state=="paused"){if(job.discovery?.restartRequired==true)"重新读取目录" else "继续"} else "暂停")}
                TextButton(onClick={store.control(job.account,job.id,"cancelled")}){Text("停止")}
            }
            if(!job.active&&(job.unresolved>0||job.remaining>0))TextButton(onClick={store.retryUnresolved(job.account,job.id)}){Text("重试未完成")}
        }
        if(job.terminal)TextButton(onClick={store.supplement(job.account,job.id)}){Text("补充检测遗漏文件夹")}
        if(!job.active&&job.layout.archiveLtx&&job.category!=TempCategoryPolicy.OTHER&&job.results.any{it.status in listOf("success","moved","already","archive_pending")||it.status=="skipped"&&it.message.contains("已在 LTX")}){
            TextButton(onClick={store.recheckArchive(job.account,job.id)}){Text("复核已有 LTX 视频归档")}
        }
        if(details)LazyColumn(Modifier.heightIn(max=260.dp)){
            items(job.folders,key={it.cid}){folder->
                val result=job.results.firstOrNull{it.cid==folder.cid}
                Text(folder.name,style=MaterialTheme.typography.bodyMedium)
                Text(result?.message?:if(job.currentCid==folder.cid)"正在核实" else "未检查",style=MaterialTheme.typography.bodySmall)
                HorizontalDivider()
            }
        }
    }
}

/** Main-screen progress window; the independent foreground service owns execution. */
@Composable
fun CategoryForegroundHost(account:String,modifier:Modifier=Modifier){
    if(account.isBlank())return
    val context=LocalContext.current.applicationContext
    val owner=androidx.lifecycle.compose.LocalLifecycleOwner.current
    val store=remember(context){CategoryJobs(context)}
    val revision by CategoryJobs.changes.collectAsState()
    val opened by CategoryJobs.opened.collectAsState()
    val jobs=remember(account,revision){store.list(account)}
    var selected by remember(account){mutableStateOf<String?>(null)}
    var expanded by remember(account){mutableStateOf(false)}
    LaunchedEffect(account,opened){
        if(opened!=null&&store.list(account).any{it.id==opened}){selected=opened;expanded=true}
    }
    LaunchedEffect(account,owner){
        withContext(Dispatchers.IO){CategoryJobs.retireLegacy(context,account)}
        owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED){
            if(store.list(account).any{it.active})CategoryForegroundService.start(context,account)
            // A lifecycle transition never cancels the service. Only observe the next resume.
            kotlinx.coroutines.awaitCancellation()
        }
    }
    val job=jobs.firstOrNull{it.id==selected}?:jobs.lastOrNull{it.active}?:return
    if(expanded){
        AlertDialog(onDismissRequest={expanded=false},title={Text("批量分类进度")},text={
            CategoryJobProgress(job,store,details=true)
        },confirmButton={TextButton(onClick={expanded=false}){Text("缩小窗口")}},
            dismissButton={if(job.terminal)TextButton(onClick={expanded=false;selected=null;CategoryJobs.opened.value=null}){Text("关闭")}})
    }else{
        ElevatedCard(modifier=modifier,onClick={selected=job.id;expanded=true}){
            Column(Modifier.padding(horizontal=12.dp,vertical=8.dp)){
                Text("批量分类 · "+categoryState(job),style=MaterialTheme.typography.labelMedium)
                Text(if(job.discovering)"读取目录 ${job.discovery?.offset}/${job.discovery?.total?:"?"}" else "${job.results.size}/${job.folders.size} · 待核实 ${job.unresolved}",style=MaterialTheme.typography.bodySmall)
                LinearProgressIndicator(progress={job.results.size.toFloat()/job.folders.size.coerceAtLeast(1)},modifier=Modifier.width(120.dp))
            }
        }
    }
}

@Composable
fun CategoryBackgroundTasks(account:String){
    val context=LocalContext.current.applicationContext
    val store=remember(context){CategoryJobs(context)}
    val revision by CategoryJobs.changes.collectAsState()
    val jobs=remember(account,revision){store.list(account)}
    var detail by remember(account){mutableStateOf<String?>(null)}
    Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        Text("批量分类任务",style=MaterialTheme.typography.titleSmall)
        Text("独立前台服务执行，切换应用不中断；可继续或重试未完成目录。",style=MaterialTheme.typography.bodySmall)
        if(jobs.isEmpty())Text("暂无任务",style=MaterialTheme.typography.bodySmall)
        jobs.take(20).forEach{job->
            Text(categoryState(job)+" · "+job.results.size+"/"+job.folders.size)
            Text(categoryCounts(job),style=MaterialTheme.typography.bodySmall)
            TextButton(onClick={detail=job.id}){Text("查看明细与操作")}
            HorizontalDivider()
        }
    }
    jobs.firstOrNull{it.id==detail}?.let{job->
        AlertDialog(onDismissRequest={detail=null},title={Text("批量分类任务")},text={CategoryJobProgress(job,store,details=true)},
            confirmButton={TextButton(onClick={detail=null}){Text("关闭")}})
    }
}
