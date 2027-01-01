package github.zerorooot.nap511.y115

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import github.zerorooot.nap511.data.model.OfflineTask
import github.zerorooot.nap511.data.model.OfflineTaskType
import kotlinx.coroutines.flow.MutableStateFlow

/** Independent account-local ED2K download history; never uses a BT info hash as identity. */
class Ed2kHistory private constructor(context:Context):SQLiteOpenHelper(context,"y115_ed2k_history.db",null,1){
    data class Binding(val resourceId:String,val parentId:String)
    data class Entry(val key:String,val link:String,val name:String,val size:Long,val seen:Long,val bindings:List<Binding>)
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE history(account TEXT NOT NULL, identity TEXT NOT NULL, link TEXT NOT NULL, name TEXT NOT NULL, size INTEGER NOT NULL, seen INTEGER NOT NULL, PRIMARY KEY(account,identity))")
        db.execSQL("CREATE TABLE binding(account TEXT NOT NULL, identity TEXT NOT NULL, resource TEXT NOT NULL, parent TEXT NOT NULL, PRIMARY KEY(account,identity,resource))")
        db.execSQL("CREATE INDEX binding_resource ON binding(account,resource)")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=Unit
    private fun validResource(id:String)=id!="0"&&DirectoryScope.validId(id)

    /** Call only with an explicit completed task or a persisted, verified completed queue row. */
    fun remember(account:String,original:String,resource:String="",parent:String=""){
        val parsed=Ed2kHistoryPolicy.identity(original)?:return
        if(account.isBlank())return
        val db=writableDatabase
        var changed=false
        db.beginTransaction()
        try{
            val values=ContentValues().apply{
                put("account",account);put("identity",parsed.key);put("link",parsed.original)
                put("name",parsed.name.orEmpty());put("size",parsed.size?:0L);put("seen",System.currentTimeMillis())
            }
            if(db.insertWithOnConflict("history",null,values,SQLiteDatabase.CONFLICT_IGNORE)!=-1L)changed=true
            // wp_path_id is a directory, not a downloaded file ID. Never bind to that alone.
            if(Ed2kHistoryPolicy.canBind(resource,parent)){
                val b=ContentValues().apply{
                    put("account",account);put("identity",parsed.key);put("resource",resource);put("parent",parent)
                }
                if(db.insertWithOnConflict("binding",null,b,SQLiteDatabase.CONFLICT_IGNORE)!=-1L)changed=true
                else if(DirectoryScope.validId(parent)){
                    val update=ContentValues().apply{put("parent",parent)}
                    if(db.update("binding",update,"account=? AND identity=? AND resource=? AND parent=''",arrayOf(account,parsed.key,resource))>0)changed=true
                }
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        if(changed){synchronized(changes){changes.value++};UnifiedLog.event("offline","ed2k_history_saved")}
    }
    fun rememberTasks(account:String,type:OfflineTaskType,tasks:List<OfflineTask>){
        if(type!=OfflineTaskType.CompletedList)return
        for(task in tasks)if(task.status==2&&task.url.startsWith("ed2k:",true))
            remember(account,task.url,task.fileId,task.wpPathId)
    }
    fun restoreQueue(account:String,rows:List<OfflineUrlItem>){
        for(row in rows)if(row.state==OfflineUrlState.COMPLETED)
            remember(account,row.link,row.resourceId.orEmpty().takeUnless{it==row.cid}.orEmpty())
    }
    /** Exact resource match only. A history marker is not evidence of current availability. */
    fun entries(account:String,resource:String?=null):List<Entry>{
        if(account.isBlank()||resource!=null&&!validResource(resource))return emptyList()
        val db=readableDatabase
        val args=if(resource==null)arrayOf(account) else arrayOf(account,resource)
        val filter=if(resource==null)"" else " AND identity IN (SELECT identity FROM binding WHERE account=history.account AND resource=?)"
        return db.rawQuery("SELECT identity,link,name,size,seen FROM history WHERE account=?"+filter+" ORDER BY seen DESC",args).use{c->
            buildList{
                while(c.moveToNext()){
                    val key=c.getString(0)
                    val bindings=db.rawQuery("SELECT resource,parent FROM binding WHERE account=? AND identity=?",arrayOf(account,key)).use{b->
                        buildList{while(b.moveToNext())add(Binding(b.getString(0),b.getString(1)))}
                    }
                    add(Entry(key,c.getString(1),c.getString(2),c.getLong(3),c.getLong(4),bindings))
                }
            }
        }
    }
    companion object{
        val changes=MutableStateFlow(0L)
        @Volatile private var instance:Ed2kHistory?=null
        fun get(context:Context):Ed2kHistory=instance?:synchronized(this){instance?:Ed2kHistory(context.applicationContext).also{instance=it}}
    }
}
