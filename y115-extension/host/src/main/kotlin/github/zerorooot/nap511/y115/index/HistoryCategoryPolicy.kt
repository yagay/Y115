package github.zerorooot.nap511.y115

import github.zerorooot.nap511.data.model.OfflineTask

/** Task ID and hash are identity; names only classify already established identities. */
internal object HistoryCategoryPolicy {
    fun matches(record:PreviewRecord,task:OfflineTask):Boolean =
        record.submitted&&!record.superseded&&task.status==2&&record.hash.matches(Regex("[0-9a-fA-F]{40}"))&&
        task.infoHash.equals(record.hash,true)&&DirectoryScope.validId(record.cid)&&record.cid!="0"&&
        (task.fileId==record.cid||task.wpPathId==record.cid)
    fun positive(record:PreviewRecord,task:OfflineTask?,indexedLtx:Boolean,layout:CloudDirectoryLayout=CloudDirectoryLayout()):Boolean =
        (layout.defaultPreset&&(record.observedLtx||indexedLtx))||layout.matchesPreset(record.magnetName)||layout.matchesPreset(task?.name)
    fun target(positive:Boolean,alreadyLtx:Boolean):String? =
        if(positive||alreadyLtx)TempCategoryPolicy.LTX else null
    fun stamp(record:PreviewRecord,task:OfflineTask?):String =
        listOf(record.key,record.hash,record.cid,MagnetTitlePolicy.valid(record.hash,task?.name)?:record.magnetName.orEmpty()).joinToString("|")
}
