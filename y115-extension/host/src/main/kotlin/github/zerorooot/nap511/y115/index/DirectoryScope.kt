package github.zerorooot.nap511.y115

/** Never trust entries from a response explicitly naming another directory.
 * Both identifiers may be supplied by 115; conflicting identifiers are rejected.
 */
object DirectoryScope {
    fun validId(id:String)=id.matches(Regex("[0-9]{1,32}"))
    fun matches(requested:String,responseCid:String,breadcrumbCid:String?):Boolean {
        if(!validId(requested))return false
        val actual=listOfNotNull(responseCid.takeIf{it.isNotBlank()},breadcrumbCid?.takeIf{it.isNotBlank()})
        return actual.isNotEmpty() && actual.all{it==requested}
    }
    fun childFolder(parent:String,child:String,declaredParent:String):Boolean =
        validId(parent)&&validId(child)&&child!="0"&&child!=parent&&(declaredParent.isBlank()||declaredParent==parent)
    fun fileBelongs(parent:String,declaredParent:String,categoryId:String):Boolean =
        validId(parent)&&(declaredParent.isBlank()||declaredParent==parent)&&
            (categoryId.isBlank()||categoryId==parent)
}
