package github.zerorooot.nap511.y115

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.google.gson.Gson
import dagger.hilt.android.EntryPointAccessors
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.data.repository.settingDataStore
import github.zerorooot.nap511.ui.model.SettingUiState
import github.zerorooot.nap511.util.ConfigKeyUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

data class OfflineFolder(val cid:String,val path:String)
data class OfflineDirectoryConfig(
    val independent:Boolean=true,val perProtocol:Boolean=true,
    val global:OfflineFolder?=null,val protocols:Map<String,OfflineFolder> = emptyMap()
){
    fun configured(protocol:String):OfflineFolder?=(if(perProtocol)protocols[protocol] else null)?:global
}
val offlineDirectoryProtocols=listOf("MAGNET","ED2K","BT","HTTP","HTTPS","FTP")
fun offlineDirectoryKey(account:String)="y115_offline_directory_"+account
fun parseOfflineDirectory(json:String,legacyCid:String="",legacyPath:String=""):OfflineDirectoryConfig{
    val parsed=runCatching{Gson().fromJson(json,OfflineDirectoryConfig::class.java)}.getOrNull()?:OfflineDirectoryConfig()
    fun valid(folder:OfflineFolder?)=folder?.takeIf{DirectoryScope.validId(it.cid.orEmpty())&&it.cid!="0"}?.let{OfflineFolder(it.cid,it.path.orEmpty())}
    return parsed.copy(global=valid(parsed.global)?:legacyCid.takeIf{DirectoryScope.validId(it)&&it!="0"}?.let{OfflineFolder(it,legacyPath)},
        protocols=parsed.protocols.orEmpty().mapNotNull{(key,value)->valid(value)?.takeIf{key in offlineDirectoryProtocols}?.let{key to it}}.toMap())
}
fun SettingUiState.offlineDirectory()=parseOfflineDirectory(offlineDirectoryJson,defaultOfflineCid,defaultOfflinePath)
fun OfflineDirectoryConfig.label(protocol:String):String=if(!independent)"115全局默认目录" else configured(protocol)?.path?.takeIf{it.isNotBlank()}?:"Y115专属目录（或待核实的已配置目录）"

/** Empty CID means intentionally omit the directory field, not root. */
suspend fun verifyOfflineFolder(repo:FileRepository,account:String,cid:String):OfflineFolder{
    require(DirectoryScope.validId(cid)){"目录标识无效"}
    val session=SessionGuard.capture(account)
    val page=repo.getFiles(cid,limit=1,fcMix=1)
    session.requireValid()
    check(page.isSuccess&&DirectoryScope.matches(cid,page.cid,page.path.lastOrNull()?.cid)){"目标目录无法核实，请重新选择"}
    return OfflineFolder(cid,page.path.joinToString("/") { it.name }.ifBlank{if(cid=="0")"我的网盘" else "已确认目录"})
}
suspend fun resolveOfflineDestination(context:Context,repo:FileRepository,account:String,cfg:SettingUiState,protocol:String,explicit:String?=null,name:String?=null,size:Long?=null):String{
    if(explicit!=null)return verifyOfflineFolder(repo,account,explicit).cid
    if(protocol=="BT"&&cfg.offlineClassificationEnabled){
        offlineRules(cfg.offlineRulesJson).firstOrNull{it.valid()&&it.routeOnSubmit&&it.matches(name,size)}
            ?.let{return verifyOfflineFolder(repo,account,it.targetCid).cid}
    }
    val config=cfg.offlineDirectory()
    if(!config.independent)return ""
    config.configured(protocol)?.let{return verifyOfflineFolder(repo,account,it.cid).cid}
    // Do not silently use root or 115's mutable global settings.
    return CloudDirectoryManager(repo,PreviewStore(context)).resolve(account,cfg.cloudLayout(),if(protocol=="BT")CloudFolder.SAVED else CloudFolder.TEMP).cid
}
suspend fun saveOfflineDirectory(context:Context,account:String,value:OfflineDirectoryConfig){
    val session=SessionGuard.capture(account)
    context.settingDataStore.edit{prefs->
        session.requireValid()
        check(prefs[stringPreferencesKey(ConfigKeyUtil.UID)]==account)
        prefs[stringPreferencesKey(offlineDirectoryKey(account))]=Gson().toJson(value)
        value.global?.let{
            prefs[stringPreferencesKey(ConfigKeyUtil.DEFAULT_OFFLINE_CID)]=it.cid
            prefs[stringPreferencesKey(ConfigKeyUtil.DEFAULT_OFFLINE_PATH)]=it.path
        }
    }
}

@Composable fun OfflineDirectoryPreferences(cfg:SettingUiState){
    val context=LocalContext.current.applicationContext
    val account=cfg.uid
    val config=cfg.offlineDirectory()
    val scope=rememberCoroutineScope()
    val repo=remember(context){EntryPointAccessors.fromApplication(context,CategorySettingsAccess::class.java).categoryFileRepository()}
    var picker by remember(account){mutableStateOf<String?>(null)}
    var error by remember(account){mutableStateOf("")}
    var busy by remember(account){mutableStateOf(false)}
    val currentPaths=remember(account){mutableStateMapOf<String,String>()}
    LaunchedEffect(account,config){
        currentPaths.clear()
        if(account.isNotBlank()&&config.independent){
            (listOfNotNull(config.global)+config.protocols.values).distinctBy{it.cid}.forEach{folder->
                try{currentPaths[folder.cid]=verifyOfflineFolder(repo,account,folder.cid).path}
                catch(e:CancellationException){throw e}
                catch(e:Exception){currentPaths[folder.cid]="目录无法核实 · 请重新选择"}
            }
        }
    }
    fun update(transform:(OfflineDirectoryConfig)->OfflineDirectoryConfig){
        if(busy||account.isBlank())return
        busy=true;error=""
        scope.launch{
            try{saveOfflineDirectory(context,account,transform(config))}
            catch(e:CancellationException){throw e}
            catch(e:Exception){error="保存失败，请确认当前账号"}
            finally{busy=false}
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp)){
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
            Column(Modifier.weight(1f)){Text("Y115 独立离线目录");Text("单任务指定目录，不修改115全局下载设置",style=MaterialTheme.typography.bodySmall)}
            Switch(config.independent,{v->update{it.copy(independent=v)}},enabled=!busy&&account.isNotBlank())
        }
        if(config.independent){
            fun display(folder:OfflineFolder?)=folder?.let{currentPaths[it.cid]?:it.path}?.takeIf{it.isNotBlank()}?:if(folder!=null)"已配置目录 · 点击重新核实" else "Y115 专属目录"
            TextButton(onClick={picker="GLOBAL"},enabled=!busy&&account.isNotBlank()){Text("默认离线目录： "+display(config.global))}
            Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                Text("按协议独立目录",Modifier.weight(1f))
                Switch(config.perProtocol,{v->update{it.copy(perProtocol=v)}},enabled=!busy&&account.isNotBlank())
            }
            if(config.perProtocol)offlineDirectoryProtocols.forEach{protocol->
                val folder=config.protocols[protocol]
                Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                    TextButton(onClick={picker=protocol},enabled=!busy&&account.isNotBlank(),modifier=Modifier.weight(1f)){
                        Text("$protocol： "+(folder?.let{display(it)}?:"使用默认目录"))
                    }
                    if(folder!=null)TextButton(onClick={update{it.copy(protocols=it.protocols-protocol)}},enabled=!busy){Text("重置")}
                }
            }
        }else Text("普通离线任务使用服务器默认目录；磁力解析预览仍使用独立临时目录。",style=MaterialTheme.typography.bodySmall)
        if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
    }
    picker?.let{which->
        ScopedRootPicker(account,emptyMap(),onDismiss={picker=null},onSave={chosen->
            picker=null
            val cid=chosen.keys.singleOrNull()
            if(cid!=null&&!busy){
                busy=true;error=""
                scope.launch{
                    try{
                        val folder=verifyOfflineFolder(repo,account,cid)
                        saveOfflineDirectory(context,account,if(which=="GLOBAL")config.copy(global=folder) else config.copy(protocols=config.protocols+(which to folder)))
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){error="无法验证或保存所选目录"}
                    finally{busy=false}
                }
            }
        },single=true,allowCreate=true)
    }
}
