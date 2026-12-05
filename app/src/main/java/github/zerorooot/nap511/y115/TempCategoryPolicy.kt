package github.zerorooot.nap511.y115

/** Name-only classification: never infer a label from a tracker, hash or unrelated file. */
object TempCategoryPolicy {
    const val LTX="LTX"
    const val OTHER="其他"
    val categories=listOf(LTX,OTHER)
    fun category(magnet:String,resolvedName:String?=null):String {
        val name=resolvedName?.takeIf{it.isNotBlank()} ?: MagnetIdentity.displayName(magnet)
        return if(name?.contains("LTX",ignoreCase=true)==true) LTX else OTHER
    }
}
