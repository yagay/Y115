package github.zerorooot.nap511.ui.screen.file

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import github.zerorooot.nap511.data.model.QuotaBean
import github.zerorooot.nap511.ui.components.bar.BaseTopAppBar
import github.zerorooot.nap511.ui.components.bar.TopAppBarActionButton
import github.zerorooot.nap511.util.handleText

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfflineDownloadScreen(path:String,quotaBean:QuotaBean,url:String,onClick:()->Unit,
    onOpenMagnetHistory:()->Unit={},onAddTask:(List<String>)->Unit) {
    var text by rememberSaveable { mutableStateOf(url) }
    LaunchedEffect(url){if(url.isNotBlank())text=url}
    val links=remember(text){text.handleText().toList()}
    val magnets=links.filter{it.startsWith("magnet:",true)}
    val other=links.filterNot{it.startsWith("magnet:",true)}
    Scaffold(topBar={BaseTopAppBar(title={Text("磁力与离线")},navigationIcon={
        TopAppBarActionButton(imageVector=Icons.Rounded.Menu,description="菜单"){onClick()}
    })}) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),contentAlignment=Alignment.TopCenter) {
            Column(Modifier.widthIn(max=700.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement=Arrangement.spacedBy(14.dp)) {
                Card(Modifier.fillMaxWidth(),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.secondaryContainer)){
                    Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                        Text("115 离线配额",style=MaterialTheme.typography.labelLarge)
                        Text("剩余 ${quotaBean.surplus} / ${quotaBean.count}",style=MaterialTheme.typography.headlineSmall)
                        Text("保存位置：$path",style=MaterialTheme.typography.bodySmall)
                    }
                }
                OutlinedTextField(value=text,onValueChange={text=it},label={Text("粘贴链接")},
                    placeholder={Text("磁力、HTTP、HTTPS、FTP、ED2K；支持多行")},
                    supportingText={Text("${magnets.size} 条磁力 · ${other.size} 条其他链接")},
                    modifier=Modifier.fillMaxWidth(),minLines=4,maxLines=8)
                Button(onClick={onAddTask(magnets);text=other.joinToString("\n")},
                    enabled=magnets.isNotEmpty(),modifier=Modifier.fillMaxWidth()){Text("解析磁力并选择文件")}
                OutlinedButton(onClick={onAddTask(other);text=magnets.joinToString("\n")},
                    enabled=other.isNotEmpty(),modifier=Modifier.fillMaxWidth()){Text("提交其他离线链接")}
                HorizontalDivider()
                ListItem(headlineContent={Text("磁力记录与临时目录")},
                    supportingContent={Text("已有资源、DHT解析、种子匹配、历史恢复及自动清理")},
                    trailingContent={TextButton(onClick=onOpenMagnetHistory){Text("打开")}})
            }
        }
    }
}
