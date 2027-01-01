package github.zerorooot.nap511.y115

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.google.gson.Gson
import androidx.datastore.preferences.core.edit
import github.zerorooot.nap511.data.repository.settingDataStore
import github.zerorooot.nap511.util.ConfigKeyUtil
import kotlinx.coroutines.flow.first
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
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
    // Restore harmless UI/player preferences only; never restore destructive automation,
    // credentials, external service URLs/tokens or pending downloads.
    private val boolSettings=setOf(ConfigKeyUtil.AUTO_ROTATE,ConfigKeyUtil.HIDE_LOADING_VIEW,ConfigKeyUtil.EARLY_LOADING,
        ConfigKeyUtil.SAVE_REQUEST_CACHE,ConfigKeyUtil.IMAGE_HD_PREVIEW,ConfigKeyUtil.POSITION_AFTER_AT,
        ConfigKeyUtil.FORCE_LOAD_CACHE,ConfigKeyUtil.VIDEO_LINK_MODE,ConfigKeyUtil.AUTO_JUMP_RETRY,
        ConfigKeyUtil.Y115_HOLD_SPEED,ConfigKeyUtil.DYNAMIC_COLOR,ConfigKeyUtil.EXPANDED_SCREEN,ConfigKeyUtil.GRID_SCREEN,
        ConfigKeyUtil.AUTOMATIC_SUBTITLE,ConfigKeyUtil.SHUFFLE_RANDOM_QUEUE,ConfigKeyUtil.KEEP_FOLDERS_ON_TOP,
        ConfigKeyUtil.SKIP_PINNED_OR_STARRED_DELETE,ConfigKeyUtil.HIDE_BATTERY_BANNER)
    private val intSettings=setOf(ConfigKeyUtil.Y115_SEEK_SECONDS,ConfigKeyUtil.Y115_CONTROL_HIDE,
        ConfigKeyUtil.Y115_MAGNET_HISTORY_PAGES,ConfigKeyUtil.Y115_REDOWNLOAD_HISTORY_PAGES)
    private val stringSettings=setOf(ConfigKeyUtil.THEME_MODE,ConfigKeyUtil.FLOATING_ACTION_BUTTON_POSITION,
        ConfigKeyUtil.GRID_CELL_MIN_SIZE,ConfigKeyUtil.VIDEO_REPEAT_MODE)
    private suspend fun exportSettings(context:Context):JSONObject{
        val p=context.settingDataStore.data.first()
        val obj=JSONObject()
        boolSettings.sorted().forEach{k->p[booleanPreferencesKey(k)]?.let{obj.put(k,it)}}
        intSettings.sorted().forEach{k->p[intPreferencesKey(k)]?.let{obj.put(k,it)}}
        stringSettings.sorted().forEach{k->p[stringPreferencesKey(k)]?.let{obj.put(k,it)}}
        return obj
    }
    private suspend fun restoreSettings(context:Context,account:String,session:SessionGuard,obj:JSONObject){
        context.settingDataStore.edit{p->
            session.requireValid()
            check(p[stringPreferencesKey(ConfigKeyUtil.UID)]==account)
            boolSettings.forEach{k->val key=booleanPreferencesKey(k);val value=obj.opt(k);if(p[key]==null&&value is Boolean)p[key]=value}
            intSettings.forEach{k->val key=intPreferencesKey(k);val value=obj.opt(k);if(p[key]==null&&value is Int&&value in 0..10000)p[key]=value}
            stringSettings.forEach{k->val key=stringPreferencesKey(k);val value=obj.opt(k);if(p[key]==null&&value is String&&value.length<=128)p[key]=value}
        }
    }
    suspend fun export(context:Context,account:String,session:SessionGuard):ByteArray {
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
                        t.columns.forEachIndexed{i,column->
                            val value=if(c.isNull(i))JSONObject.NULL else if(t.name=="cloud_history"&&column=="payload"){
                                val task=Gson().fromJson(c.getString(i),github.zerorooot.nap511.data.model.OfflineTask::class.java)
                                Gson().toJson(task.copy(url=""))
                            }else c.getString(i)
                            row.put(value)
                        }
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
        val settings=exportSettings(context)
        val directoryPrefs=context.settingDataStore.data.first()
        val directoryConfig=parseOfflineDirectory(directoryPrefs[stringPreferencesKey(offlineDirectoryKey(account))].orEmpty(),
            directoryPrefs[stringPreferencesKey(ConfigKeyUtil.DEFAULT_OFFLINE_CID)].orEmpty(),directoryPrefs[stringPreferencesKey(ConfigKeyUtil.DEFAULT_OFFLINE_PATH)].orEmpty())
        session.requireValid()
        return JSONObject().put("format",1).put("app","Y115").put("account",account).put("tables",data)
            .put("taskArchive",tasks).put("scope",scope).put("manual",manual).put("settings",settings).put("offlineDirectories",JSONObject(Gson().toJson(directoryConfig))).toString().toByteArray(Charsets.UTF_8)
            .also{require(it.size<=CloudBackupCrypto.MAX_PLAIN)}
    }
    suspend fun restore(context:Context,account:String,session:SessionGuard,bytes:ByteArray):Int {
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
                        v.put("payload",Gson().toJson(payload.copy(url="")))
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
        restoreSettings(context,account,session,root.optJSONObject("settings")?:JSONObject())
        root.optJSONObject("offlineDirectories")?.let{obj->
            context.settingDataStore.edit{prefs->
                session.requireValid()
                check(prefs[stringPreferencesKey(ConfigKeyUtil.UID)]==account)
                val key=stringPreferencesKey(offlineDirectoryKey(account))
                if(prefs[key]==null&&prefs[stringPreferencesKey(ConfigKeyUtil.DEFAULT_OFFLINE_CID)].isNullOrBlank())
                    prefs[key]=Gson().toJson(parseOfflineDirectory(obj.toString()))
            }
        }
        session.requireValid()
        context.contentResolver.notifyChange(MagnetIndex.URI,null)
        return count
    }
    fun archive(context:Context,account:String):JSONArray=
        JSONArray(context.getSharedPreferences("y115_backup_task_archive",0).getString(account,"[]")?:"[]")
}
