package github.zerorooot.nap511.y115

import android.content.ContentProvider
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
    override fun getType(uri:Uri)="vnd.android.cursor.dir/vnd.y115.magnet"
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor{
        require(uri.scheme=="content"&&uri.authority==MagnetIndex.URI.authority&&uri.path in setOf("/snapshot","/popup","/javdb-match","/ltx-snapshot"))
        val ctx=checkNotNull(context)
        val caller=callingPackage
        val packages=ctx.packageManager.getPackagesForUid(Binder.getCallingUid()).orEmpty()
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
            val includeHistory=caller=="com.yagay.yjavdb"&&uri.getQueryParameter("history")=="1"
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
