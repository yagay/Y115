package github.zerorooot.nap511.y115

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import github.zerorooot.nap511.data.model.FileBean
import java.security.MessageDigest
import java.util.Locale

/** Persistent provenance, scoped to the active account. Only verified cloud files are exported. */
class MagnetIndex private constructor(private val app: Context) : SQLiteOpenHelper(app, "y115_magnet_index.db", null, 8) {
    data class IndexedFile(val hash:String,val source:String,val folder:String,val fileId:String,val pickCode:String,val location:String)
    data class Status(val hash:String,val location:String,val verifiedAt:Long)
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE provenance(account TEXT NOT NULL, hash TEXT NOT NULL, source TEXT NOT NULL, folder TEXT NOT NULL, file_id TEXT NOT NULL, pick_code TEXT NOT NULL, location TEXT NOT NULL, verified INTEGER NOT NULL, PRIMARY KEY(account,hash,file_id))")
        db.execSQL("CREATE INDEX provenance_folder ON provenance(account,folder)")
        db.execSQL("CREATE INDEX provenance_source ON provenance(account,source)")
        createLtxTable(db)
        createHistoryTable(db)
        createReverseTable(db)
        createCloudHistoryTable(db)
        createResolvedMetadataTable(db)
        createLtxNameCache(db)
        createLtxVideoMetadata(db)
    }
    private fun createLtxVideoMetadata(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE IF NOT EXISTS ltx_video_metadata(account TEXT NOT NULL,file_id TEXT NOT NULL,pick_code TEXT NOT NULL,sha1 TEXT NOT NULL,size_bytes INTEGER NOT NULL,PRIMARY KEY(account,file_id,pick_code))")
    }
    private fun createLtxNameCache(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE IF NOT EXISTS ltx_name_cache(account TEXT NOT NULL,folder TEXT NOT NULL,name TEXT NOT NULL,payload TEXT NOT NULL,checked INTEGER NOT NULL,PRIMARY KEY(account,folder,name))")
    }
    private val archiveGson=com.google.gson.Gson()
    private fun nameKey(name:String)=name.lowercase(Locale.ROOT)
    internal fun cachedLtxName(account:String,folder:String,name:String,now:Long=System.currentTimeMillis()):List<FileBean>?{
        return readableDatabase.rawQuery("SELECT payload,checked FROM ltx_name_cache WHERE account=? AND folder=? AND name=?",arrayOf(account,folder,nameKey(name))).use{c->
            if(!c.moveToFirst())return@use null
            val files=runCatching{archiveGson.fromJson(c.getString(0),Array<FileBean>::class.java).toList()}.getOrNull()?:return@use null
            val age=now-c.getLong(1)
            files.takeIf{age in 0..(if(files.isEmpty())30_000L else 120_000L)}
        }
    }
    internal fun cacheLtxName(account:String,folder:String,name:String,files:List<FileBean>){
        val db=writableDatabase
        val values=ContentValues().apply{
            put("account",account);put("folder",folder);put("name",nameKey(name));put("payload",archiveGson.toJson(files));put("checked",System.currentTimeMillis())
        }
        db.insertWithOnConflict("ltx_name_cache",null,values,SQLiteDatabase.CONFLICT_REPLACE)
        db.execSQL("DELETE FROM ltx_name_cache WHERE account=? AND rowid IN (SELECT rowid FROM ltx_name_cache WHERE account=? ORDER BY checked DESC LIMIT -1 OFFSET 5000)",arrayOf(account,account))
    }
    internal fun invalidateLtxNames(account:String,folder:String?=null){
        if(account.isBlank())return
        if(folder==null)writableDatabase.delete("ltx_name_cache","account=?",arrayOf(account))
        else writableDatabase.delete("ltx_name_cache","account=? AND folder=?",arrayOf(account,folder))
    }
    private fun createResolvedMetadataTable(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE IF NOT EXISTS resolved_magnet_metadata(account TEXT NOT NULL, hash TEXT NOT NULL, ltx INTEGER NOT NULL, verified INTEGER NOT NULL, PRIMARY KEY(account,hash))")
    }
    private fun createLtxTable(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE IF NOT EXISTS ltx_evidence(account TEXT NOT NULL, hash TEXT NOT NULL, PRIMARY KEY(account,hash))")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion:Int, newVersion:Int) {
        if(oldVersion<8)createLtxVideoMetadata(db)
        if(oldVersion<7)createLtxNameCache(db)
        if(oldVersion<6)createResolvedMetadataTable(db)
        if(oldVersion<5)createCloudHistoryTable(db)
        if(oldVersion<4)createReverseTable(db)
        if(oldVersion<2)createLtxTable(db)
        if(oldVersion<3){
            createHistoryTable(db)
            db.execSQL("INSERT OR IGNORE INTO download_history(account,hash,location,confirmed) SELECT account,hash,location,MAX(verified) FROM provenance WHERE verified>0 GROUP BY account,hash,location")
        }
    }
    private fun createHistoryTable(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE IF NOT EXISTS download_history(account TEXT NOT NULL, hash TEXT NOT NULL, location TEXT NOT NULL, confirmed INTEGER NOT NULL, PRIMARY KEY(account,hash,location))")
    }
    private fun putHistory(db:SQLiteDatabase,account:String,hash:String,location:String,at:Long):Boolean {
        if(account.isBlank()||!validHash(hash)||location !in setOf("downloaded","saved","played","temp")||at<=0)return false
        val values=ContentValues().apply{put("account",account);put("hash",hash);put("location",location);put("confirmed",at)}
        return db.insertWithOnConflict("download_history",null,values,SQLiteDatabase.CONFLICT_IGNORE)!=-1L
    }
    /** Positive completion evidence survives rename, move, deletion and live index expiry. */
    fun recordCompleted(account:String,hashes:Iterable<String>){
        if(account.isBlank())return
        val db=writableDatabase
        var changed=false
        val now=System.currentTimeMillis()
        db.beginTransaction()
        try{
            hashes.map{it.lowercase(Locale.ROOT)}.distinct().forEach{hash->
                if(putHistory(db,account,hash,"downloaded",now))changed=true
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        if(changed){signal();UnifiedLog.event("magnet_index","completion_history_saved",code=hashes.distinct().size)}
    }
    fun migrateCompletedPreviews(account:String){
        if(account.isBlank())return
        val prefs=app.getSharedPreferences(PREFS,0)
        val key="completion_migrated_v3_"+account
        if(prefs.getBoolean(key,false))return
        recordCompleted(account,PreviewStore(app).records(account).filter{it.completedProof}.map{it.hash})
        prefs.edit().putBoolean(key,true).apply()
    }
    /** Backfill once per account. New completed tasks already call putHistory in saveCloudHistory. */
    @Synchronized fun migrateCompletedCloudHistory(account:String){
        if(account.isBlank())return
        val prefs=app.getSharedPreferences(PREFS,0)
        val key="cloud_completion_migrated_v1_"+account
        if(prefs.getBoolean(key,false))return
        val hashes=mutableSetOf<String>()
        readableDatabase.rawQuery("""SELECT hash,payload FROM cloud_history c
            WHERE account=? AND type='CompletedList' AND NOT EXISTS
            (SELECT 1 FROM download_history d WHERE d.account=c.account AND d.hash=c.hash AND d.location='downloaded')""",
            arrayOf(account)).use{cursor->
            while(cursor.moveToNext()){
                val hash=cursor.getString(0)
                if(hash in hashes)continue
                val task=runCatching{historyGson.fromJson(cursor.getString(1),github.zerorooot.nap511.data.model.OfflineTask::class.java)}.getOrNull()?:continue
                if(task.status==2&&hash.equals(task.infoHash,true))hashes.add(hash)
            }
        }
        if(hashes.isNotEmpty())recordCompleted(account,hashes)
        prefs.edit().putBoolean(key,true).apply()
    }
    fun historySnapshot(account:String):List<Status>{
        if(account.isBlank())return emptyList()
        return readableDatabase.rawQuery("SELECT hash,location,confirmed FROM download_history WHERE account=? ORDER BY hash,location",arrayOf(account)).use{c->
            buildList{while(c.moveToNext())add(Status(c.getString(0),"history_"+c.getString(1),c.getLong(2)))}
        }
    }
    fun hasCompletedHistory(account:String,hash:String):Boolean=account.isNotBlank()&&validHash(hash)&&readableDatabase.rawQuery(
        "SELECT 1 FROM download_history WHERE account=? AND hash=? LIMIT 1",arrayOf(account,hash)).use{it.moveToFirst()}
    /** Persist negative results only after the entire hash-verified metadata was read. */
    fun recordResolvedMetadata(account:String,hash:String,hasLtx:Boolean){
        if(account.isBlank()||!validHash(hash))return
        if(resolvedLtx(account,hash)==hasLtx)return
        val db=writableDatabase
        db.beginTransaction()
        try{
            val v=ContentValues().apply{
                put("account",account);put("hash",hash);put("ltx",if(hasLtx)1 else 0);put("verified",System.currentTimeMillis())
            }
            check(db.insertWithOnConflict("resolved_magnet_metadata",null,v,SQLiteDatabase.CONFLICT_REPLACE)!=-1L)
            if(hasLtx)putLtx(db,account,hash)
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        signal()
    }
    fun resolvedLtx(account:String,hash:String):Boolean?{
        if(account.isBlank()||!validHash(hash))return null
        // Observed names are a classification hint, not authority for a new download.
        return readableDatabase.rawQuery("SELECT ltx FROM resolved_magnet_metadata WHERE account=? AND hash=?",arrayOf(account,hash)).use{
            if(it.moveToFirst())it.getInt(0)==1 else null
        }
    }
    fun hasVerifiedLtx(account:String,hash:String):Boolean=resolvedLtx(account,hash)==true
    fun hasPreferredCompletedHistory(account:String,hash:String):Boolean=preferLocalHistory(account)&&
        (hasCompletedHistory(account,hash)||cloudHistory(account,hash=hash,completedOnly=true).any{it.task.status==2})
    fun localCompletedName(account:String,hash:String):String?=
        cloudHistory(account,hash=hash,completedOnly=true).firstOrNull{it.task.status==2}?.task?.name
    fun historyCount(account:String):Int{
        if(account.isBlank())return 0
        return readableDatabase.rawQuery("SELECT COUNT(DISTINCT hash) FROM download_history WHERE account=?",arrayOf(account)).use{if(it.moveToFirst())it.getInt(0) else 0}
    }
    private fun containsLtx(name:String)=java.text.Normalizer.normalize(name,java.text.Normalizer.Form.NFKC).contains("LTX",ignoreCase=true)
    private fun putLtx(db:SQLiteDatabase,account:String,hash:String):Boolean {
        val v=ContentValues().apply{put("account",account);put("hash",hash)}
        return db.insertWithOnConflict("ltx_evidence",null,v,SQLiteDatabase.CONFLICT_IGNORE)!=-1L
    }
    /** Positive metadata evidence is independent of file ownership and survives file deletion. */
    fun recordLtx(account:String,hash:String,names:Iterable<String>){
        val key=hash.lowercase(Locale.ROOT)
        if(account.isBlank()||!validHash(key)||!names.any(::containsLtx))return
        if(putLtx(writableDatabase,account,key))signal()
    }
    fun ltxHashes(account:String):Set<String> {
        if(account.isBlank())return emptySet()
        return readableDatabase.rawQuery("SELECT hash FROM ltx_evidence WHERE account=? ORDER BY hash LIMIT 200000",arrayOf(account)).use{c->
            buildSet{while(c.moveToNext())add(c.getString(0))}
        }
    }
    private fun signal() { runCatching { app.contentResolver.notifyChange(URI,null) } }
    private fun validHash(hash:String)=hash.matches(Regex("[0-9a-f]{40}"))
    private fun validFile(file:FileBean)=file.fileId.isNotBlank()&&DirectoryScope.validId(file.fileId)&&file.fileId!="0"&&file.pickCode.isNotBlank()&&MagnetFilter.isVideo(file.name,file.isVideo==1)
    private fun put(db:SQLiteDatabase,account:String,hash:String,source:String,folder:String,id:String,pick:String,location:String,verified:Long){
        val v=ContentValues().apply{
            put("account",account);put("hash",hash);put("source",source);put("folder",folder)
            put("file_id",id);put("pick_code",pick);put("location",location);put("verified",verified)
        }
        check(db.insertWithOnConflict("provenance",null,v,SQLiteDatabase.CONFLICT_REPLACE)!=-1L)
        if(verified>0L)putHistory(db,account,hash,location,verified)
    }
    fun recordScan(account:String,hash:String,source:String,scan:PreviewScan,expectedEpoch:Long=epoch()) {
        if(account.isBlank()||!validHash(hash)||!DirectoryScope.validId(source)||source=="0")return
        val db=writableDatabase
        db.beginTransaction()
        try{
            if(expectedEpoch!=epoch())return
            if(!scan.truncated) db.execSQL("UPDATE provenance SET verified=0 WHERE account=? AND hash=? AND source=? AND location='temp'",arrayOf(account,hash,source))
            val now=System.currentTimeMillis()
            if(scan.files.any{validFile(it.file)&&containsLtx(it.file.name)})putLtx(db,account,hash)
            scan.files.filter{validFile(it.file)}.forEach{entry->
                put(db,account,hash,source,entry.parent,entry.file.fileId,entry.file.pickCode,"temp",now)
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        signal()
    }
    fun recordMove(account:String,hash:String,source:String,folder:String,id:String,pick:String,location:String,confirmed:Boolean){
        if(account.isBlank()||!validHash(hash)||id=="0"||!DirectoryScope.validId(id)||pick.isBlank()||folder=="0"||!DirectoryScope.validId(folder)||location !in setOf("saved","played"))return
        put(writableDatabase,account,hash,source,folder,id,pick,location,if(confirmed)System.currentTimeMillis() else 0L)
        signal()
    }
    /** Persist confirmed large-video identity and every independently established hash link. */
    internal fun confirmLtxVideo(account:String,hash:String,source:String,target:String,file:FileBean,minMb:Int,sourceFile:FileBean=file){
        check(account.isNotBlank()&&validHash(hash)&&validFile(file)&&DirectoryScope.validId(source)&&source!="0"&&DirectoryScope.validId(target)&&target!="0"){"LTX 文件关联身份无效"}
        check(LtxArchivePolicy.accepts(file.size,file.name,file.isVideo==1,minMb)){"LTX 视频大小待核实"}
        val db=writableDatabase
        db.beginTransaction()
        try{
            val hashes=linkedMapOf(hash to source)
            db.rawQuery("SELECT hash,source FROM provenance WHERE account=? AND ((file_id=? AND pick_code=?) OR (file_id=? AND pick_code=?))",arrayOf(account,file.fileId,file.pickCode,sourceFile.fileId,sourceFile.pickCode)).use{cursor->
                while(cursor.moveToNext())if(validHash(cursor.getString(0)))hashes.putIfAbsent(cursor.getString(0),cursor.getString(1))
            }
            val now=System.currentTimeMillis()
            for((linked,origin) in hashes){
                put(db,account,linked,origin,target,file.fileId,file.pickCode,"saved",now)
                putLtx(db,account,linked)
            }
            val values=ContentValues().apply{put("account",account);put("file_id",file.fileId);put("pick_code",file.pickCode);put("sha1",file.sha1);put("size_bytes",file.size.toLong())}
            check(db.insertWithOnConflict("ltx_video_metadata",null,values,SQLiteDatabase.CONFLICT_REPLACE)!=-1L){"LTX 视频元数据保存失败"}
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        signal()
        UnifiedLog.event("magnet_index","ltx_video_links_confirmed")
    }
    fun invalidateSource(account:String,source:String){
        writableDatabase.execSQL("UPDATE provenance SET verified=0 WHERE account=? AND source=? AND location='temp'",arrayOf(account,source))
        signal()
    }
    /** A successful move supplies a new location hint, not fresh proof of file identity.
     * Keep hash, source, PickCode and classification intact for later exact verification. */
    private fun relocateIds(account:String,ids:Collection<String>,destination:String){
        if(account.isBlank()||ids.isEmpty())return
        if(!DirectoryScope.validId(destination)||destination=="0"){invalidateIds(account,ids);return}
        val db=writableDatabase
        db.beginTransaction()
        try{
            ids.filter{DirectoryScope.validId(it)&&it!="0"}.distinct().forEach{id->
                db.execSQL("UPDATE provenance SET verified=0 WHERE account=? AND (file_id=? OR folder=? OR (source=? AND location=\'temp\'))",arrayOf(account,id,id,id))
                db.execSQL("UPDATE provenance SET folder=? WHERE account=? AND file_id=?",arrayOf(destination,account,id))
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        signal()
    }
    fun invalidateIds(account:String,ids:Collection<String>){
        if(account.isBlank()||ids.isEmpty())return
        val db=writableDatabase
        db.beginTransaction()
        try{
            ids.filter{DirectoryScope.validId(it)&&it!="0"}.distinct().forEach{id->
                db.execSQL("UPDATE provenance SET verified=0 WHERE account=? AND (file_id=? OR folder=? OR (source=? AND location=\'temp\'))",arrayOf(account,id,id,id))
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        signal()
    }
    private fun createCloudHistoryTable(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE IF NOT EXISTS cloud_history(account TEXT NOT NULL,hash TEXT NOT NULL,added INTEGER NOT NULL,type TEXT NOT NULL,resource TEXT NOT NULL,parent TEXT NOT NULL,payload TEXT NOT NULL,seen INTEGER NOT NULL,PRIMARY KEY(account,hash,added,type,resource,parent))")
        db.execSQL("CREATE INDEX IF NOT EXISTS cloud_history_resource ON cloud_history(account,resource)")
        db.execSQL("CREATE INDEX IF NOT EXISTS cloud_history_hash ON cloud_history(account,hash,type)")
    }
    private val historyGson=com.google.gson.Gson()
    data class CloudHistoryRow(val task:github.zerorooot.nap511.data.model.OfflineTask,val type:github.zerorooot.nap511.data.model.OfflineTaskType,val seen:Long)
    fun saveCloudHistory(account:String,type:github.zerorooot.nap511.data.model.OfflineTaskType,tasks:List<github.zerorooot.nap511.data.model.OfflineTask>):Int{
        if(account.isBlank())return 0
        Ed2kHistory.get(app).rememberTasks(account,type,tasks)
        val db=writableDatabase
        var added=0
        val now=System.currentTimeMillis()
        db.beginTransaction()
        try{
            for(task in tasks){
                if(task.url.isNotBlank()&&!task.url.startsWith("magnet:",true))continue
                val hash=task.infoHash.lowercase(Locale.ROOT)
                if(!validHash(hash))continue
                val args=arrayOf(account,hash,task.addTime.toString(),type.name,task.fileId,task.wpPathId)
                val exists=db.rawQuery("SELECT 1 FROM cloud_history WHERE account=? AND hash=? AND added=? AND type=? AND resource=? AND parent=?",args).use{it.moveToFirst()}
                val v=ContentValues().apply{
                    put("account",account);put("hash",hash);put("added",task.addTime);put("type",type.name)
                    put("resource",task.fileId);put("parent",task.wpPathId);put("payload",historyGson.toJson(task));put("seen",now)
                }
                check(db.insertWithOnConflict("cloud_history",null,v,SQLiteDatabase.CONFLICT_REPLACE)!=-1L)
                if(!exists)added++
                if(containsLtx(task.name))putLtx(db,account,hash)
                if(type==github.zerorooot.nap511.data.model.OfflineTaskType.CompletedList&&task.status==2)putHistory(db,account,hash,"downloaded",now)
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        if(tasks.isNotEmpty())signal()
        return added
    }
    fun cloudHistory(account:String,hash:String?=null,resource:String?=null,completedOnly:Boolean=false):List<CloudHistoryRow>{
        if(account.isBlank())return emptyList()
        val where=mutableListOf("account=?")
        val args=mutableListOf(account)
        if(hash!=null){where.add("hash=?");args.add(hash.lowercase(Locale.ROOT))}
        if(resource!=null){where.add("resource=?");args.add(resource)}
        if(completedOnly){where.add("type=?");args.add("CompletedList")}
        return readableDatabase.rawQuery("SELECT payload,type,seen FROM cloud_history WHERE "+where.joinToString(" AND ")+" ORDER BY seen DESC",args.toTypedArray()).use{c->
            buildList{while(c.moveToNext()){
                runCatching{CloudHistoryRow(historyGson.fromJson(c.getString(0),github.zerorooot.nap511.data.model.OfflineTask::class.java),
                    github.zerorooot.nap511.data.model.OfflineTaskType.valueOf(c.getString(1)),c.getLong(2))}.getOrNull()?.let{add(it)}
            }}
        }
    }
    fun cloudHistoryCount(account:String):Int=readableDatabase.rawQuery("SELECT COUNT(DISTINCT hash) FROM cloud_history WHERE account=?",arrayOf(account)).use{if(it.moveToFirst())it.getInt(0)else 0}
    fun historySyncPage(account:String,type:String):Int=app.getSharedPreferences(PREFS,0).getInt("cloud_sync_page_${account}_$type",1)
    fun setHistorySyncPage(account:String,type:String,page:Int){
        check(app.getSharedPreferences(PREFS,0).edit().putInt("cloud_sync_page_${account}_$type",page).commit()){"历史同步进度保存失败"}
    }
    fun ed2kCloudHistoryRowCount(account:String):Int=Ed2kHistory.get(app).counts(account).cloudRows
    fun cloudHistoryRowCount(account:String):Int=readableDatabase.rawQuery("SELECT COUNT(*) FROM cloud_history WHERE account=?",arrayOf(account)).use{if(it.moveToFirst())it.getInt(0)else 0}
    fun historySyncSummary(account:String):String=app.getSharedPreferences(PREFS,0).getString("cloud_sync_summary_$account","").orEmpty()
    fun saveHistorySyncSummary(account:String,summary:String){app.getSharedPreferences(PREFS,0).edit().putString("cloud_sync_summary_$account",summary).apply()}
    fun historySyncTime(account:String):Long=app.getSharedPreferences(PREFS,0).getLong("cloud_sync_time_$account",0L)
    fun markHistorySynced(account:String){app.getSharedPreferences(PREFS,0).edit().putLong("cloud_sync_time_$account",System.currentTimeMillis()).apply()}
    fun preferLocalHistory(account:String)=app.getSharedPreferences(PREFS,0).getBoolean("prefer_cloud_history_$account",true)
    fun setPreferLocalHistory(account:String,enabled:Boolean){app.getSharedPreferences(PREFS,0).edit().putBoolean("prefer_cloud_history_$account",enabled).apply()}
    private fun createReverseTable(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE IF NOT EXISTS reverse_task(account TEXT NOT NULL, resource TEXT NOT NULL, hash TEXT NOT NULL, name TEXT, PRIMARY KEY(account,resource,hash))")
        db.execSQL("CREATE INDEX IF NOT EXISTS provenance_file ON provenance(account,file_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS provenance_pick ON provenance(account,pick_code)")
    }
    data class ReverseTask(val hash:String,val name:String?)
    /** Historical identity, independent of freshness and never a proof of a live file. */
    fun rememberReverseTask(account:String,id:String,hash:String,name:String?){
        if(account.isBlank()||!DirectoryScope.validId(id)||id=="0"||!validHash(hash))return
        val values=ContentValues().apply{
            put("account",account);put("resource",id);put("hash",hash);put("name",MagnetTitlePolicy.valid(hash,name))
        }
        writableDatabase.insertWithOnConflict("reverse_task",null,values,SQLiteDatabase.CONFLICT_REPLACE)
    }
    fun reverseTasks(account:String,id:String):List<ReverseTask>{
        if(account.isBlank()||!DirectoryScope.validId(id)||id=="0")return emptyList()
        return readableDatabase.rawQuery("SELECT hash,name FROM reverse_task WHERE account=? AND resource=?",arrayOf(account,id)).use{c->
            buildList{while(c.moveToNext())add(ReverseTask(c.getString(0),c.getString(1)))}
        }
    }
    fun reverseHashes(account:String,id:String,isFolder:Boolean,pickCode:String=""):Set<String>{
        if(account.isBlank()||!DirectoryScope.validId(id)||id=="0")return emptySet()
        val sql=if(isFolder)"SELECT DISTINCT hash FROM provenance WHERE account=? AND (source=? OR folder=?)"
            else if(pickCode.isNotBlank())"SELECT DISTINCT hash FROM provenance WHERE account=? AND file_id=? AND pick_code=?"
            else "SELECT DISTINCT hash FROM provenance WHERE account=? AND file_id=?"
        val args=if(isFolder)arrayOf(account,id,id)else if(pickCode.isNotBlank())arrayOf(account,id,pickCode)else arrayOf(account,id)
        return readableDatabase.rawQuery(sql,args).use{c->buildSet{while(c.moveToNext())c.getString(0).takeIf(::validHash)?.let{add(it)}}}
    }
    fun hasLtx(account:String,hash:String):Boolean=validHash(hash)&&readableDatabase.rawQuery(
        "SELECT 1 FROM ltx_evidence WHERE account=? AND hash=? LIMIT 1",arrayOf(account,hash)).use{it.moveToFirst()}
    internal fun archivedSourceHashes(account:String,source:String):Set<String> =
        readableDatabase.rawQuery("SELECT DISTINCT p.hash FROM provenance p JOIN ltx_video_metadata v ON v.account=p.account AND v.file_id=p.file_id AND v.pick_code=p.pick_code WHERE p.account=? AND p.source=? AND p.location=\'saved\'",arrayOf(account,source)).use{c->
            buildSet{while(c.moveToNext())c.getString(0).takeIf(::validHash)?.let{add(it)}}
        }
    internal fun hasExactProvenance(account:String,hash:String,id:String,pick:String):Boolean=
        readableDatabase.rawQuery("SELECT 1 FROM provenance WHERE account=? AND hash=? AND file_id=? AND pick_code=? LIMIT 1",arrayOf(account,hash,id,pick)).use{it.moveToFirst()}
    fun tracked(account:String,location:String,hash:String?=null):List<IndexedFile>{
        val rows=mutableListOf<IndexedFile>()
        val sql="SELECT hash,source,folder,file_id,pick_code,location FROM provenance WHERE account=? AND location=?"
        readableDatabase.rawQuery(sql+if(hash==null)"" else " AND hash=?",if(hash==null)arrayOf(account,location) else arrayOf(account,location,hash)).use{c->
            while(c.moveToNext())rows.add(IndexedFile(c.getString(0),c.getString(1),c.getString(2),c.getString(3),c.getString(4),c.getString(5)))
        }
        return rows
    }
    /** Refresh or repair an existing identity without changing its original classification. */
    internal fun repairLocatedFile(account:String,expected:IndexedFile,folder:String,file:FileBean,expectedEpoch:Long):Boolean{
        if(account.isBlank()||!validHash(expected.hash)||!DirectoryScope.validId(folder)||folder=="0"||
            !validFile(file)||file.fileId!=expected.fileId||file.pickCode!=expected.pickCode||
            !DirectoryScope.fileBelongs(folder,file.parentId,file.categoryId))return false
        val db=writableDatabase
        var changed=false
        db.beginTransaction()
        try{
            if(expectedEpoch!=epoch())return false
            val now=System.currentTimeMillis()
            val values=ContentValues().apply{put("folder",folder);put("verified",now)}
            changed=db.update("provenance",values,
                "account=? AND hash=? AND source=? AND folder=? AND file_id=? AND pick_code=? AND location=?",
                arrayOf(account,expected.hash,expected.source,expected.folder,expected.fileId,expected.pickCode,expected.location))>0
            if(changed){
                putHistory(db,account,expected.hash,expected.location,now)
                if(containsLtx(file.name))putLtx(db,account,expected.hash)
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        if(changed)signal()
        return changed
    }
    fun verifyMoved(account:String,folder:String,location:String,expected:List<IndexedFile>,files:List<FileBean>,expectedEpoch:Long=epoch()){
        val actual=files.filter(::validFile).associateBy{it.fileId}
        val db=writableDatabase
        db.beginTransaction()
        try{
            if(expectedEpoch!=epoch())return
            val now=System.currentTimeMillis()
            expected.forEach{row->
                val verified=if(actual[row.fileId]?.pickCode==row.pickCode)now else 0L
                if(verified>0L)putHistory(db,account,row.hash,location,verified)
                if(verified>0L&&validHash(row.hash)&&actual[row.fileId]?.name?.let(::containsLtx)==true)putLtx(db,account,row.hash)
                db.execSQL("UPDATE provenance SET verified=? WHERE account=? AND hash=? AND folder=? AND file_id=? AND pick_code=? AND location=?",arrayOf<Any>(verified,account,row.hash,folder,row.fileId,row.pickCode,location))
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        signal()
    }
    fun snapshot(account:String,now:Long=System.currentTimeMillis()):List<Status>{
        val rows=mutableListOf<Status>()
        readableDatabase.rawQuery("SELECT hash,location,MAX(verified) FROM provenance WHERE account=? AND verified>? AND verified<=? GROUP BY hash,location ORDER BY hash,location",arrayOf(account,(now-MAX_AGE).toString(),now.toString())).use{c->
            while(c.moveToNext())rows.add(Status(c.getString(0),c.getString(1),c.getLong(2)))
        }
        return rows
    }
    /** Bounded, account-scoped read; never exports filenames or credentials. */
    fun verifiedMatches(account: String, hashes: List<String>): Set<String> {
        if (account.isBlank() || hashes.isEmpty()) return emptySet()
        require(hashes.size <= 256 && hashes.all(::validHash))
        val now = System.currentTimeMillis()
        val placeholders = hashes.joinToString(",") { "?" }
        val args = listOf(account, (now - MAX_AGE).toString(), now.toString()) + hashes
        return readableDatabase.rawQuery(
            "SELECT DISTINCT hash FROM provenance WHERE account=? AND verified>? AND verified<=? AND hash IN ($placeholders)",
            args.toTypedArray()
        ).use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
    }
    fun javDbBridgeEnabled(): Boolean = app.getSharedPreferences(PREFS, 0).getBoolean("official_javdb", false)
    fun setJavDbBridgeEnabled(enabled: Boolean) {
        app.getSharedPreferences(PREFS, 0).edit().putBoolean("official_javdb", enabled).apply()
        signal()
    }
    fun verifiedCount(account:String,now:Long=System.currentTimeMillis()):Int{
        if(account.isBlank())return 0
        return readableDatabase.rawQuery("SELECT COUNT(DISTINCT hash) FROM provenance WHERE account=? AND verified>? AND verified<=?",
            arrayOf(account,(now-MAX_AGE).toString(),now.toString())).use{if(it.moveToFirst())it.getInt(0) else 0}
    }
    data class RebuildOutcome(val time:Long,val progress:MagnetIndexProgress)
    fun lastOutcome(account:String):RebuildOutcome?{
        if(account.isBlank())return null
        val p=app.getSharedPreferences(PREFS,0)
        val prefix="outcome_"+account+"_"
        val time=p.getLong(prefix+"time",0L)
        if(time==0L)return null
        return RebuildOutcome(time,MagnetIndexProgress(p.getString(prefix+"stage","").orEmpty(),
            checked=p.getInt(prefix+"checked",0),unresolved=p.getInt(prefix+"unresolved",0),
            errors=p.getInt(prefix+"errors",0),verified=p.getInt(prefix+"verified",0),reason=p.getString(prefix+"reason","").orEmpty()))
    }
    fun saveOutcome(account:String,progress:MagnetIndexProgress){
        if(account.isBlank())return
        val prefix="outcome_"+account+"_"
        app.getSharedPreferences(PREFS,0).edit().putLong(prefix+"time",System.currentTimeMillis())
            .putString(prefix+"stage",progress.stage).putInt(prefix+"checked",progress.checked)
            .putInt(prefix+"unresolved",progress.unresolved).putInt(prefix+"errors",progress.errors)
            .putInt(prefix+"verified",progress.verified).putString(prefix+"reason",progress.reason).apply()
    }
    fun incrementalEnabled():Boolean=app.getSharedPreferences(PREFS,0).getBoolean("incremental_scan",false)
    fun setIncrementalEnabled(value:Boolean){app.getSharedPreferences(PREFS,0).edit().putBoolean("incremental_scan",value).apply()}
    private fun auditPrefs()=app.getSharedPreferences("magnet_directory_audit_v1",0)
    fun auditAt(account:String,key:String):Long=auditPrefs().getLong(account+":"+key,0L)
    fun auditDone(account:String,key:String,at:Long=System.currentTimeMillis()){
        auditPrefs().edit().putLong(account+":"+key,at).apply()
    }
    fun auditStart(account:String):Long {
        val prefs=auditPrefs()
        val key=account+":started"
        val old=prefs.getLong(key,0L)
        if(old>0)return old
        val now=System.currentTimeMillis()
        prefs.edit().putLong(key,now).commit()
        return now
    }
    fun auditFinish(account:String){auditPrefs().edit().remove(account+":started").apply()}
    fun scanParallelism():Int=IndexScanPolicy.parallelism(app.getSharedPreferences(PREFS,0).getInt("scan_parallelism",IndexScanPolicy.DEFAULT_PARALLELISM))
    fun setScanParallelism(value:Int){app.getSharedPreferences(PREFS,0).edit().putInt("scan_parallelism",IndexScanPolicy.parallelism(value)).apply()}
    fun enabled():Boolean=app.getSharedPreferences(PREFS,0).getBoolean("enabled",false)
    fun setEnabled(value:Boolean){
        app.getSharedPreferences(PREFS,0).edit().putBoolean("enabled",value).apply()
        signal()
    }
    fun lastAttempt(account:String):Long=app.getSharedPreferences(PREFS,0).getLong("attempt_"+account,0L)
    fun markAttempted(account:String){app.getSharedPreferences(PREFS,0).edit().putLong("attempt_"+account,System.currentTimeMillis()).apply()}
    fun lastRebuild(account:String):Long=app.getSharedPreferences(PREFS,0).getLong("rebuild_"+account,0L)
    fun markRebuilt(account:String){app.getSharedPreferences(PREFS,0).edit().putLong("rebuild_"+account,System.currentTimeMillis()).apply();signal()}
    companion object {
        val URI:Uri=Uri.parse("content://com.yagay.y115.magnetindex/snapshot")
        const val MAX_AGE=24L*60*60*1000
        private const val PREFS="y115_magnet_link"
        private val mutationEpoch=java.util.concurrent.atomic.AtomicLong(0)
        fun epoch():Long=mutationEpoch.get()
        @Volatile private var instance:MagnetIndex?=null
        @Volatile private var appContext:Context?=null
        fun initialize(context:Context){appContext=context.applicationContext}
        fun cacheCloudTasks(account:String,type:github.zerorooot.nap511.data.model.OfflineTaskType,tasks:List<github.zerorooot.nap511.data.model.OfflineTask>){
            val app=appContext?:return
            runCatching{get(app).saveCloudHistory(account,type,tasks)}.onFailure{UnifiedLog.event("magnet_index","cloud_history_save_failed",error=it)}
        }
        fun recordCompletedTasks(account:String,tasks:List<github.zerorooot.nap511.data.model.OfflineTask>){
            val app=appContext?:return
            val hashes=CompletedMagnetEvidence.hashes(tasks)
            if(hashes.isEmpty())return
            runCatching{
                val index=get(app)
                index.recordCompleted(account,hashes)
                val batchRoots=PreviewStore(app).batchReceipts(account).map{it.root}.toSet()
                for(task in tasks){
                    val hash=task.infoHash.lowercase(Locale.ROOT)
                    if(task.status!=2||hash !in hashes||task.fileId in batchRoots)continue
                    index.rememberReverseTask(account,task.fileId,hash,task.name)
                    index.recordLtx(account,hash,listOf(task.name))
                }
            }.onFailure{UnifiedLog.event("magnet_index","completion_history_failed",error=it)}
        }
        fun sessionChanged(){appContext?.let{runCatching{it.contentResolver.notifyChange(URI,null)};Ed2kHistory.notify(it)}}
        fun observeEd2k(account:String,cid:String,page:github.zerorooot.nap511.data.model.FilesBean,expectedEpoch:Long){
            appContext?.let{Ed2kHistory.observeExisting(it,account,cid,page,expectedEpoch)}
        }
        fun get(context:Context):MagnetIndex=instance?:synchronized(this){instance?:MagnetIndex(context.applicationContext).also{instance=it}}
        fun invalidateArchiveNames(account:String,folder:String?=null){
            LtxDestinationNames.invalidate(account,folder)
            val app=appContext?:return
            if(!app.getDatabasePath("y115_magnet_index.db").exists())return
            runCatching{get(app).invalidateLtxNames(account,folder)}.onFailure{UnifiedLog.event("magnet_index","ltx_name_invalidate_failed",error=it)}
        }
        fun relocateRemote(account:String,ids:Collection<String>,destination:String){
            appContext?.let{Ed2kHistory.invalidateExisting(it,account,ids)}
            LtxDestinationNames.onMove(account,ids,destination)
            val app=appContext?:return
            if(!app.getDatabasePath("y115_magnet_index.db").exists())return
            mutationEpoch.incrementAndGet()
            runCatching{get(app).invalidateLtxNames(account,destination);get(app).relocateIds(account,ids,destination)}.onFailure{
                UnifiedLog.event("magnet_index","move_index_update_failed",error=it)
                runCatching{get(app).invalidateIds(account,ids)}
            }
        }
        fun invalidateRemote(account:String,ids:Collection<String>){
            appContext?.let{Ed2kHistory.invalidateExisting(it,account,ids)}
            LtxDestinationNames.invalidate(account)
            val app=appContext?:return
            if(!app.getDatabasePath("y115_magnet_index.db").exists())return
            mutationEpoch.incrementAndGet()
            runCatching{get(app).invalidateLtxNames(account);get(app).invalidateIds(account,ids)}.onFailure{UnifiedLog.event("magnet_index","invalidate_failed",error=it)}
        }
        fun token(namespace:String,rows:List<Status>):String {
            val digest=MessageDigest.getInstance("SHA-256")
            digest.update(namespace.toByteArray(Charsets.UTF_8))
            rows.forEach{digest.update(("\n"+it.hash+":"+it.location+":"+it.verifiedAt).toByteArray(Charsets.UTF_8))}
            return digest.digest().joinToString(""){"%02x".format(Locale.ROOT,it.toInt() and 255)}
        }
    }
}
