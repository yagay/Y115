package github.zerorooot.nap511.y115
object LogSafety {
    fun symbol(value:String):String = value.takeIf{it.length in 1..100 && it.matches(Regex("[A-Za-z][A-Za-z0-9_.-]*"))} ?: "unknown"
    fun errorType(error:Throwable)=symbol(error.javaClass.simpleName)
    fun site(host:String):String=when{
        host=="115.com"||host.endsWith(".115.com")->"115"
        host=="115vod.com"||host.endsWith(".115vod.com")->"115vod"
        else->"external"
    }
    private val operations=setOf("files","search","upload","download","video","offline","captcha","user","auth","recycle","rename","move","delete","order","star","music","space","repeat","unzip","extract","index","init","get_token","resume","info","nav","status","authDeviceCode","deviceCodeToToken","refreshToken","add_task_urls","add_task_url","add_task_bt","task_lists","get_id","del_task","clear","add","edit","get")
    fun operation(pathSegments:List<String>,ct:String?,ac:String?):String {
        val known=listOfNotNull(ct,ac).filter{it in operations}
        if(known.isNotEmpty())return known.joinToString(".")
        return pathSegments.filter{it in operations}.take(3).joinToString(".").ifBlank{"other"}
    }
}
