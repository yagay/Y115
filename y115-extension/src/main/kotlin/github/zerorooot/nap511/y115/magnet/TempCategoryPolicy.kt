package github.zerorooot.nap511.y115

/** Name-only classification: never infer a label from a tracker, hash or unrelated file. */
object TempCategoryPolicy {
    const val LTX="LTX"
    const val OTHER="其他"
    const val UNKNOWN="待分类"
    val categories=listOf(LTX,OTHER,UNKNOWN)
    /** Automatic reclassification may only promote positive LTX evidence.
     * Existing manual decisions and folders already in LTX are never moved automatically. */
    fun automaticSkip(manual:String?,alreadyLtx:Boolean,positive:Boolean):CategorySkip? = when {
        manual!=null -> CategorySkip.MANUAL
        alreadyLtx -> CategorySkip.ALREADY_LTX
        !positive -> CategorySkip.NO_LTX_EVIDENCE
        else -> null
    }
    /** A completed task provides stronger evidence than an optional magnet display name. */
    fun completedCategory(taskName:String?,paths:List<String>,complete:Boolean):String? {
        if(taskName?.contains(LTX,ignoreCase=true)==true||paths.any{it.contains(LTX,ignoreCase=true)})return LTX
        return if(complete&&(!taskName.isNullOrBlank()||paths.isNotEmpty()))OTHER else null
    }
    fun category(magnet:String,resolvedName:String?=null):String {
        val hash=MagnetIdentity.hash(magnet)
        val names=listOfNotNull(MagnetTitlePolicy.valid(hash,resolvedName),MagnetTitlePolicy.valid(hash,MagnetIdentity.displayName(magnet)))
        return if(names.any{it.contains(LTX,true)}) LTX else UNKNOWN
    }
}

enum class CategorySkip(val label:String){
    MANUAL("已手动分类，保留原位"),
    ALREADY_LTX("已在 LTX 目录，保留原位"),
    NO_LTX_EVIDENCE("未发现 LTX 证据，保留原位")
}
data class FolderCategoryResult(val category:String?=null,val skipped:CategorySkip?=null,val moved:Boolean=false){
    val message:String get()=skipped?.label?:if(moved)"已分类到 "+category else "已确认分类："+category
}
