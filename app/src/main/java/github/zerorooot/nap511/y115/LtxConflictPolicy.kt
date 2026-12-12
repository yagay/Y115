package github.zerorooot.nap511.y115

object LtxConflictPolicy {
    const val SMART="智能去重并重命名"
    const val HASH="磁力 Hash 后缀重命名"
    const val NUMBER="数字编号重命名"
    const val SKIP="跳过同名文件"
    val modes=listOf(SMART,HASH,NUMBER,SKIP)
    fun normalize(value:String)=value.takeIf{it in modes}?:SMART
    fun sameContent(a:String,b:String,sizeA:String,sizeB:String):Boolean =
        a.matches(Regex("[0-9a-fA-F]{40}"))&&a.equals(b,true)&&sizeA.toLongOrNull()?.let{it>0&&it==sizeB.toLongOrNull()}==true
    fun candidate(name:String,hash:String,mode:String,attempt:Int):String{
        require(attempt>0)
        val dot=name.lastIndexOf('.').takeIf{it>0}?:name.length
        val suffix=if(mode==NUMBER)" [$attempt]" else " [${hash.take(8)}"+(if(attempt>1)"-$attempt" else "")+"]"
        return name.substring(0,dot)+suffix+name.substring(dot)
    }
}
