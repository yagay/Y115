package github.zerorooot.nap511.y115

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/** Durable account-partitioned records. Migrations and their markers commit together.
 * Original preferences remain an untouched migration backup, never an alternate write path. */
internal class PreviewStateDatabase private constructor(context:Context):
    SQLiteOpenHelper(context.applicationContext,"y115_preview_state.db",null,1){
    private val prefs=context.applicationContext.getSharedPreferences("y115_previews",0)
    private val seedPrefs=context.applicationContext.getSharedPreferences("y115_seed_index",0)
    private val gson=Gson()
    private val migrationLock=Any()
    private val migrated=mutableSetOf<String>()

    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE migration(marker TEXT PRIMARY KEY NOT NULL)")
        db.execSQL("CREATE TABLE preview_record(account TEXT NOT NULL,cid TEXT NOT NULL,record_key TEXT NOT NULL,hash TEXT NOT NULL,touched INTEGER NOT NULL,payload TEXT NOT NULL,PRIMARY KEY(account,cid))")
        db.execSQL("CREATE INDEX preview_hash ON preview_record(account,hash)")
        db.execSQL("CREATE INDEX preview_touched ON preview_record(account,touched DESC)")
        db.execSQL("CREATE TABLE batch_receipt(seq INTEGER PRIMARY KEY AUTOINCREMENT,account TEXT NOT NULL,hash TEXT NOT NULL,root TEXT NOT NULL,payload TEXT NOT NULL,UNIQUE(account,hash,root))")
        db.execSQL("CREATE INDEX batch_hash ON batch_receipt(account,hash,seq)")
        db.execSQL("CREATE TABLE played_pending(seq INTEGER PRIMARY KEY AUTOINCREMENT,account TEXT NOT NULL,file_id TEXT NOT NULL,payload TEXT NOT NULL,UNIQUE(account,file_id))")
        db.execSQL("CREATE TABLE seed_index(account TEXT NOT NULL,hash TEXT NOT NULL,sha TEXT NOT NULL,PRIMARY KEY(account,hash))")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=Unit
    private inline fun <T> transaction(db:SQLiteDatabase,block:()->T):T{
        db.beginTransaction()
        try{val result=block();db.setTransactionSuccessful();return result}
        finally{db.endTransaction()}
    }
    private fun migrate(marker:String,block:(SQLiteDatabase)->Unit){
        synchronized(migrationLock){
            if(marker in migrated)return
            val db=writableDatabase
            transaction(db){
                val exists=db.rawQuery("SELECT 1 FROM migration WHERE marker=?",arrayOf(marker)).use{it.moveToFirst()}
                if(!exists){
                    block(db)
                    db.insertOrThrow("migration",null,ContentValues().apply{put("marker",marker)})
                }
            }
            migrated.add(marker)
        }
    }
    private fun recordValues(item:PreviewRecord)=ContentValues().apply{
        put("account",item.account);put("cid",item.cid);put("record_key",item.key);put("hash",item.hash)
        put("touched",item.touched);put("payload",gson.toJson(item))
    }
    private fun receiptValues(account:String,item:BatchDownloadReceipt)=ContentValues().apply{
        put("account",account);put("hash",item.hash);put("root",item.root);put("payload",gson.toJson(item))
    }
    private fun playedValues(account:String,item:PlayedPending)=ContentValues().apply{
        put("account",account);put("file_id",item.fileId);put("payload",gson.toJson(item))
    }
    private fun seedValues(account:String,hash:String,sha:String)=ContentValues().apply{
        put("account",account);put("hash",hash);put("sha",sha)
    }
    private fun migrateRecords()=migrate("records-v1"){db->
        val rows=gson.fromJson<List<PreviewRecord>>(prefs.getString("records","[]"),object:TypeToken<List<PreviewRecord>>(){}.type)
            ?:error("旧临时目录记录无法读取，已保留原始数据")
        rows.forEach{db.insertOrThrow("preview_record",null,recordValues(it))}
    }
    private fun migrateReceipts(account:String)=migrate("receipts-v1:"+account){db->
        val rows=gson.fromJson<List<BatchDownloadReceipt>>(prefs.getString("batch_receipts_"+account,"[]"),object:TypeToken<List<BatchDownloadReceipt>>(){}.type)
            ?:error("旧批量下载凭据无法读取，已保留原始数据")
        rows.forEach{db.insertOrThrow("batch_receipt",null,receiptValues(account,it))}
    }
    private fun migratePlayed(account:String)=migrate("played-v1:"+account){db->
        val rows=gson.fromJson<List<PlayedPending>>(prefs.getString("played_pending_"+account,"[]"),object:TypeToken<List<PlayedPending>>(){}.type)
            ?:error("旧归档队列无法读取，已保留原始数据")
        rows.forEach{db.insertOrThrow("played_pending",null,playedValues(account,it))}
    }
    private fun migrateSeeds(account:String)=migrate("seeds-v1:"+account){db->
        val prefix=account+":"
        val valid=Regex("[0-9a-fA-F]{40}")
        for((key,value) in seedPrefs.all){
            if(!key.startsWith(prefix))continue
            val hash=key.removePrefix(prefix)
            check(value is String&&valid.matches(hash)&&valid.matches(value)){"旧种子索引存在无效条目，已保留原始数据"}
            db.insertOrThrow("seed_index",null,seedValues(account,hash.lowercase(java.util.Locale.ROOT),value.lowercase(java.util.Locale.ROOT)))
        }
    }
    private fun <T> rows(sql:String,args:Array<String>,type:Class<T>):List<T> =
        readableDatabase.rawQuery(sql,args).use{cursor->
            buildList{while(cursor.moveToNext())add(gson.fromJson(cursor.getString(0),type)?:error("本地记录损坏"))}
        }
    fun records(account:String):List<PreviewRecord>{
        migrateRecords()
        return rows("SELECT payload FROM preview_record WHERE account=? ORDER BY touched DESC",arrayOf(account),PreviewRecord::class.java)
    }
    fun record(account:String,cid:String):PreviewRecord?{
        migrateRecords()
        return rows("SELECT payload FROM preview_record WHERE account=? AND cid=?",arrayOf(account,cid),PreviewRecord::class.java).singleOrNull()
    }
    fun putRecord(item:PreviewRecord){
        migrateRecords()
        check(writableDatabase.insertWithOnConflict("preview_record",null,recordValues(item),SQLiteDatabase.CONFLICT_REPLACE)!=-1L)
    }
    fun replaceActive(item:PreviewRecord){
        migrateRecords()
        val db=writableDatabase
        transaction(db){
            val previous=rows("SELECT payload FROM preview_record WHERE account=? AND hash=? AND cid!=?",arrayOf(item.account,item.hash,item.cid),PreviewRecord::class.java)
            previous.forEach{old->check(db.insertWithOnConflict("preview_record",null,recordValues(old.copy(superseded=true)),SQLiteDatabase.CONFLICT_REPLACE)!=-1L)}
            check(db.insertWithOnConflict("preview_record",null,recordValues(item.copy(superseded=false)),SQLiteDatabase.CONFLICT_REPLACE)!=-1L)
        }
    }
    fun removeRecord(account:String,cid:String){migrateRecords();writableDatabase.delete("preview_record","account=? AND cid=?",arrayOf(account,cid))}
    fun receipts(account:String):List<BatchDownloadReceipt>{
        migrateReceipts(account)
        return rows("SELECT payload FROM batch_receipt WHERE account=? ORDER BY seq",arrayOf(account),BatchDownloadReceipt::class.java)
    }
    fun putReceipts(account:String,items:List<BatchDownloadReceipt>){
        migrateReceipts(account)
        val db=writableDatabase
        transaction(db){items.forEach{check(db.insertWithOnConflict("batch_receipt",null,receiptValues(account,it),SQLiteDatabase.CONFLICT_REPLACE)!=-1L)}}
    }
    fun pendingPlayed(account:String):List<PlayedPending>{
        migratePlayed(account)
        return rows("SELECT payload FROM played_pending WHERE account=? ORDER BY seq",arrayOf(account),PlayedPending::class.java)
    }
    fun addPlayed(account:String,item:PlayedPending){
        migratePlayed(account)
        writableDatabase.insertWithOnConflict("played_pending",null,playedValues(account,item),SQLiteDatabase.CONFLICT_IGNORE)
    }
    fun clearPlayed(account:String,ids:Set<String>){
        migratePlayed(account)
        val db=writableDatabase
        transaction(db){ids.forEach{db.delete("played_pending","account=? AND file_id=?",arrayOf(account,it))}}
    }
    fun seed(account:String,hash:String):String?{
        migrateSeeds(account)
        return readableDatabase.rawQuery("SELECT sha FROM seed_index WHERE account=? AND hash=?",arrayOf(account,hash)).use{if(it.moveToFirst())it.getString(0)else null}
    }
    fun putSeed(account:String,hash:String,sha:String){
        migrateSeeds(account)
        check(writableDatabase.insertWithOnConflict("seed_index",null,seedValues(account,hash,sha),SQLiteDatabase.CONFLICT_REPLACE)!=-1L)
    }
    companion object{
        @Volatile private var instance:PreviewStateDatabase?=null
        fun get(context:Context)=instance?:synchronized(this){instance?:PreviewStateDatabase(context).also{instance=it}}
    }
}
