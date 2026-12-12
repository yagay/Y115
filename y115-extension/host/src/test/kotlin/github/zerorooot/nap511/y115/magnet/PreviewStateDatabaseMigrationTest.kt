package github.zerorooot.nap511.y115

import android.app.Application
import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(application=Application::class,sdk=[34])
class PreviewStateDatabaseMigrationTest{
    @Test fun legacyRowsMigrateWithoutOverwritingOtherAccounts(){
        val app=RuntimeEnvironment.getApplication()
        val gson=Gson()
        val first="migration-"+UUID.randomUUID()
        val second="migration-"+UUID.randomUUID()
        val hash="a".repeat(40)
        val sha="b".repeat(40)
        val row=PreviewRecord(first,"record",hash,"101","10","Y115-preview-test",1,2,submitted=true,completedProof=true)
        val other=row.copy(account=second,cid="102")
        val receipt=BatchDownloadReceipt(hash,"201",3,BatchSubmitOutcome.ACCEPTED)
        val pending=PlayedPending("record","301","pick")
        val prefs=app.getSharedPreferences("y115_previews",0)
        assertTrue(prefs.edit().putString("records",gson.toJson(listOf(row,other)))
            .putString("batch_receipts_"+first,gson.toJson(listOf(receipt)))
            .putString("played_pending_"+first,gson.toJson(listOf(pending))).commit())
        assertTrue(app.getSharedPreferences("y115_seed_index",0).edit().putString(first+":"+hash,sha).commit())
        val db=PreviewStateDatabase.get(app)
        assertEquals(listOf(row),db.records(first))
        assertEquals(listOf(other),db.records(second))
        assertEquals(listOf(receipt),db.receipts(first))
        assertEquals(listOf(pending),db.pendingPlayed(first))
        assertEquals(sha,db.seed(first,hash))
        val replacement=row.copy(cid="103",key="new",created=10,touched=10)
        db.replaceActive(replacement)
        assertTrue(db.record(first,"101")!!.superseded)
        assertFalse(db.record(first,"103")!!.superseded)
        assertEquals(listOf(other),db.records(second))
        db.clearPlayed(first,setOf("301"))
        assertTrue(db.pendingPlayed(first).isEmpty())
        assertTrue(prefs.contains("records"))
        assertTrue(prefs.contains("played_pending_"+first))
    }
}
