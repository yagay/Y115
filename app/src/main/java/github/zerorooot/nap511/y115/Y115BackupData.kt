package github.zerorooot.nap511.y115

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.google.gson.Gson
import org.json.JSONArray
import org.json.JSONObject

/** Account-local logical backup. No executable queue, credentials, cookies or active preview records. */
internal object Y115BackupData {
    private data class Table(val name:String,val columns:List<String>,val keys:List<String>,val newest:String?=null)
    private fun t(name:String,columns:String,keys:String,newest:String?=null)=Table(name,columns.split(" "),keys.split(" "),newest)
    private val tables=listOf(
        t("download_history","hash location confirmed","hash location"),
        t("provenance","hash source folder file_id pick_code location","hash file_id"),
        t("ltx_evidence","hash","hash"),
        t("resolved_magnet_metadata","hash ltx verified","hash","verified"),
        t("reverse_task","resource hash name","resource hash"),
        t("cloud_history","hash added type resource parent payload seen","hash added type resource parent","seen")
    )
    private val numeric=setOf("confirmed","ltx","verified","added","seen")
    private val scopeKeys=setOf("scope_","scope_names_","scope_recursive_","scope_repair_","scope_auto_","scope_minutes_","scope_pages_","scope_delay_","scope_paused_")
    private val hashPattern=Regex("[0-9a-f]{40}")
    private val safeLocations=setOf("saved","played","temp","downloaded")
    fun export(context:Context,account:String,session:SessionGuard):ByteArray {
        val db=MagnetIndex.get(context).writableDatabase
        val data=JSONObject()
        db.beginTransaction()
        try{
            for(t in tables){
                session.requireValid()
                val rows=JSONArray()
                db.query(t.name,t.columns.toTypedArray(),"account=?",arrayOf(account),null,null,t.keys.joinToString(",")).use{c->
                    while(c.moveToNext()){
                        check(rows.length()<500000)
                        val row=JSONArray()
                        t.columns.forEachIndexed{i,_->row.put(if(c.isNull(i))JSONObject.NULL else c.getString(i))}
                        rows.put(row)
                    }
                }
                data.put(t.name,rows)
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        // Archive inert task history, not the executable queue or active retry state.
        val archive=linkedMapOf<String,JSONObject>()
        val previous=archive(context,account)
        for(i in 0 until previous.length()){
            val row=previous.optJSONObject(i)?:continue
            row.optString("hash").takeIf{it.matches(hashPattern)}?.let{archive[it]=row}
        }
        MagnetQueueDatabase.get(context).read(account,"active=0 AND refresh=0").filter{
            !it.active&&it.state in setOf(MagnetQueueState.LOCAL_EXISTING,MagnetQueueState.SKIPPED,MagnetQueueState.FAILED,MagnetQueueState.LOCAL)
        }.forEach{task->
            if(task.hash.matches(hashPattern))archive[task.hash]=JSONObject().put("hash",task.hash).put("title",task.title)
                .put("state",task.state.name).put("detail",task.detail).put("completion",task.completionKnown)
        }
        val tasks=JSONArray(archive.toSortedMap().values.toList())
        val scope=JSONObject()
        val p=context.getSharedPreferences("y115_cloud_history_settings",0)
        scopeKeys.sorted().forEach{k->p.all[k+account]?.let{v->if(v is String||v is Boolean||v is Int)scope.put(k,v)}}
        val manual=JSONObject()
        val prefix="manual:$account:"
        context.getSharedPreferences("y115_location_repair_v1",0).all.toSortedMap().forEach{(key,value)->
            if(key.startsWith(prefix)&&key.removePrefix(prefix).matches(hashPattern)&&value is String&&DirectoryScope.validId(value)&&value!="0")
                manual.put(key.removePrefix(prefix),value)
        }
        session.requireValid()
        return JSONObject().put("format",1).put("app","Y115").put("account",account).put("tables",data)
            .put("taskArchive",tasks).put("scope",scope).put("manual",manual).toString().toByteArray(Charsets.UTF_8)
            .also{require(it.size<=CloudBackupCrypto.MAX_PLAIN)}
    }
    fun restore(context:Context,account:String,session:SessionGuard,bytes:ByteArray):Int {
        require(bytes.size in 1..CloudBackupCrypto.MAX_PLAIN)
        val root=JSONObject(bytes.toString(Charsets.UTF_8))
        require(root.getInt("format")==1&&root.getString("app")=="Y115"&&root.getString("account")==account)
        val data=root.getJSONObject("tables")
        val db=MagnetIndex.get(context).writableDatabase
        var count=0
        db.beginTransaction()
        try{
            for(t in tables){
                val rows=data.getJSONArray(t.name)
                require(rows.length()<=500000)
                for(i in 0 until rows.length()){
                    if(i%100==0)session.requireValid()
                    val row=rows.getJSONArray(i);require(row.length()==t.columns.size)
                    val v=ContentValues().apply{put("account",account)}
                    t.columns.forEachIndexed{j,k->
                        if(row.isNull(j)){require(k=="name");v.putNull(k)}
                        else {
                            val value=row.getString(j);require(value.length<=262144)
                            if(k in numeric){val n=value.toLong();require(n>=0);v.put(k,n)}
                            else v.put(k,value)
                        }
                    }
                    require(v.getAsString("hash").matches(hashPattern))
                    v.getAsString("location")?.let{require(it in safeLocations)}
                    if(t.name=="provenance"){
                        require(listOf("source","folder","file_id").all{DirectoryScope.validId(v.getAsString(it))&&v.getAsString(it)!="0"})
                        require(v.getAsString("pick_code").isNotBlank()&&v.getAsString("location")!="downloaded")
                        // Restored IDs are hints only, not current cloud evidence.
                        v.put("verified",0L)
                    }
                    if(t.name=="cloud_history"){
                        val payload=Gson().fromJson(v.getAsString("payload"),github.zerorooot.nap511.data.model.OfflineTask::class.java)
                        require(payload.infoHash.equals(v.getAsString("hash"),true))
                    }
                    if(t.name=="resolved_magnet_metadata")require(v.getAsLong("ltx") in 0L..1L)
                    val inserted=db.insertWithOnConflict(t.name,null,v,SQLiteDatabase.CONFLICT_IGNORE)
                    val newest=t.newest
                    if(inserted==-1L&&newest!=null){
                        val where="account=? AND "+t.keys.joinToString(" AND "){"$it=?"}+" AND $newest < ?"
                        val args=(listOf(account)+t.keys.map{v.getAsString(it)}+v.getAsString(newest)).toTypedArray()
                        db.update(t.name,v,where,args)
                    }
                    count++
                }
            }
            session.requireValid()
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        session.requireValid()
        val manual=root.optJSONObject("manual")?:JSONObject()
        val mp=context.getSharedPreferences("y115_location_repair_v1",0)
        val me=mp.edit()
        manual.keys().forEach{hash->
            val cid=manual.getString(hash);val key="manual:$account:$hash"
            if(hash.matches(hashPattern)&&DirectoryScope.validId(cid)&&cid!="0"&&!mp.contains(key))me.putString(key,cid)
        }
        check(me.commit())
        val sp=context.getSharedPreferences("y115_cloud_history_settings",0)
        val se=sp.edit();val scope=root.optJSONObject("scope")?:JSONObject()
        scopeKeys.forEach{k->if(!sp.contains(k+account)&&scope.has(k)){
            when(val value=scope.get(k)){
                is Boolean->if(k in setOf("scope_recursive_","scope_repair_","scope_auto_","scope_paused_"))se.putBoolean(k+account,value)
                is Int->if(k in setOf("scope_minutes_","scope_pages_","scope_delay_"))se.putInt(k+account,value)
                is String->if(k in setOf("scope_","scope_names_")&&value.length<=65536)se.putString(k+account,value)
            }
        }}
        check(se.commit())
        // Archive is intentionally inert; it can be viewed separately and will never requeue.
        val archived=root.optJSONArray("taskArchive")?:JSONArray()
        val archivePrefs=context.getSharedPreferences("y115_backup_task_archive",0)
        val merged=linkedMapOf<String,JSONObject>()
        listOf(JSONArray(archivePrefs.getString(account,"[]")?:"[]"),archived).forEach{array->
            for(i in 0 until array.length()){val row=array.optJSONObject(i)?:continue
                val hash=row.optString("hash");if(hash.matches(hashPattern))merged[hash]=row
            }
        }
        check(archivePrefs.edit().putString(account,JSONArray(merged.values.toList()).toString()).commit())
        context.contentResolver.notifyChange(MagnetIndex.URI,null)
        return count
    }
    fun archive(context:Context,account:String):JSONArray=
        JSONArray(context.getSharedPreferences("y115_backup_task_archive",0).getString(account,"[]")?:"[]")
}
