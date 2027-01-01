package github.zerorooot.nap511.y115

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.util.copy

@Composable
fun OfflineUrlTaskCard(row:OfflineUrlItem,showCategory:Boolean,downloaded:Boolean,
    onOpen:()->Unit,onCopy:()->Unit,onRecheck:()->Unit,onRetry:()->Unit,onRemove:()->Unit,onChangeTarget:()->Unit){
    var menu by remember(row.key){mutableStateOf(false)}
    val protocol=row.protocolLabel
    Card(Modifier.fillMaxWidth()){
        Column(Modifier.padding(12.dp)){
            Row(Modifier.fillMaxWidth()){
                Text(row.title,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                Box{
                    TextButton(onClick={menu=true}){Text("更多")}
                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                        if(!row.seedSubmission)DropdownMenuItem(text={Text("复制原始链接")},onClick={menu=false;onCopy()})
                        if(row.state!=OfflineUrlState.QUEUED)
                            DropdownMenuItem(text={Text("重新核实云端任务")},onClick={menu=false;onRecheck()})
                        if(row.mayRetry)
                            DropdownMenuItem(text={Text(if(row.duplicateNeedsDecision)"重新下载" else "重新提交")},onClick={menu=false;onRetry()})
                        if(!row.seedSubmission&&row.state in listOf(OfflineUrlState.QUEUED,OfflineUrlState.FAILED))
                            DropdownMenuItem(text={Text("更改目标目录")},onClick={menu=false;onChangeTarget()})
                        if(row.state in listOf(OfflineUrlState.QUEUED,OfflineUrlState.COMPLETED,OfflineUrlState.FAILED))
                            DropdownMenuItem(text={Text(if(row.state==OfflineUrlState.QUEUED)"取消尚未提交的任务" else "移除本地记录")},onClick={menu=false;onRemove()})
                    }
                }
            }
            Text(protocol+" · "+(if(row.state==OfflineUrlState.COMPLETED)"云端已完成" else if(row.duplicateNeedsDecision)"任务已存在（10008）" else row.state.label)+
                (if(showCategory)row.category?.let{" · "+it}.orEmpty() else ""))
            if(row.seedSubmission)Text("所选种子文件 · 重新提交需重新选择种子",style=MaterialTheme.typography.bodySmall)
            if(downloaded)Text("本地已下载历史",style=MaterialTheme.typography.bodySmall)
            row.progress?.let{percent->
                LinearProgressIndicator(progress={percent/100f},modifier=Modifier.fillMaxWidth())
                Text("$percent%")
            }
            if(row.detail.isNotBlank()&&!(row.duplicateNeedsDecision&&row.detail.contains("10008")))Text(row.detail,style=MaterialTheme.typography.bodySmall)
            if(row.state==OfflineUrlState.COMPLETED){
                Text("云端完成不代表文件当前可用",style=MaterialTheme.typography.bodySmall)
                Button(onClick=onOpen,modifier=Modifier.fillMaxWidth()){Text("核实并打开下载文件")}
            }else if(row.state==OfflineUrlState.VERIFY)TextButton(onClick=onRecheck){Text("查看云端任务状态")}
        }
    }
}

@Composable
fun OfflineRuleSettings(json:String,onSave:(String)->Unit){
    val rules=remember(json){offlineRules(json)}
    var editing by remember{mutableStateOf<Int?>(null)}
    Column(Modifier.fillMaxWidth().padding(16.dp)){
        Text("自定义离线分类规则",style=MaterialTheme.typography.titleMedium)
        Text("按列表顺序匹配名称及已知大小，提交到指定文件夹 CID。已有任务保留原目录。",style=MaterialTheme.typography.bodySmall)
        rules.forEachIndexed{index,rule->
            Row(Modifier.fillMaxWidth()){
                TextButton(onClick={editing=index},modifier=Modifier.weight(1f)){Text(rule.name)}
                Switch(checked=rule.enabled,onCheckedChange={enabled->
                    onSave(com.google.gson.Gson().toJson(rules.mapIndexed{i,r->if(i==index)r.copy(enabled=enabled) else r}))
                })
            }
        }
        TextButton(onClick={editing=-1}){Text("添加分类规则")}
    }
    editing?.let{index->
        val old=rules.getOrNull(index)
        var name by remember(index){mutableStateOf(old?.name.orEmpty())}
        var keywords by remember(index){mutableStateOf(old?.keywords.orEmpty())}
        var cid by remember(index){mutableStateOf(old?.targetCid.orEmpty())}
        var min by remember(index){mutableStateOf((old?.minMb?:0).toString())}
        var max by remember(index){mutableStateOf((old?.maxMb?:0).toString())}
        var route by remember(index){mutableStateOf(old?.routeOnSubmit?:true)}
        var move by remember(index){mutableStateOf(old?.moveOnCompletion?:true)}
        val candidate=OfflineClassificationRule(name.trim(),keywords.trim(),cid.trim(),old?.enabled?:true,min.toIntOrNull()?:-1,max.toIntOrNull()?:-1,route,move)
        AlertDialog(onDismissRequest={editing=null},title={Text("分类规则")},text={
            Column(verticalArrangement=Arrangement.spacedBy(4.dp)){
                OutlinedTextField(name,{name=it},label={Text("分类名称")},singleLine=true)
                OutlinedTextField(keywords,{keywords=it},label={Text("关键词（逗号分隔）")})
                OutlinedTextField(cid,{cid=it},label={Text("下载目标文件夹 CID")},singleLine=true)
                OutlinedTextField(min,{min=it},label={Text("最小 MB（0 不限）")},singleLine=true)
                OutlinedTextField(max,{max=it},label={Text("最大 MB（0 不限）")},singleLine=true)
                Row(Modifier.fillMaxWidth()){Text("提交前分类",Modifier.weight(1f));Switch(route,{route=it})}
                Row(Modifier.fillMaxWidth()){Text("完成后自动移动",Modifier.weight(1f));Switch(move,{move=it})}
                if(old!=null)TextButton(onClick={
                    onSave(com.google.gson.Gson().toJson(rules.filterIndexed{i,_->i!=index}));editing=null
                }){Text("删除规则")}
            }
        },confirmButton={TextButton(enabled=candidate.valid(),onClick={
            val next=rules.toMutableList()
            if(index<0)next.add(candidate) else next[index]=candidate
            onSave(com.google.gson.Gson().toJson(next));editing=null
        }){Text("保存")}},dismissButton={TextButton(onClick={editing=null}){Text("取消")}})
    }
}
