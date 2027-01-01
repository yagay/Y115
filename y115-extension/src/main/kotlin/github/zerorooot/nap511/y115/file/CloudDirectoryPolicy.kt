package github.zerorooot.nap511.y115


enum class CloudFolder { TEMP, PLAYED, SAVED, SEEDS }

data class CloudDirectoryLayout(
    val root:String="Y115", val temp:String="临时下载", val played:String="已播放",
    val saved:String="手动保存", val seeds:String="种子文件", val manualCid:String="",
    val classifyTemp:Boolean=true, val archiveLtx:Boolean=true, val ltxMinMb:Int=300, val ltxDir:String="LTX", val ltxConflict:String=LtxConflictPolicy.SMART,
    val ltxLabel:String="LTX",val ltxKeywords:String="LTX",val ltxMaxMb:Int=0
) {
    fun name(folder:CloudFolder)=when(folder){
        CloudFolder.TEMP->temp; CloudFolder.PLAYED->played; CloudFolder.SAVED->saved; CloudFolder.SEEDS->seeds
    }
    fun tempCategory(magnet:String,resolvedName:String?=null):String? =
        if(classifyTemp) {
            val hash=MagnetIdentity.hash(magnet)
            if(listOfNotNull(MagnetTitlePolicy.valid(hash,resolvedName),MagnetTitlePolicy.valid(hash,MagnetIdentity.displayName(magnet))).any(::matchesPreset))TempCategoryPolicy.LTX
            else TempCategoryPolicy.UNKNOWN
        }else null
    val defaultPreset get()=ltxKeywords.trim().equals("LTX",true)
    fun matchesPreset(value:String?)=value!=null&&matchesKeywords(value,ltxKeywords)
    fun categoryName(category:String)=if(category==TempCategoryPolicy.LTX)ltxLabel else category
    fun categoryDirectories()=(TempCategoryPolicy.categories+ltxLabel).distinct()

    fun validate(){
        require(CloudDirectoryPolicy.validName(ltxLabel)&&ltxLabel !in listOf(TempCategoryPolicy.OTHER,TempCategoryPolicy.UNKNOWN)){"分类名称无效"}
        require(CloudDirectoryPolicy.validName(root)){"Y115专属目录名称无效"}
        val names=CloudFolder.entries.map(::name)
        require(names.all(CloudDirectoryPolicy::validName)&&names.map{it.lowercase(java.util.Locale.ROOT)}.distinct().size==names.size){"云端子目录名称无效或重复"}
        require(manualCid.isEmpty() || (manualCid!="0"&&DirectoryScope.validId(manualCid))){"手动保存目录不能为根目录或无效ID"}
    }
}
object CloudDirectoryPolicy {
    fun validName(name:String)=name.isNotBlank()&&name==name.trim()&&name.length<=100&&name!="."&&name!=".."&&name.none{it in "/\\:*?\"<>|"||it.code<32}
}

