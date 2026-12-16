package github.zerorooot.nap511.y115

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/** Account-local rows; sequence preserves FIFO across edits and migrations. */
internal class MagnetQueueDatabase private constructor(context:Context):SQLiteOpenHelper(context.applicationContext,"y115_magnet_queue.db",null,3){
    private val prefs=context.applicationContext.getSharedPreferences("y115_magnet_parse_queue",Context.MODE_PRIVATE)
    private val gson=Gson()
    private val migrated=mutableSetOf<String>()
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE tasks(seq INTEGER PRIMARY KEY AUTOINCREMENT,account TEXT NOT NULL,id TEXT NOT NULL,hash TEXT NOT NULL,state TEXT NOT NULL,category TEXT NOT NULL,active INTEGER NOT NULL,refresh INTEGER NOT NULL,retry_at INTEGER NOT NULL DEFAULT 0,metadata_attempt_at INTEGER NOT NULL DEFAULT 0,payload TEXT NOT NULL,UNIQUE(account,id),UNIQUE(account,hash))")
        db.execSQL("CREATE INDEX task_state ON tasks(account,state,seq)")
        db.execSQL("CREATE INDEX task_category ON tasks(account,category,seq)")
        db.execSQL("CREATE INDEX task_active ON tasks(account,active,seq)")
        db.execSQL("CREATE INDEX task_refresh ON tasks(account,refresh,seq)")
        db.execSQL("CREATE INDEX task_retry ON tasks(account,state,retry_at)")
        db.execSQL("CREATE TABLE migrated(account TEXT PRIMARY KEY NOT NULL)")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
        if(oldVersion<2){
            db.execSQL("ALTER TABLE tasks ADD COLUMN retry_at INTEGER NOT NULL DEFAULT 0")
            db.execSQL("CREATE INDEX task_retry ON tasks(account,state,retry_at)")
        }
        if(oldVersion<3)db.execSQL("ALTER TABLE tasks ADD COLUMN metadata_attempt_at INTEGER NOT NULL DEFAULT 0")
    }
    private fun values(account:String,item:MagnetQueueItem)=ContentValues().apply{
        put("account",account);put("id",item.id);put("hash",item.hash);put("state",item.state.name)
        put("category",MagnetQueueFilter.category(item).name);put("active",if(item.active)1 else 0)
        put("refresh",if(item.needsRefresh)1 else 0);put("retry_at",item.nextRetryAt);put("metadata_attempt_at",item.metadataAttemptAt);put("payload",gson.toJson(item))
    }
    private fun db(account:String):SQLiteDatabase{
        val db=writableDatabase
        if(account.isBlank()||account in migrated)return db
        db.beginTransaction()
        try{
            val done=db.rawQuery("SELECT 1 FROM migrated WHERE account=?",arrayOf(account)).use{it.moveToFirst()}
            if(!done){
                val items=gson.fromJson<List<MagnetQueueItem>>(prefs.getString("queue_"+account,"[]"),object:TypeToken<List<MagnetQueueItem>>(){}.type)
                    ?: error("无法读取旧磁力任务")
                for(item in items)db.insertOrThrow("tasks",null,values(account,item))
                db.insertOrThrow("migrated",null,ContentValues().apply{put("account",account)})
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        migrated.add(account)
        // Remove old live queue only after the migration transaction committed.
        prefs.edit().remove("queue_"+account).apply()
        return db
    }
    fun read(account:String,where:String="1",args:List<String> = emptyList(),limit:Int?=null,offset:Int=0,newest:Boolean=false):List<MagnetQueueItem>{
        if(account.isBlank())return emptyList()
        val order=if(newest)"DESC" else "ASC"
        val paging=limit?.let{" LIMIT ${it.coerceAtLeast(0)} OFFSET ${offset.coerceAtLeast(0)}"}.orEmpty()
        return db(account).rawQuery("SELECT payload FROM tasks WHERE account=? AND ($where) ORDER BY seq $order$paging",(listOf(account)+args).toTypedArray()).use{cursor->
            buildList{while(cursor.moveToNext())add(gson.fromJson(cursor.getString(0),MagnetQueueItem::class.java))}
        }
    }
    fun count(account:String,where:String="1",args:List<String> = emptyList()):Int{
        if(account.isBlank())return 0
        return db(account).rawQuery("SELECT COUNT(*) FROM tasks WHERE account=? AND ($where)",(listOf(account)+args).toTypedArray()).use{if(it.moveToFirst())it.getInt(0)else 0}
    }
    fun counts(account:String):Map<MagnetQueueFilter,Int>{
        if(account.isBlank())return MagnetQueueFilter.entries.associateWith{0}
        val grouped=db(account).rawQuery("SELECT category,COUNT(*) FROM tasks WHERE account=? GROUP BY category",arrayOf(account)).use{cursor->
            buildMap<String,Int>{while(cursor.moveToNext())put(cursor.getString(0),cursor.getInt(1))}
        }
        return MagnetQueueFilter.entries.associateWith{if(it==MagnetQueueFilter.ALL)grouped.values.sum() else grouped[it.name]?:0}
    }
    fun hashes(account:String):Set<String> = db(account).rawQuery("SELECT hash FROM tasks WHERE account=?",arrayOf(account)).use{
        buildSet{while(it.moveToNext())add(it.getString(0))}
    }
    fun insert(account:String,items:List<MagnetQueueItem>){
        if(items.isEmpty())return
        val db=db(account)
        db.beginTransaction()
        try{items.forEach{db.insertOrThrow("tasks",null,values(account,it))};db.setTransactionSuccessful()}
        finally{db.endTransaction()}
    }
    fun update(account:String,items:List<MagnetQueueItem>){
        if(items.isEmpty())return
        val db=db(account)
        db.beginTransaction()
        try{
            items.forEach{item->check(db.update("tasks",values(account,item),"account=? AND id=?",arrayOf(account,item.id))==1){"磁力任务已变化"}}
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun cleanupSnapshot(account:String,filter:MagnetQueueFilter):QueueCleanup{
        val all=filter==MagnetQueueFilter.ALL
        val query="SELECT category,seq FROM tasks WHERE account=? AND active=0"+if(all)"" else " AND category=?"
        val args=if(all)arrayOf(account) else arrayOf(account,filter.name)
        val rows=mutableMapOf<String,MutableList<Long>>()
        db(account).rawQuery(query,args).use{cursor->
            while(cursor.moveToNext())rows.getOrPut(cursor.getString(0)){mutableListOf()}.add(cursor.getLong(1))
        }
        return QueueCleanup(account,filter,rows)
    }
    fun clearSnapshot(plan:QueueCleanup):Int{
        val db=db(plan.account)
        var removed=0
        db.beginTransaction()
        try{
            // Recheck category and activity even for ALL. A new row gets a new sequence.
            for((category,ids) in plan.rows)for(batch in ids.chunked(400)){
                val marks=batch.joinToString(","){"?"}
                val args=listOf(plan.account,category)+batch.map{it.toString()}
                removed+=db.delete("tasks","account=? AND category=? AND active=0 AND seq IN ($marks)",args.toTypedArray())
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return removed
    }
    fun delete(account:String,where:String,args:List<String> = emptyList()):Int=
        db(account).delete("tasks","account=? AND ($where)",(listOf(account)+args).toTypedArray())
    companion object{
        @Volatile private var instance:MagnetQueueDatabase?=null
        fun get(context:Context)=instance?:synchronized(this){instance?:MagnetQueueDatabase(context).also{instance=it}}
    }
}
