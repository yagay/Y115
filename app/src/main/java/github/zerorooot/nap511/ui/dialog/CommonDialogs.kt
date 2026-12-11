package github.zerorooot.nap511.ui.dialog

import android.os.Process
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.google.gson.JsonObject
import github.zerorooot.nap511.util.ConfigKeyUtil
import github.zerorooot.nap511.ui.viewmodel.FileViewModel
import kotlinx.coroutines.delay
import java.nio.charset.Charset
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.milliseconds

@Composable
fun BaseDialog(
    title: String,
    label: String,
    context: String = "",
    readOnly: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    confirmButtonText: String = "确认",
    dismissButtonText: String = "取消",
    selection: TextRange = TextRange(context.length),
    enter: (String?) -> Unit,
) {
    var text by remember {
        mutableStateOf(
            TextFieldValue(
                text = context, selection = selection
            )
        )
    }
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(context, selection) {
        text = TextFieldValue(text = context, selection = selection)
    }
//约束 CommonDialogs.kt、FileInfoDialogs.kt 与 TorrentDialogs.kt
// 在宽屏下的最大宽度 widthIn(max = 560.dp)
    AlertDialog(
        modifier = Modifier
            .widthIn(max = 560.dp)
            .width(IntrinsicSize.Max),
        onDismissRequest = {
            enter.invoke(null)
        }, confirmButton = {
            Button(onClick = {
                enter.invoke(text.text)
                text = TextFieldValue("")
            }) {
                Text(text = confirmButtonText)
            }
        }, dismissButton = {
            TextButton(
                onClick = {
                    enter.invoke(
                        if (dismissButtonText == "取消") {
                            null
                        } else {
                            dismissButtonText
                        }
                    )
                    text = TextFieldValue("")
                },
            ) {
                Text(text = dismissButtonText)
            }
        }, title = {
            Text(text = title, style = MaterialTheme.typography.titleMedium)
        }, text = {
            OutlinedTextField(
                value = text,
                keyboardOptions = keyboardOptions,
                modifier = Modifier
                    .focusRequester(focusRequester)
                    .fillMaxWidth()
                    .heightIn(1.dp, Dp.Infinity),
                readOnly = readOnly,
                textStyle = if (readOnly) LocalTextStyle.current.copy(textAlign = TextAlign.Center) else LocalTextStyle.current,
                label = { Text(text = label) },
                trailingIcon = {
                    if (!readOnly) {
                        IconButton(onClick = { text = TextFieldValue("") }) {
                            Icon(
                                imageVector = Icons.Filled.Delete,
                                contentDescription = "clear"
                            )
                        }
                    }
                },
                onValueChange = {
                    text = it
                },
            )
        }, shape = MaterialTheme.shapes.medium, properties = DialogProperties(
            usePlatformDefaultWidth = false
        )
    )
    LaunchedEffect(Unit) {
        delay(10.milliseconds)
        focusRequester.requestFocus()
    }
}

@Composable
fun InfoDialog(
    onDismissRequest: () -> Unit,
    onConfirmation: () -> Unit,
    dialogTitle: String,
) {
    AlertDialog(title = {
        Text(text = dialogTitle)
    }, onDismissRequest = {
        onDismissRequest()
    }, confirmButton = {
        Button(onClick = {
            onConfirmation()
        }) {
            Text("确定")
        }
    }, dismissButton = {
        TextButton(onClick = {
            onDismissRequest()
        }) {
            Text("取消")
        }
    })
}

@Composable
fun ExitApp(onDismissRequest: () -> Unit) {
    var isOpen by remember {
        mutableStateOf(true)
    }
    if (isOpen) {
        InfoDialog(
            onDismissRequest = {
                isOpen = false
                onDismissRequest.invoke()
            },
            onConfirmation = {
                Process.killProcess(Process.myPid())
                exitProcess(1)
            },
            dialogTitle = "是否离开nap511?",
        )
    }
}


@Composable
fun RecyclePasswordDialog(isOpen: Boolean, enter: (String?) -> Unit) {
    if (isOpen) {
        BaseDialog(
            title = "请输入6位数字安全密钥",
            label = "数字安全密钥",
            keyboardOptions = KeyboardOptions.Default.copy(keyboardType = KeyboardType.Number),
            enter = enter
        )
    }
}

@Composable
fun SearchDialog(search:(String?)->Unit,onSelectStrategy:(String)->Unit){
    CombinedFileSearchDialog(onDismiss={search(null)},onSearch={value,_,_->search(value)},
        onApply={type,name,_,_->if(type==0)search(null)else onSelectStrategy(name)})
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CombinedFileSearchDialog(
    initialType:Int=0,
    initialMinimumMiB:Int=0,
    initialMaximumMiB:Int=0,
    initialKeyword:String="",
    onDismiss:()->Unit,
    onSearch:(String,Int,Int)->Unit,
    onApply:(Int,String,Int,Int)->Unit
){
    var keyword by remember(initialKeyword){mutableStateOf(initialKeyword)}
    var type by remember(initialType){mutableStateOf(initialType)}
    var minimumText by remember(initialMinimumMiB){mutableStateOf(initialMinimumMiB.takeIf{it>0}?.toString().orEmpty())}
    var maximumText by remember(initialMaximumMiB){mutableStateOf(initialMaximumMiB.takeIf{it>0}?.toString().orEmpty())}
    val minimum=if(minimumText.isBlank())0 else minimumText.toIntOrNull()
    val maximum=if(maximumText.isBlank())0 else maximumText.toIntOrNull()
    val rangeValid=minimum!=null&&maximum!=null&&github.zerorooot.nap511.y115.FolderSizeFilter.valid(minimum,maximum)
    val sliderLimit=maxOf(20480,minimum?:0,maximum?:0).toFloat()
    val strategies=listOf(
        Triple(4,"视频",Icons.Default.Movie),Triple(3,"音频",Icons.Default.MusicNote),
        Triple(2,"图片",Icons.Default.Image),Triple(1,"文档",Icons.Default.Description),
        Triple(6,"软件",Icons.Default.Apps),Triple(5,"压缩",Icons.Default.FolderZip)
    )
    fun submitSearch(){if(keyword.isNotBlank()&&rangeValid)onSearch(keyword.trim(),minimum!!,maximum!!)}
    AlertDialog(onDismissRequest=onDismiss,title={Text("搜索与筛选")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
            OutlinedTextField(value=keyword,onValueChange={keyword=it},modifier=Modifier.fillMaxWidth(),
                label={Text("输入关键字...")},singleLine=true,
                trailingIcon={if(keyword.isNotEmpty())IconButton(onClick={keyword=""}){Icon(Icons.Default.Clear,contentDescription="清空输入")}},
                keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
                keyboardActions=KeyboardActions(onSearch={submitSearch()}))
            TextButton(enabled=keyword.isNotBlank()&&rangeValid,onClick={submitSearch()}){Text("搜索关键词")}
            Text("按文件类型筛选",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),modifier=Modifier.fillMaxWidth()){
                FilterChip(selected=type==0,onClick={type=0},label={Text("全部")})
                strategies.forEach{(id,label,icon)->
                    FilterChip(selected=type==id,onClick={type=if(type==id)0 else id},label={Text(label)},
                        leadingIcon={Icon(icon,contentDescription=null,modifier=Modifier.size(FilterChipDefaults.IconSize))})
                }
            }
            Text("按文件大小筛选",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text(if(rangeValid)github.zerorooot.nap511.y115.FolderSizeFilter.label(minimum!!,maximum!!) else "请检查大小范围",modifier=Modifier.weight(1f))
                TextButton(onClick={minimumText="";maximumText=""}){Text("重置")}
            }
            OutlinedTextField(value=minimumText,onValueChange={if(it.length<=10&&it.all{c->c in '0'..'9'})minimumText=it},
                modifier=Modifier.fillMaxWidth(),label={Text("最小大小 (MB)")},placeholder={Text("不限")},
                singleLine=true,isError=minimum==null||!rangeValid,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
            Slider(value=(minimum?:0).toFloat().coerceIn(0f,sliderLimit),onValueChange={minimumText=it.toInt().takeIf{n->n>0}?.toString().orEmpty()},valueRange=0f..sliderLimit)
            OutlinedTextField(value=maximumText,onValueChange={if(it.length<=10&&it.all{c->c in '0'..'9'})maximumText=it},
                modifier=Modifier.fillMaxWidth(),label={Text("最大大小 (MB)")},placeholder={Text("不限")},
                singleLine=true,isError=maximum==null||!rangeValid,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
            Slider(value=(maximum?:0).toFloat().coerceIn(0f,sliderLimit),onValueChange={maximumText=it.toInt().takeIf{n->n>0}?.toString().orEmpty()},valueRange=0f..sliderLimit)
            Text("留空或输入0表示不限，1 GB = 1024 MB。",style=MaterialTheme.typography.bodySmall)
            if(!rangeValid)Text("最大大小不能小于最小大小，请输入有效范围。",color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
            Text("类型与大小同时生效；关键词搜索也可叠加大小条件。筛选不会删除文件。",style=MaterialTheme.typography.bodySmall)
        }
    },confirmButton={Button(enabled=rangeValid,onClick={onApply(type,strategies.firstOrNull{it.first==type}?.second.orEmpty(),minimum!!,maximum!!)}){Text("应用筛选")}},
        dismissButton={TextButton(onClick=onDismiss){Text("取消")}})
}

@Composable
fun Aria2Dialog(context: String, enter: (String) -> Unit) {
    var urlText by remember {
        mutableStateOf(
            TextFieldValue(
                text = context, selection = TextRange(context.length)
            )
        )
    }

    LaunchedEffect(context) {
        urlText = TextFieldValue(text = context, selection = TextRange(context.length))
    }

    var tokenText by remember {
        mutableStateOf(
            TextFieldValue("")
        )
    }

    val focusRequester = remember { FocusRequester() }

    AlertDialog(
        onDismissRequest = {
            enter.invoke("")
        }, confirmButton = {
            Button(onClick = {
                val jsonObject = JsonObject()
                jsonObject.addProperty(ConfigKeyUtil.ARIA2_URL, urlText.text)
                jsonObject.addProperty(ConfigKeyUtil.ARIA2_TOKEN, tokenText.text)
                enter.invoke(jsonObject.toString())
                urlText = TextFieldValue("")
                tokenText = TextFieldValue("")
            }) {
                Text(text = "确认")
            }
        }, dismissButton = {
            TextButton(
                onClick = {
                    enter.invoke("")
                    urlText = TextFieldValue("")
                    tokenText = TextFieldValue("")
                },
            ) {
                Text(text = "取消")
            }
        }, title = {
            Text(text = "请配置aria2相关内容", style = MaterialTheme.typography.titleMedium)
        }, text = {
            Column(Modifier.padding(8.dp)) {
                OutlinedTextField(
                    value = urlText,
                    modifier = Modifier.focusRequester(focusRequester),
                    textStyle = LocalTextStyle.current,
                    label = { Text(text = "aria2网址") },
                    placeholder = { Text(text = "http://x.x.x.x:6800/jsonrpc") },
                    trailingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            "clear",
                            modifier = Modifier.clickable(onClick = {
                                urlText = TextFieldValue("")
                            })
                        )
                    },
                    onValueChange = {
                        urlText = it
                    },
                )
                OutlinedTextField(
                    value = tokenText,
                    textStyle = LocalTextStyle.current,
                    label = { Text(text = "aria2秘钥") },
                    placeholder = { Text(text = "没配置留空即可") },
                    trailingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            "clear",
                            modifier = Modifier.clickable(onClick = {
                                tokenText = TextFieldValue("")
                            })
                        )
                    },
                    onValueChange = {
                        tokenText = it
                    },
                )
            }
        }, shape = MaterialTheme.shapes.medium, properties = DialogProperties(
            usePlatformDefaultWidth = false
        )
    )
    LaunchedEffect(Unit) {
        delay(10.milliseconds)
        focusRequester.requestFocus()
    }
}

