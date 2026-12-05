package github.zerorooot.nap511.y115

import github.zerorooot.nap511.ui.model.SettingUiState

enum class CloudFolder { TEMP, PLAYED, SAVED, SEEDS }

data class CloudDirectoryLayout(
    val root:String="Y115", val temp:String="临时下载", val played:String="已播放",
    val saved:String="手动保存", val seeds:String="种子文件", val manualCid:String="",
    val classifyTemp:Boolean=true
) {
    fun name(folder:CloudFolder)=when(folder){
        CloudFolder.TEMP->temp; CloudFolder.PLAYED->played; CloudFolder.SAVED->saved; CloudFolder.SEEDS->seeds
    }
    fun tempCategory(magnet:String,resolvedName:String?=null):String? =
        if(classifyTemp) CloudDirectoryPolicy.tempCategory(magnet,resolvedName) else null
    fun validate(){
        require(CloudDirectoryPolicy.validName(root)){"Y115专属目录名称无效"}
        val names=CloudFolder.entries.map(::name)
        require(names.all(CloudDirectoryPolicy::validName)&&names.map{it.lowercase(java.util.Locale.ROOT)}.distinct().size==names.size){"云端子目录名称无效或重复"}
        require(manualCid.isEmpty() || (manualCid!="0"&&DirectoryScope.validId(manualCid))){"手动保存目录不能为根目录或无效ID"}
    }
}
object CloudDirectoryPolicy {
    const val TEMP_LTX="LTX"
    const val TEMP_OTHER="其他"
    val tempCategories=listOf(TEMP_LTX,TEMP_OTHER)
    fun tempCategory(magnet:String,resolvedName:String?=null):String {
        val name=resolvedName?.takeIf{it.isNotBlank()} ?: MagnetIdentity.displayName(magnet)
        return if(name?.contains("LTX",ignoreCase=true)==true) TEMP_LTX else TEMP_OTHER
    }
    fun validName(name:String)=name.isNotBlank()&&name==name.trim()&&name.length<=100&&name!="."&&name!=".."&&name.none{it in "/\\:*?\"<>|"||it.code<32}
    fun retention(configured:Int,legacy:Int)=if(configured<0)legacy.coerceIn(0,30) else configured.coerceIn(0,30)
}
fun SettingUiState.cloudLayout()=CloudDirectoryLayout(magnetRootName,magnetTempName,magnetPlayedName,magnetSavedName,magnetSeedsName,magnetManualSaveCid,magnetClassifyTemp)
