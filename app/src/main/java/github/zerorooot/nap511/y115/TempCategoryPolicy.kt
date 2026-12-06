package github.zerorooot.nap511.y115

/** Name-only classification: never infer a label from a tracker, hash or unrelated file. */
object TempCategoryPolicy {
    const val LTX="LTX"
    const val OTHER="其他"
    const val UNKNOWN="待分类"
    val categories=listOf(LTX,OTHER,UNKNOWN)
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
