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

/** A snapshot of the explicit multi-selection, never a new cloud-download batch. */
internal data class BatchCategoryRequest(
    val account:String,val parentCid:String,val layout:CloudDirectoryLayout,
    val folders:List<FileBean>,val excluded:Int
)
private enum class BatchCategoryTarget(val label:String,val category:String?){
    LTX("移动到 LTX",TempCategoryPolicy.LTX),
    OTHER("移动到其他",TempCategoryPolicy.OTHER),
    AUTO("自动分类（仅 LTX）",null)
}
@Composable
internal fun BatchCategoryDialog(
    request:BatchCategoryRequest,repository:FileRepository,stillCurrent:()->Boolean,
    onDismiss:()->Unit,onFinished:()->Unit
){
    val context=LocalContext.current.applicationContext
    var target by remember(request){mutableStateOf(BatchCategoryTarget.AUTO)}
    var notice by remember(request){mutableStateOf("")}
    val folders=request.folders.distinctBy{it.categoryId}
    AlertDialog(onDismissRequest=onDismiss,title={Text("批量重新分类")},text={
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("已选择 ${folders.size} 个任务文件夹")
            if(request.excluded>0)Text("另有 ${request.excluded} 项将跳过")
            BatchCategoryTarget.entries.forEach{choice->
                Row(verticalAlignment=Alignment.CenterVertically){RadioButton(target==choice,{target=choice});Text(choice.label)}
            }
            Text("确认后加入后台任务，离开页面不会停止。可在 Y115 专属设置中查看进度、暂停、继续或取消。")
            LazyColumn(Modifier.heightIn(max=150.dp)){items(folders,key={it.categoryId}){Text(it.name,Modifier.padding(vertical=3.dp))}}
            if(notice.isNotBlank())Text(notice)
        }
    },confirmButton={TextButton(onClick={
        if(!stillCurrent()){notice="账号或当前目录已变化";return@TextButton}
        try{
            val job=CategoryJobs(context).submit(request,target.category)
            if(job==null){notice="所选目录已在后台队列中";return@TextButton}
            CategoryJobs.schedule(context,request.account)
            onFinished()
            onDismiss()
        }catch(e:Exception){notice=e.message?.take(180)?:"任务登记失败"}
    }){Text("后台执行")}},dismissButton={TextButton(onClick=onDismiss){Text("取消")}})
}

@Composable
fun CategoryBackgroundTasks(account:String){
    val context=LocalContext.current.applicationContext
    val store=remember(context){CategoryJobs(context)}
    var jobs by remember(account){mutableStateOf(store.list(account))}
    var detail by remember(account){mutableStateOf<String?>(null)}
    var scheduler by remember(account){mutableStateOf("")}
    LaunchedEffect(account){
        runCatching{CategoryJobs.recover(context,account)}
        while(true){
            jobs=store.list(account)
            if(jobs.any{it.active})scheduler=runCatching{CategoryJobs.schedulerState(context,account)}.getOrDefault("无法读取调度状态") else scheduler=""
            delay(1500)
        }
    }
    Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        Text("批量分类后台任务",style=MaterialTheme.typography.titleSmall)
        if(jobs.isEmpty())Text("暂无任务",style=MaterialTheme.typography.bodySmall)
        if(scheduler.isNotBlank())Text("后台调度：$scheduler",style=MaterialTheme.typography.bodySmall)
        if(scheduler=="未运行"&&jobs.any{it.active})TextButton(onClick={CategoryJobs.schedule(context,account)}){Text("恢复后台分类")}
        jobs.take(20).forEach{job->
            Text("批量重新分类 · "+when(job.state){"queued"->"等待";"running"->"处理中";"paused"->"暂停";"cancelled"->"已取消";else->"完成"})
            LinearProgressIndicator(progress={job.results.size.toFloat()/job.folders.size.coerceAtLeast(1)},modifier=Modifier.fillMaxWidth())
            Text("已处理 ${job.results.size}/${job.folders.size} · 成功 ${job.results.count{it.status=="success"}} · 跳过 ${job.results.count{it.status=="skipped"}} · 失败 ${job.results.count{it.status=="failed"}}",style=MaterialTheme.typography.bodySmall)
            if(job.current.isNotBlank())Text(job.current,style=MaterialTheme.typography.bodySmall)
            if(job.notice.isNotBlank())Text(job.notice,style=MaterialTheme.typography.bodySmall)
            Row{
                if(!job.terminal){
                    TextButton(onClick={store.control(account,job.id,if(job.state=="paused")"queued" else "paused");jobs=store.list(account)}){Text(if(job.state=="paused")"继续" else "暂停")}
                    TextButton(onClick={store.control(account,job.id,"cancelled");jobs=store.list(account)}){Text("取消")}
                }
                TextButton(onClick={detail=job.id}){Text("明细")}
            }
            HorizontalDivider()
        }
    }
    jobs.firstOrNull{it.id==detail}?.let{job->
        AlertDialog(onDismissRequest={detail=null},title={Text("任务明细")},text={
            LazyColumn(Modifier.heightIn(max=400.dp)){items(job.results,key={it.cid}){r->Text(r.name+" · "+r.message,Modifier.padding(vertical=5.dp))}}
        },confirmButton={TextButton(onClick={detail=null}){Text("关闭")}})
    }
}
