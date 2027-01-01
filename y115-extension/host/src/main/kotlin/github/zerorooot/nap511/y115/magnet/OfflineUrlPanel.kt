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
fun OfflineUrlPanel(account:String,modifier:Modifier=Modifier,showCategory:Boolean=true){
    val context=LocalContext.current
    val queue=remember(context){OfflineUrlQueue(context)}
    val version by OfflineUrlQueue.changes.collectAsState()
    val rows=remember(account,version){queue.items(account)}
    LaunchedEffect(account){
        while(account.isNotBlank()&&UserSessionManager.uid==account){
            if(queue.items(account).any{it.state==OfflineUrlState.VERIFY||it.state==OfflineUrlState.DOWNLOADING||it.classificationPending})
                OfflineUrlQueue.schedule(context,account)
            kotlinx.coroutines.delay(30_000)
        }
    }
    var filter by remember(account){mutableStateOf<OfflineUrlState?>(null)}
    var protocolFilter by remember(account){mutableStateOf<OfflineProtocol?>(null)}
    var protocolMenu by remember(account){mutableStateOf(false)}
    val protocolRows=rows.filter{protocolFilter==null||OfflineLink.parse(it.link)?.protocol==protocolFilter}
    val historyVersion by Ed2kHistory.changes.collectAsState()
    val downloaded by produceState(emptySet<String>(),account,historyVersion){
        value=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){
            Ed2kHistory.get(context).restoreQueue(account,queue.items(account))
            Ed2kHistory.get(context).entries(account).map{it.key}.toSet()
        }
    }
    var retry by remember(account){mutableStateOf<OfflineUrlItem?>(null)}
    var menu by remember(account){mutableStateOf<String?>(null)}
    Column(modifier){
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Text("共 ${rows.size} 个链接任务")
            TextButton(onClick={OfflineUrlQueue.schedule(context,account)}){Text("刷新云端状态")}
        }
        val choices=listOf(null)+OfflineUrlState.entries
        Row(Modifier.fillMaxWidth()){
            Box{
                TextButton(onClick={protocolMenu=true}){Text(protocolFilter?.name?:"全部协议")}
                DropdownMenu(expanded=protocolMenu,onDismissRequest={protocolMenu=false}){
                    (listOf<OfflineProtocol?>(null)+OfflineProtocol.entries).forEach{p->
                        DropdownMenuItem(text={Text(p?.name?:"全部协议")},onClick={protocolFilter=p;protocolMenu=false})
                    }
                }
            }
            var filterMenu by remember{mutableStateOf(false)}
            TextButton(onClick={filterMenu=true}){Text("筛选："+(filter?.label?:"全部"))}
            DropdownMenu(expanded=filterMenu,onDismissRequest={filterMenu=false}){
                choices.forEach{f->DropdownMenuItem(text={Text((f?.label?:"全部")+" (${protocolRows.count{f==null||it.state==f}})")},onClick={filter=f;filterMenu=false})}
            }
        }
        LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)){
            items(protocolRows.filter{filter==null||it.state==filter}.asReversed(),key={it.key}){row->
                val protocol=OfflineLink.parse(row.link)?.protocol?.name.orEmpty()
                Card(Modifier.fillMaxWidth()){
                    Column(Modifier.padding(12.dp)){
                        Row(Modifier.fillMaxWidth()){
                            Text(row.title,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                            Box{
                                TextButton(onClick={menu=row.key}){Text("更多")}
                                DropdownMenu(expanded=menu==row.key,onDismissRequest={menu=null}){
                                    DropdownMenuItem(text={Text("复制原始链接")},onClick={menu=null;row.link.copy(context)})
                                    if(row.state in listOf(OfflineUrlState.FAILED,OfflineUrlState.VERIFY,OfflineUrlState.COMPLETED))
                                        DropdownMenuItem(text={Text("重新提交")},onClick={menu=null;retry=row})
                                }
                            }
                        }
                        Text(protocol+" · "+row.state.label+(if(showCategory)row.category?.let{" · "+it}.orEmpty() else ""))
                        if(row.key in downloaded)Text("电驴 · 本地已下载历史",style=MaterialTheme.typography.bodySmall)
                        row.progress?.let{percent->
                            LinearProgressIndicator(progress={percent/100f},modifier=Modifier.fillMaxWidth())
                            Text("$percent%")
                        }
                        if(row.detail.isNotBlank())Text(row.detail,style=MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
    retry?.let{row->
        AlertDialog(onDismissRequest={retry=null},title={Text("重新提交离线任务？")},
            text={Text("已有云任务可能仍然存在。不会删除已有任务，115 可能再次返回 10008。")},
            confirmButton={TextButton(onClick={
                if(UserSessionManager.uid==account&&queue.retry(account,row))OfflineUrlQueue.schedule(context,account)
                retry=null
            }){Text("确认")}},dismissButton={TextButton(onClick={retry=null}){Text("取消")}})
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
