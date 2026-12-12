package github.zerorooot.nap511.y115

import github.zerorooot.nap511.data.model.FileBean
import github.zerorooot.nap511.data.model.uniqueId
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.util.formatFileBeanList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Native recursive file API deliberately omits folders. For folder-only searches,
 * continue a bounded breadth-first traversal, never invent an API total. */
internal class RecursiveFolderCursor(private val root:String,private val account:String){
    private data class Page(val cid:String,val offset:Int=0)
    private val pending=ArrayDeque<Page>().apply{add(Page(root))}
    private val seen=hashSetOf(root)
    private val rows=linkedMapOf<String,FileBean>()
    private val session=SessionGuard.capture(account)
    val complete get()=pending.isEmpty()
    fun snapshot()=rows.values.toList()
    suspend fun next(repo:FileRepository,limit:Int=8):List<FileBean> = withContext(Dispatchers.IO+DirectoryBudget(limit)){
        require(DirectoryScope.validId(root))
        repeat(limit){
            currentCoroutineContext().ensureActive()
            session.requireValid()
            DirectoryRequestGuard.checkReady()
            val page=pending.firstOrNull()?:return@withContext snapshot()
            val response=repo.getFiles(cid=page.cid,showDir=1,offset=page.offset,limit=200,fcMix=1)
            session.requireValid()
            check(response.isSuccess&&DirectoryScope.matches(page.cid,response.cid,response.path.lastOrNull()?.cid)){"无法核实子目录范围"}
            val raw=response.fileBeanList
            check(raw.isNotEmpty()||response.count<=page.offset){"目录分页返回空数据，稍后继续"}
            val next=page.offset+raw.size
            val children=raw.filter{it.isFolder||it.fileId.isBlank()}.filter{
                DirectoryScope.childFolder(page.cid,it.categoryId,it.parentId)
            }
            // Commit the cursor only after a successful, validated page.
            pending.removeFirst()
            if(raw.isNotEmpty()&&next<response.count)pending.addFirst(Page(page.cid,next))
            formatFileBeanList(children).forEach{bean->
                if(seen.add(bean.categoryId)){
                    rows[bean.uniqueId]=bean
                    pending.addLast(Page(bean.categoryId))
                }
            }
            if(pending.isEmpty())return@withContext snapshot()
            delay(250)
        }
        snapshot()
    }
}
