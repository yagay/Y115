package github.zerorooot.nap511.y115

import android.content.ContentValues
import android.net.Uri
import github.zerorooot.nap511.data.model.FilesBean
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import github.zerorooot.nap511.data.model.OfflineTask
import github.zerorooot.nap511.data.model.OfflineTaskType
import kotlinx.coroutines.flow.MutableStateFlow

/** Independent account-local ED2K download history; never uses a BT info hash as identity. */
class Ed2kHistory private constructor(private val app:Context):SQLiteOpenHelper(app,"y115_ed2k_history.db",null,2){
    data class Binding(val resourceId:String,val parentId:String)
    data class Entry(val key:String,val link:String,val name:String,val size:Long,val seen:Long,val bindings:List<Binding>)
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE history(account TEXT NOT NULL, identity TEXT NOT NULL, link TEXT NOT NULL, name TEXT NOT NULL, size INTEGER NOT NULL, seen INTEGER NOT NULL, PRIMARY KEY(account,identity))")
        db.execSQL("CREATE TABLE binding(account TEXT NOT NULL, identity TEXT NOT NULL, resource TEXT NOT NULL, parent TEXT NOT NULL, verified INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(account,identity,resource))")
        db.execSQL("CREATE INDEX binding_resource ON binding(account,resource)")
        createCloudTasks(db)
    }
    private fun createCloudTasks(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE IF NOT EXISTS cloud_tasks(account TEXT NOT NULL, identity TEXT NOT NULL, added INTEGER NOT NULL, type TEXT NOT NULL, resource TEXT NOT NULL, parent TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(account,identity,added,type,resource,parent))")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
        if(oldVersion<2){
            db.execSQL("ALTER TABLE binding ADD COLUMN verified INTEGER NOT NULL DEFAULT 0")
            createCloudTasks(db)
        }
    }
    private val prefs=app.getSharedPreferences("y115_ed2k_index",0)
    fun enabled()=prefs.getBoolean("companion_read",false)
    fun bridgeEnabled()=prefs.getBoolean("javdb_read",false)
    fun setEnabled(value:Boolean){prefs.edit().putBoolean("companion_read",value).apply();signal()}
    fun setBridgeEnabled(value:Boolean){prefs.edit().putBoolean("javdb_read",value).apply();signal()}
    private fun signal(){
        synchronized(changes){changes.value++}
        notify(app)
    }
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
        if(changed){signal();UnifiedLog.event("offline","ed2k_history_saved")}
    }
    fun rememberTasks(account:String,type:OfflineTaskType,tasks:List<OfflineTask>){
        if(account.isBlank())return
        val parsed=tasks.mapNotNull{task->Ed2kHistoryPolicy.identity(task.url)?.let{it to task}}
        if(parsed.isEmpty())return
        val db=writableDatabase
        val gson=com.google.gson.Gson()
        db.beginTransaction()
        try{
            for((link,task) in parsed){
                val values=ContentValues().apply{
                    put("account",account);put("identity",link.key);put("added",task.addTime);put("type",type.name)
                    put("resource",task.fileId);put("parent",task.wpPathId);put("payload",gson.toJson(task))
                }
                check(db.insertWithOnConflict("cloud_tasks",null,values,SQLiteDatabase.CONFLICT_REPLACE)!=-1L)
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        for((link,task) in parsed)if(type==OfflineTaskType.CompletedList&&task.status==2)
            remember(account,link.original,task.fileId,task.wpPathId)
        signal()
    }
    fun restoreQueue(account:String,rows:List<OfflineUrlItem>){
        for(row in rows)if(row.state==OfflineUrlState.COMPLETED)
            remember(account,row.link,row.resourceId.orEmpty().takeUnless{it==row.cid}.orEmpty(),row.resourceParentId.orEmpty())
    }
    fun bindingsForKey(account:String,key:String):List<Binding>{
        if(account.isBlank()||Ed2kHistoryPolicy.key(key)!=key)return emptyList()
        return readableDatabase.rawQuery("SELECT resource,parent FROM binding WHERE account=? AND identity=?",arrayOf(account,key)).use{c->
            buildList{while(c.moveToNext())add(Binding(c.getString(0),c.getString(1)))}
        }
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
    data class IndexRow(val identity:String,val confirmedAt:Long,val verifiedAt:Long,val bound:Boolean)
    data class Counts(val cloudLinks:Int,val cloudRows:Int,val history:Int,val verified:Int)
    fun counts(account:String):Counts{
        if(account.isBlank())return Counts(0,0,0,0)
        val db=readableDatabase
        val cloud=db.rawQuery("SELECT COUNT(DISTINCT identity),COUNT(*) FROM cloud_tasks WHERE account=?",arrayOf(account)).use{it.moveToFirst();it.getInt(0) to it.getInt(1)}
        val rows=indexRows(account)
        return Counts(cloud.first,cloud.second,rows.size,rows.count{it.verifiedAt>0})
    }
    /** Only protocol identity and positive evidence are exported, not names, links or cloud IDs. */
    fun indexRows(account:String,keys:List<String>?=null,now:Long=System.currentTimeMillis()):List<IndexRow>{
        if(account.isBlank()||keys?.isEmpty()==true)return emptyList()
        val args=mutableListOf((now-MagnetIndex.MAX_AGE).toString(),now.toString(),account)
        val filter=if(keys==null)"" else " AND h.identity IN ("+keys.joinToString(","){"?"}+")"
        if(keys!=null){require(keys.size<=256);args.addAll(keys)}
        return readableDatabase.rawQuery("SELECT h.identity,h.seen,COALESCE(MAX(CASE WHEN b.verified>? AND b.verified<=? THEN b.verified ELSE 0 END),0),COUNT(b.resource) FROM history h LEFT JOIN binding b ON b.account=h.account AND b.identity=h.identity WHERE h.account=?"+filter+" GROUP BY h.identity,h.seen ORDER BY h.identity",args.toTypedArray()).use{c->
            buildList{while(c.moveToNext())add(IndexRow(c.getString(0),c.getLong(1),c.getLong(2),c.getInt(3)>0))}
        }
    }
    /** Existing directory reads only, no extra request, and only previously bound file IDs. */
    private fun observe(account:String,cid:String,page:FilesBean,expectedEpoch:Long){
        if(account.isBlank()||!page.isSuccess||!DirectoryScope.matches(cid,page.cid,page.path.lastOrNull()?.cid))return
        val files=page.fileBeanList.filter{it.fileId.isNotBlank()&&DirectoryScope.fileBelongs(cid,it.parentId,it.categoryId)&&it.size.toLongOrNull()!=null}
        if(files.isEmpty())return
        val db=writableDatabase
        var changed=false
        val now=System.currentTimeMillis()
        db.beginTransaction()
        try{
            if(expectedEpoch!=epoch.get())return
            for(file in files){
                val v=ContentValues().apply{put("verified",now);put("parent",cid)}
                if(db.update("binding",v,"account=? AND resource=? AND identity IN (SELECT identity FROM history WHERE account=? AND size=?) AND (verified<? OR parent<>?)",
                    arrayOf(account,file.fileId,account,file.size,(now-60_000).toString(),cid))>0)changed=true
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        if(changed)signal()
    }
    private fun invalidate(account:String,ids:Collection<String>){
        if(account.isBlank()||ids.isEmpty())return
        val db=writableDatabase
        var changed=false
        db.beginTransaction()
        try{
            for(id in ids){
                val v=ContentValues().apply{put("verified",0L)}
                if(db.update("binding",v,"account=? AND (resource=? OR parent=?) AND verified>0",arrayOf(account,id,id))>0)changed=true
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        if(changed)signal()
    }
    companion object{
        val changes=MutableStateFlow(0L)
        val URI:Uri=Uri.parse("content://com.yagay.y115.magnetindex/ed2k-snapshot")
        private val epoch=java.util.concurrent.atomic.AtomicLong()
        fun epoch()=epoch.get()
        fun notify(context:Context){
            runCatching{
                context.contentResolver.notifyChange(URI,null)
                context.contentResolver.notifyChange(URI.buildUpon().path("/ed2k-match").build(),null)
                context.contentResolver.notifyChange(URI.buildUpon().path("/javdb-ed2k-match").build(),null)
            }
        }
        fun observeExisting(context:Context,account:String,cid:String,page:FilesBean,expectedEpoch:Long){
            if(!context.getDatabasePath("y115_ed2k_history.db").exists())return
            runCatching{get(context).observe(account,cid,page,expectedEpoch)}.onFailure{UnifiedLog.event("offline","ed2k_index_observe_failed",error=it)}
        }
        fun invalidateExisting(context:Context,account:String,ids:Collection<String>){
            epoch.incrementAndGet()
            if(!context.getDatabasePath("y115_ed2k_history.db").exists())return
            runCatching{get(context).invalidate(account,ids)}.onFailure{UnifiedLog.event("offline","ed2k_index_invalidate_failed",error=it)}
        }
        @Volatile private var instance:Ed2kHistory?=null
        fun get(context:Context):Ed2kHistory=instance?:synchronized(this){instance?:Ed2kHistory(context.applicationContext).also{instance=it}}
    }
}
