package github.zerorooot.nap511.y115

import java.util.UUID

/** Local one-use launch capability. No raw hash or CID accepted by exported Activity. */
internal object MagnetFolderLaunchTicket {
    data class Request(val hash:String,val account:String,val caller:String,val issuedAt:Long)
    private data class Entry(val request:Request,var consumed:Boolean=false,var status:String="issued")
    private val entries=linkedMapOf<String,Entry>()
    private const val TTL=120_000L
    private fun prune(now:Long=System.currentTimeMillis()){
        entries.entries.removeAll{now-it.value.request.issuedAt !in 0..TTL}
    }
    @Synchronized fun issue(hash:String,account:String,caller:String):String{
        prune()
        while(entries.size>=64)entries.remove(entries.keys.first())
        val token=UUID.randomUUID().toString()+"-"+UUID.randomUUID().toString()
        entries[token]=Entry(Request(hash,account,caller,System.currentTimeMillis()))
        return token
    }
    @Synchronized fun consume(token:String):Request?{
        prune()
        val entry=entries[token]?:return null
        if(entry.consumed)return null
        entry.consumed=true
        entry.status="created"
        return entry.request
    }
    @Synchronized fun status(token:String,caller:String):String{
        prune()
        return entries[token]?.takeIf{it.request.caller==caller}?.status?:"expired"
    }
    @Synchronized fun mark(token:String,status:String){
        prune()
        val entry=entries[token]?.takeIf{it.consumed}?:return
        if(status=="resumed"&&entry.status!="created")return
        entry.status=status
    }
}
