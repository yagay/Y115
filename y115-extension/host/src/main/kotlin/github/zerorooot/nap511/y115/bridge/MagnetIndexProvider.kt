package github.zerorooot.nap511.y115

import android.content.ContentProvider
import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.os.Build
import android.os.ResultReceiver
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import github.zerorooot.nap511.data.network.client.UserSessionManager
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/** Read-only, user-enabled, package-restricted IPC. Never performs cloud I/O in a query. */
class MagnetIndexProvider:ContentProvider(){
    override fun onCreate()=true
    override fun call(method:String,arg:String?,extras:Bundle?):Bundle? {
        if(method !in setOf("locate_magnet_folder_v1","locate_magnet_folder_v3","locate_magnet_folder_status_v3"))return super.call(method,arg,extras)
        val ctx=checkNotNull(context)
        val caller=callingPackage
        val packages=ctx.packageManager.getPackagesForUid(Binder.getCallingUid()).orEmpty()
        if(caller !in setOf("com.yagay.yjavdb","com.yagay.yprojectjav") || caller !in packages)
            throw SecurityException("Unauthorized locator caller")
        if(method=="locate_magnet_folder_status_v3"){
            return Bundle().apply{putString("status",MagnetFolderLaunchTicket.status(arg.orEmpty(),caller.orEmpty()))}
        }
        val hash=arg?.takeIf{it.matches(Regex("[0-9a-f]{40}"))}?:return Bundle().apply{putString("status","invalid")}
        val identity=Binder.clearCallingIdentity()
        try {
            if(!MagnetIndex.get(ctx).enabled())return Bundle().apply{putString("status","disabled")}
            if(method=="locate_magnet_folder_v3"){
                val ticket=MagnetFolderLaunchTicket.issue(hash,UserSessionManager.uid,caller.orEmpty())
                UnifiedLog.event("magnet_location","companion_ticket_issued")
                return Bundle().apply{putString("status","ready");putString("ticket",ticket);putInt("protocol",3)}
            }
            // Grant only a one-shot immutable capability for the private locator screen.
            // No directory identifiers, account credentials or filenames leave Y115.
            val legacyTicket=MagnetFolderLaunchTicket.issue(hash,UserSessionManager.uid,caller.orEmpty())
            val intent=Intent(ctx,MagnetFolderLocatorActivity::class.java)
                .setData(Uri.parse("y115-internal://locate/"+java.util.UUID.randomUUID()))
                .putExtra("locator_ticket",legacyTicket)
             val pending=PendingIntent.getActivity(ctx,0,intent,PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE)
            UnifiedLog.event("magnet_location","companion_launch_issued")
            return Bundle().apply{putString("status","ready");putParcelable("launch",pending);putInt("protocol",1)}
        }finally{Binder.restoreCallingIdentity(identity)}
    }
    override fun getType(uri:Uri)="vnd.android.cursor.dir/vnd.y115.magnet"
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor{
        require(uri.scheme=="content"&&uri.authority==MagnetIndex.URI.authority&&uri.path in setOf("/snapshot","/popup","/javdb-match","/ltx-snapshot","/ed2k-snapshot","/ed2k-match","/javdb-ed2k-match"))
        val ctx=checkNotNull(context)
        val caller=callingPackage
        val packages=ctx.packageManager.getPackagesForUid(Binder.getCallingUid()).orEmpty()
        if(uri.path in setOf("/ed2k-snapshot","/ed2k-match","/javdb-ed2k-match")){
            val plugin=uri.path=="/javdb-ed2k-match"
            if(!Ed2kHistoryPolicy.authorized(caller,packages.toList(),plugin))
                throw SecurityException("Unauthorized ED2K caller")
            val keys=if(uri.path=="/ed2k-snapshot")null else {
                val values=selectionArgs.orEmpty()
                require(values.size<=256&&values.all{it.length<=4096})
                values.map{Ed2kHistoryPolicy.key(it)?:throw IllegalArgumentException("Invalid ED2K identity")}.distinct()
            }
            return ed2kSnapshot(uri,plugin,keys)
        }
        if (uri.path == "/javdb-match") {
            // The installed companion relays authenticated requests; never grant the host app the snapshot.
            if (caller != "com.yagay.javdb115" || caller !in packages)
                throw SecurityException("Unauthorized bridge")
            val hashes = selectionArgs.orEmpty()
            require(hashes.size <= 256 && hashes.all { it.matches(Regex("[0-9a-f]{40}")) })
            return bridgeMatches(hashes.distinct())
        }
        val allowed = caller == "com.yagay.yprojectjav" ||
            (caller == "com.yagay.yjavdb" && uri.path == "/snapshot")
        if(!allowed || caller !in packages)throw SecurityException("Unauthorized caller")
        if(uri.path=="/popup"){
            return MatrixCursor(arrayOf("minimized")).apply{
                addRow(arrayOf<Any>(if(MagnetPopupSession.minimized)1 else 0))
                setNotificationUri(ctx.contentResolver,MagnetPopupSession.URI)
            }
        }
        if(uri.path=="/ltx-snapshot")return ltxSnapshot()
        val cursor=MatrixCursor(arrayOf("hash","status","verified_at","version"))
        val identity=Binder.clearCallingIdentity()
        try{
            val index=MagnetIndex.get(ctx)
            if(!index.enabled()){cursor.addRow(arrayOf<Any>("","disabled",0L,""));return cursor}
            val ready=runBlocking{withTimeoutOrNull(4000){AccountRuntime.awaitReady()}}==true
            val account=UserSessionManager.uid
            if(!ready||account.isBlank()||UserSessionManager.cookie.isBlank()){
                cursor.addRow(arrayOf<Any>("","unavailable",0L,""));return cursor
            }
            val session=SessionGuard.capture(account)
            // /snapshot has already authenticated the companion package and UID.
            val includeHistory=uri.getQueryParameter("history")=="1"
            if(includeHistory && caller=="com.yagay.yprojectjav"){
                index.migrateCompletedCloudHistory(account)
                cursor.setExtras(Bundle().apply{putBoolean("history_supported",true)})
            }
            if(includeHistory)index.migrateCompletedPreviews(account)
            val rows=index.snapshot(account)+(if(includeHistory)index.historySnapshot(account) else emptyList())
            session.requireValid()
            val token=MagnetIndex.token(AccountRuntime.namespace,rows)
            val unchanged=uri.getQueryParameter("version")==token
            cursor.addRow(arrayOf<Any>("",if(unchanged)"unchanged" else "ready",index.lastRebuild(account),token))
            if(!unchanged)rows.forEach{cursor.addRow(arrayOf<Any>(it.hash,it.location,it.verifiedAt,token))}
            cursor.setNotificationUri(ctx.contentResolver,MagnetIndex.URI)
            return cursor
        }finally{Binder.restoreCallingIdentity(identity)}
    }
    /** Versioned, read-only ED2K contract. Never performs a cloud request or exposes resource IDs. */
    private fun ed2kSnapshot(uri:Uri,plugin:Boolean,keys:List<String>?):Cursor{
        val ctx=checkNotNull(context)
        val cursor=MatrixCursor(arrayOf("identity","hash","size","status","verified_at","confirmed_at","has_binding","version"))
        val identity=Binder.clearCallingIdentity()
        try{
            val index=Ed2kHistory.get(ctx)
            fun allowed()=if(plugin)index.bridgeEnabled() else index.enabled()
            fun header(status:String,version:String=""){cursor.addRow(arrayOf<Any>("","",0L,status,0L,0L,0,version))}
            if(!allowed()){header("disabled");return cursor}
            val ready=runBlocking{withTimeoutOrNull(4000){AccountRuntime.awaitReady()}}==true
            val account=UserSessionManager.uid
            if(!ready||account.isBlank()||UserSessionManager.cookie.isBlank()){header("unavailable");return cursor}
            val session=SessionGuard.capture(account)
            index.restoreQueue(account,OfflineUrlQueue(ctx).items(account))
            val history=uri.getQueryParameter("history")=="1"
            val rows=index.indexRows(account,keys).filter{history||it.verifiedAt>0}
            val token=MagnetIndex.token(AccountRuntime.namespace,rows.map{
                MagnetIndex.Status(it.identity,(if(it.verifiedAt>0)"verified" else "downloaded")+":"+it.bound,it.verifiedAt.takeIf{v->v>0}?:it.confirmedAt)
            })
            session.requireValid()
            if(!allowed()){header("disabled");return cursor}
            val unchanged=keys==null&&uri.getQueryParameter("version")==token
            header(if(unchanged)"unchanged" else "ready",token)
            if(!unchanged)rows.forEach{row->
                val parts=row.identity.split(':')
                cursor.addRow(arrayOf<Any>(row.identity,parts[1],parts[2].toLong(),if(row.verifiedAt>0)"verified" else "downloaded",
                    row.verifiedAt,row.confirmedAt,if(row.bound)1 else 0,token))
            }
            cursor.setExtras(Bundle().apply{putInt("protocol_version",1);putBoolean("history_supported",true)})
            cursor.setNotificationUri(ctx.contentResolver,Ed2kHistory.URI)
            return cursor
        }catch(e:Exception){cursor.close();throw e}
        finally{Binder.restoreCallingIdentity(identity)}
    }
    /** Only the authorized project companion receives positive hashes, never actual filenames. */
    private fun ltxSnapshot():Cursor {
        val ctx=checkNotNull(context)
        val cursor=MatrixCursor(arrayOf("hash","status"))
        val identity=Binder.clearCallingIdentity()
        try{
            val index=MagnetIndex.get(ctx)
            if(!index.enabled()){cursor.addRow(arrayOf("","disabled"));return cursor}
            val ready=runBlocking{withTimeoutOrNull(4000){AccountRuntime.awaitReady()}}==true
            val account=UserSessionManager.uid
            if(!ready||account.isBlank()||UserSessionManager.cookie.isBlank()){
                cursor.addRow(arrayOf("","unavailable"));return cursor
            }
            val enabled=runBlocking{withTimeoutOrNull(4000){
                dagger.hilt.android.EntryPointAccessors.fromApplication(ctx.applicationContext,CategorySettingsAccess::class.java)
                    .categorySettingsRepository().settingUiStateFlow.value.let{it.isLoaded&&it.uid==account&&it.offlineClassificationEnabled&&it.magnetLtxEnabled&&it.magnetLtxBadges}
            }}==true
            if(!enabled){cursor.addRow(arrayOf("","disabled"));return cursor}
            val session=SessionGuard.capture(account)
            val hashes=index.ltxHashes(account)
            session.requireValid()
            if(!index.enabled()){cursor.addRow(arrayOf("","disabled"));return cursor}
            cursor.addRow(arrayOf("","ready"))
            hashes.forEach{cursor.addRow(arrayOf(it,"ltx"))}
            cursor.setNotificationUri(ctx.contentResolver,MagnetIndex.URI)
            return cursor
        }catch(e:Exception){cursor.close();throw e}
        finally{Binder.restoreCallingIdentity(identity)}
    }
    private fun bridgeMatches(hashes: List<String>): Cursor {
        val ctx = checkNotNull(context)
        val cursor = MatrixCursor(arrayOf("hash", "status"))
        val identity = Binder.clearCallingIdentity()
        try {
            val index = MagnetIndex.get(ctx)
            if (!index.enabled() || !index.javDbBridgeEnabled()) {
                cursor.addRow(arrayOf("", "disabled"))
                return cursor
            }
            val ready = runBlocking { withTimeoutOrNull(4000) { AccountRuntime.awaitReady() } } == true
            val account = UserSessionManager.uid
            if (!ready || account.isBlank() || UserSessionManager.cookie.isBlank()) {
                cursor.addRow(arrayOf("", "unavailable"))
                return cursor
            }
            val session = SessionGuard.capture(account)
            val matches = index.verifiedMatches(account, hashes)
            session.requireValid()
            if (!index.enabled() || !index.javDbBridgeEnabled()) {
                cursor.addRow(arrayOf("", "disabled"))
                return cursor
            }
            cursor.addRow(arrayOf("", "ready"))
            matches.forEach { cursor.addRow(arrayOf(it, "matched")) }
            return cursor
        } catch (error: Exception) {
            cursor.close()
            throw error
        } finally { Binder.restoreCallingIdentity(identity) }
    }

    override fun insert(uri:Uri,values:ContentValues?):Uri?=throw UnsupportedOperationException()
    override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
}
