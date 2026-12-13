package github.zerorooot.nap511.y115

import github.zerorooot.nap511.data.model.FileBean

internal data class LtxScanCursor(val cid:String,val prefix:String="",val offset:Int=0)
internal data class LtxArchiveJournal(
    val queue:List<LtxScanCursor>,
    val visited:Set<String> = emptySet(),
    val seenIds:Set<String> = emptySet(),
    val files:List<PreviewEntry> = emptyList(),
    val positive:Boolean=false,
    val scanned:Boolean=false,
    val done:Set<String> = emptySet(),
    val sent:Set<String> = emptySet(),
    // Nullable for journals created by older Gson schemas.
    val conflicts:Set<String>? = null
)
internal data class LtxNameCacheRow(val files:List<FileBean>,val checkedAt:Long)
