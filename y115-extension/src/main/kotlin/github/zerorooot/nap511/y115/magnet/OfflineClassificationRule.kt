package github.zerorooot.nap511.y115

import java.text.Normalizer

/** User-configured routing rules. Empty keyword lists never match. */
data class OfflineClassificationRule(
    val name:String,
    val keywords:String,
    val targetCid:String,
    val enabled:Boolean=true,
    val minMb:Int=0,
    val maxMb:Int=0,
    val routeOnSubmit:Boolean=true,
    val moveOnCompletion:Boolean=true
){
    fun matches(fileName:String?,bytes:Long?):Boolean{
        if(!enabled||name.isBlank()||fileName.isNullOrBlank())return false
        if(!matchesKeywords(fileName,keywords))return false
        if(minMb>0&&(bytes==null||bytes<minMb.toLong()*1024*1024))return false
        if(maxMb>0&&(bytes==null||bytes>maxMb.toLong()*1024*1024))return false
        return true
    }
    fun valid()=name.isNotBlank()&&keywords.isNotBlank()&&targetCid.matches(Regex("[0-9]{1,32}"))&&targetCid!="0"&&
        minMb>=0&&maxMb>=0&&(maxMb==0||maxMb>=minMb)
}

fun matchesKeywords(value:String,keywords:String):Boolean{
    val normalized=Normalizer.normalize(value,Normalizer.Form.NFKC)
    val terms=keywords.split(',','，','\n').map{Normalizer.normalize(it.trim(),Normalizer.Form.NFKC)}.filter{it.isNotBlank()}
    return terms.any{normalized.contains(it,true)}
}
