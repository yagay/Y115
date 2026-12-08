package github.zerorooot.nap511.y115

import androidx.work.Data
import androidx.work.workDataOf

/** Actual phase progress; no invented percentage across differently sized phases. */
data class MagnetIndexProgress(
    val stage:String,
    val done:Int=0,
    val total:Int=0,
    val checked:Int=0,
    val unresolved:Int=0,
    val errors:Int=0,
    val verified:Int=0,
    val reason:String="",
    val pending:Int=-1,
    val scoped:Boolean=false,
    val current:String="",
    val directories:Int=0,
    val files:Int=0,
    val recovered:Int=0
){
    fun data():Data=workDataOf("stage" to stage,"done" to done,"total" to total,
        "checked" to checked,"unresolved" to unresolved,"errors" to errors,
        "verified" to verified,"reason" to reason,"pending" to pending,"scoped" to scoped,"current" to current.take(240),
        "directories" to directories,"files" to files,"recovered" to recovered)
    companion object{
        fun from(data:Data)=MagnetIndexProgress(data.getString("stage").orEmpty(),
            data.getInt("done",0),data.getInt("total",0),data.getInt("checked",0),
            data.getInt("unresolved",0),data.getInt("errors",0),data.getInt("verified",0),
            data.getString("reason").orEmpty(),data.getInt("pending",-1),data.getBoolean("scoped",false),
            data.getString("current").orEmpty(),data.getInt("directories",0),data.getInt("files",0),data.getInt("recovered",0))
    }
}
data class MagnetIndexReport(val checked:Int=0,val unresolved:Int=0,val errors:Int=0,val reason:String=""){
    val complete get()=unresolved==0&&errors==0
}
internal class MagnetIndexScanProgress(private val callback:suspend (MagnetIndexProgress)->Unit){
    var checked=0
        private set
    var unresolved=0
        private set
    var errors=0
        private set
    private var reason=""
    fun checked(){checked++}
    fun unresolved(count:Int){unresolved+=count}
    fun error(detail:String){errors++;reason=detail}
    fun note(detail:String){reason=if(reason.isBlank())detail else "$reason；$detail"}
    suspend fun emit(stage:String,done:Int=0,total:Int=0,pending:Int=-1){
        callback(MagnetIndexProgress(stage,done,total,checked,unresolved,errors,reason=reason,pending=pending))
    }
    fun report()=MagnetIndexReport(checked,unresolved,errors,reason)
}
