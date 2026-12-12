package github.zerorooot.nap511.y115

import github.zerorooot.nap511.data.model.FileBean
import github.zerorooot.nap511.data.model.FilesBean
import github.zerorooot.nap511.data.model.OrderEnum
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.ui.model.FileListSource
import kotlinx.coroutines.withContext

/** Read one page, without changing the server's saved directory order or folder cache. */
internal object SizeFilterQuery {
    suspend fun read(repo:FileRepository,source:FileListSource.Filter,offset:Int,limit:Int):FilesBean =
        withContext(DirectoryBudget(1)){
            val session=SessionGuard.capture(github.zerorooot.nap511.data.network.client.UserSessionManager.uid)
            val order=source.queryOrder
            val page=if(source.recursive)repo.recursiveFiles(source.cid,source.filterType.takeIf{it in 1..6},order.type,order.asc,offset,limit,source.fcMix)
            else repo.getFiles(cid=source.cid,showDir=1,order=order.type,asc=order.asc,offset=offset,limit=limit,fcMix=0)
            session.requireValid()
            check(page.isSuccess&&DirectoryScope.matches(source.cid,page.cid,page.path.lastOrNull()?.cid)){"无法核实大小筛选目录"}
            page
        }
    fun decision(source:FileListSource.Filter,page:FilesBean,previous:List<FileBean>,current:List<FileBean>):SizeBoundaryDecision{
        val filter=source.sizeWindow?:return SizeBoundaryDecision(false,false)
        val all=previous+current
        val files=all.filterNot{it.isFolder||it.fileId.isBlank()}
        // Pinned files can violate ordering. In direct listing, folder-first must be confirmed.
        val folderOrderSafe=source.recursive||page.fcMix==0&&all.dropWhile{it.isFolder||it.fileId.isBlank()}.none{it.isFolder||it.fileId.isBlank()}
        val confirmed=source.sizeOrderVerified&&page.order==OrderEnum.size&&page.isAsc==source.queryOrder.asc&&folderOrderSafe&&files.none{it.isTop==1||it.isPinned}
        val result=SizeBoundaryPolicy.evaluate(filter,confirmed,files.map{it.size.toLongOrNull()})
        UnifiedLog.event("file_filter","size_min_mib",code=filter.minimum)
        UnifiedLog.event("file_filter","size_max_mib",code=filter.maximum)
        UnifiedLog.event("file_filter","size_query_asc",code=source.queryOrder.asc)
        UnifiedLog.event("file_filter","size_page_rows",code=current.size)
        UnifiedLog.event("file_filter","size_page_matched",code=current.count{!it.isFolder&&it.fileId.isNotBlank()&&FileFilterPolicy.matches(filter,false,it.name,it.icoString,it.isVideo==1,it.size)})
        UnifiedLog.event("file_filter",if(result.reached)"size_boundary_reached" else if(result.ordered)"size_order_verified" else "size_order_unverified")
        return result
    }
}
