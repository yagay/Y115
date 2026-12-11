package github.zerorooot.nap511.y115

/** Evidence from the current account's verified directory response. Paths are CID chains,
 * not names; file identities and complete direct-child listings protect independent resources. */
internal data class MagnetDirectoryEvidence(
    val pathIds:List<String>,
    val directFileIds:Set<String>,
    val childFolderIds:Set<String>,
    val complete:Boolean,
    val hasVerifiedDirectResource:Boolean
)

internal object MagnetLocationDeduplication {
    private fun validPath(cid:String,path:List<String>):Boolean =
        path.lastOrNull()==cid&&path.distinct().size==path.size&&path.all(DirectoryScope::validId)

    fun resolve(locations:List<MagnetDownloadLocation>,evidence:Map<String,MagnetDirectoryEvidence>):List<MagnetDownloadLocation>{
        val unique=locations.distinctBy{it.cid}
        return unique.filterNot{parent->
            val p=evidence[parent.cid]?:return@filterNot false
            if(!p.complete||p.directFileIds.isNotEmpty()||p.hasVerifiedDirectResource||
                p.childFolderIds.isEmpty()||!validPath(parent.cid,p.pathIds))return@filterNot false
            // A parent is redundant only when every immediate child branch is represented
            // by a verified descendant containing direct resources. Never hide a directory
            // merely because the string path is a prefix or because it is shallower.
            val represented=unique.mapNotNull{child->
                val c=evidence[child.cid]?:return@mapNotNull null
                if(!child.verified||!c.hasVerifiedDirectResource||c.directFileIds.isEmpty()||
                    !validPath(child.cid,c.pathIds)||c.pathIds.size<=p.pathIds.size||
                    c.pathIds.take(p.pathIds.size)!=p.pathIds)return@mapNotNull null
                c.pathIds[p.pathIds.size]
            }.toSet()
            p.childFolderIds.all{it in represented}
        }
    }
}
