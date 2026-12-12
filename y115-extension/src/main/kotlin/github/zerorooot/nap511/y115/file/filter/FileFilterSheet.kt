package github.zerorooot.nap511.y115

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class,ExperimentalLayoutApi::class)
@Composable
fun FileFilterSheet(account:String,initial:FileFilterState,onDismiss:()->Unit,onApply:(FileFilterState)->Unit,preferInitial:Boolean=false){
    val context=LocalContext.current
    val prefs=remember(account){FileFilterPreferences(context,account)}
    val saved=remember(account,initial){if(preferInitial||initial.active)initial else prefs.lastFilter()?:FileFilterState(recursive=true)}
    var type by remember(account,saved){mutableIntStateOf(saved.type)}
    var recursive by remember(account,saved){mutableStateOf(saved.recursive)}
    var gb by remember(account){mutableStateOf(prefs.unitGb())}
    var min by remember(account,saved){mutableStateOf(FileFilterPolicy.formatSize(saved.minimum,gb))}
    var max by remember(account,saved){mutableStateOf(FileFilterPolicy.formatSize(saved.maximum,gb))}
    val minimum=FileFilterPolicy.parseSize(min,gb)
    val maximum=FileFilterPolicy.parseSize(max,gb)
    val value=if(minimum!=null&&maximum!=null)FileFilterState(type,minimum,maximum,recursive)else null
    fun load(v:FileFilterState){
        type=v.type;recursive=v.recursive;min=FileFilterPolicy.formatSize(v.minimum,gb);max=FileFilterPolicy.formatSize(v.maximum,gb)
    }
    ModalBottomSheet(onDismissRequest=onDismiss,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)){
        Column(Modifier.fillMaxWidth().padding(horizontal=20.dp).heightIn(max=600.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text("筛选",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f))
                TextButton(onClick={load(FileFilterState())}){Text("全部重置")}
            }
            Column(Modifier.weight(1f,fill=false).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("扫描范围",style=MaterialTheme.typography.titleSmall)
                Row(verticalAlignment=Alignment.CenterVertically){
                    FilterChip(selected=!recursive,onClick={recursive=false},label={Text("仅当前目录")})
                    Spacer(Modifier.width(8.dp))
                    FilterChip(selected=recursive,onClick={recursive=true},label={Text("包含子文件夹")})
                }
                Text("文件类型",style=MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    FileFilterPolicy.types.forEach{(id,label)->
                        FilterChip(selected=type==id,onClick={type=id;if(id==7){min="";max=""}},label={Text(label)})
                    }
                }
                if(type!=7){
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Text("文件大小",style=MaterialTheme.typography.titleSmall,modifier=Modifier.weight(1f))
                        listOf(false,true).forEach{unit->
                            FilterChip(selected=gb==unit,enabled=minimum!=null&&maximum!=null,
                                onClick={min=FileFilterPolicy.formatSize(minimum?:0,unit);max=FileFilterPolicy.formatSize(maximum?:0,unit);gb=unit},
                                label={Text(if(unit)"GB" else "MB")})
                            Spacer(Modifier.width(4.dp))
                        }
                    }
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        OutlinedTextField(min,{if(it.length<=24&&it.all{c->c.isDigit()||c=='.'})min=it},modifier=Modifier.weight(1f),
                            label={Text("最小")},placeholder={Text("不限")},singleLine=true,isError=minimum==null,
                            keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal))
                        OutlinedTextField(max,{if(it.length<=24&&it.all{c->c.isDigit()||c=='.'})max=it},modifier=Modifier.weight(1f),
                            label={Text("最大")},placeholder={Text("不限")},singleLine=true,isError=maximum==null||value?.valid==false,
                            keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal))
                    }
                    Text("常用大小",style=MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        val labels=listOf("不限","≥100 MB","≥500 MB","≥1 GB","1–5 GB","≥5 GB")
                        FileFilterPolicy.presets.forEachIndexed{i,v->
                            FilterChip(selected=minimum==v.minimum&&maximum==v.maximum,onClick={load(v.copy(type=type,recursive=recursive))},label={Text(labels[i])})
                        }
                    }
                    if(value?.valid!=true)Text("请输入有效范围，最大值不得小于最小值。",color=MaterialTheme.colorScheme.error)
                }
                Text("筛选只限制文件，子文件夹始终保留以便继续浏览；仅文件夹模式隐藏普通文件。匹配数量不包含仅供导航的目录。大小以 1024 MB = 1 GB 换算。",style=MaterialTheme.typography.bodySmall)
            }
            Button(enabled=value?.valid==true,onClick={value?.let{prefs.saveFilter(it);prefs.saveUnit(gb);onApply(it)}},modifier=Modifier.fillMaxWidth().padding(vertical=12.dp)){Text("应用筛选")}
        }
    }

}

@Composable
fun FileKeywordSearchDialog(account:String,initialKeyword:String,initialFilter:FileFilterState,
    onDismiss:()->Unit,onSearch:(String,FileFilterState)->Unit){
    val context=LocalContext.current
    val prefs=remember(account){FileFilterPreferences(context,account)}
    var history by remember(account){mutableStateOf(prefs.searches())}
    val last=remember(account){prefs.searches().firstOrNull()}
    var keyword by remember(account,initialKeyword){mutableStateOf(initialKeyword.ifBlank{last?.keyword.orEmpty()})}
    var filter by remember(account,initialFilter){mutableStateOf(if(initialKeyword.isNotBlank()||initialFilter.active)initialFilter else last?.filter?:prefs.lastFilter()?:FileFilterState(recursive=true))}
    var clearHistory by remember{mutableStateOf(false)}
    fun submit(){
        val value=keyword.trim()
        if(value.isBlank()||!filter.valid)return
        prefs.saveSearch(FileSearchRecord(value,filter));onSearch(value,filter)
    }
    AlertDialog(onDismissRequest=onDismiss,title={Text("搜索文件")},text={
        Column(Modifier.heightIn(max=460.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)){
            OutlinedTextField(keyword,{keyword=it.take(512)},modifier=Modifier.fillMaxWidth(),label={Text("关键词")},
                singleLine=true,trailingIcon={if(keyword.isNotEmpty())TextButton(onClick={keyword=""}){Text("清除")}},
                keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),keyboardActions=KeyboardActions(onSearch={submit()}))
            Row(verticalAlignment=Alignment.CenterVertically){
                FilterChip(selected=!filter.recursive,onClick={filter=filter.copy(recursive=false)},label={Text("当前目录")})
                Spacer(Modifier.width(8.dp))
                FilterChip(selected=filter.recursive,onClick={filter=filter.copy(recursive=true)},label={Text("包含子文件夹")})
            }
            if(filter.active)Row(verticalAlignment=Alignment.CenterVertically){
                Text("筛选："+filter.label(),modifier=Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
                TextButton(onClick={filter=FileFilterState(recursive=filter.recursive)}){Text("清除条件")}
            }
            Row(verticalAlignment=Alignment.CenterVertically){
                Text("搜索历史",modifier=Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
                if(history.isNotEmpty())TextButton(onClick={clearHistory=true}){Text("清空")}
            }
            if(history.isEmpty())Text("暂无搜索记录",style=MaterialTheme.typography.bodySmall)
            history.sortedByDescending{keyword.isNotBlank()&&it.keyword.contains(keyword,true)}.forEach{entry->
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f).clickable{keyword=entry.keyword;filter=entry.filter}.padding(vertical=8.dp)){
                        Text(entry.keyword)
                        Text(entry.filter.label(),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick={prefs.removeSearch(entry);history=prefs.searches()}){Text("删除")}
                }
                HorizontalDivider()
            }
            Text("点击历史恢复关键词与原筛选条件，确认后在当前目录搜索。",style=MaterialTheme.typography.bodySmall)
        }
    },confirmButton={Button(enabled=keyword.isNotBlank()&&filter.valid,onClick={submit()}){Text("搜索")}},
        dismissButton={TextButton(onClick=onDismiss){Text("取消")}})
    if(clearHistory)AlertDialog(onDismissRequest={clearHistory=false},title={Text("清空搜索历史？")},
        text={Text("仅删除当前账号的本地搜索记录。")},
        confirmButton={TextButton(onClick={prefs.clearSearches();history=emptyList();clearHistory=false}){Text("清空")}},
        dismissButton={TextButton(onClick={clearHistory=false}){Text("取消")}})
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActiveFileFilterBar(state:FileFilterState,count:Int,hasMore:Boolean,enabled:Boolean,loading:Boolean,
    onEdit:()->Unit,onChange:(FileFilterState)->Unit,onLoadMore:()->Unit,onStop:()->Unit={},
    paused:Boolean=false,showScope:Boolean=false,sizeOrderUnverified:Boolean=false,
    progress:FilterPageProgress?=null,loadedRows:Int=0,onRestart:()->Unit=onEdit){
    if(!state.active&&!showScope)return
    Column(Modifier.fillMaxWidth().padding(horizontal=12.dp)){
        FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
            if(state.recursive)InputChip(selected=true,enabled=enabled,onClick={onChange(state.copy(recursive=false))},
                label={Text("包含子文件夹")},trailingIcon={Text("×")})
            if(showScope&&!state.recursive)InputChip(selected=true,enabled=enabled,onClick=onEdit,label={Text("仅当前目录")})
            if(state.type!=0)InputChip(selected=true,enabled=enabled,onClick={onChange(state.copy(type=0))},
                label={Text(FileFilterPolicy.name(state.type))},trailingIcon={Text("×")})
            if(state.minimum>0||state.maximum>0)InputChip(selected=true,enabled=enabled,onClick={onChange(state.copy(minimum=0,maximum=0))},
                label={Text(FolderSizeFilter.label(state.minimum,state.maximum))},trailingIcon={Text("×")})
            TextButton(enabled=enabled,onClick=onEdit){Text("修改")}
            TextButton(enabled=enabled,onClick={onChange(FileFilterState())}){Text("全部清除")}
        }
        Row(verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Text("已匹配 $count 项 · 已读取 ${progress?.scanned?:loadedRows} 项",style=MaterialTheme.typography.labelMedium)
                progress?.newMatches?.let{Text("本次新增 $it 项",style=MaterialTheme.typography.bodySmall)}
                if(hasMore&&progress?.duplicatePage!=true)Text("尚未扫描完毕",style=MaterialTheme.typography.bodySmall)
            }
            if(loading)TextButton(onClick=onStop){Text("停止")}
            else if(progress?.duplicatePage==true)TextButton(enabled=enabled,onClick=onRestart){Text("重新查询")}
            else if(hasMore)TextButton(enabled=enabled,onClick=onLoadMore){Text(if(paused||count==0)"继续扫描" else "加载更多")}
        }
        if(!loading&&progress?.duplicatePage==true){
            Text("115重复返回已加载的文件，已停止分页以避免重复请求。当前结果保留；可手动重新查询。",
                style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }else if(!loading&&sizeOrderUnverified&&hasMore&&count==0){
            Text("115返回的大小排序未核实；已读取部分数据，不能确认没有符合条件的文件。可手动继续扫描。",
                style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
