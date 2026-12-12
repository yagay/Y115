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
            val filter=requireNotNull(source.sizeWindow)
            val page=repo.sizeFilteredFiles(source.cid,filter.serverFileType,source.recursive,order.type,order.asc,offset,limit,
                filter.minimumBytes,filter.maximumBytes)
            UnifiedLog.event("file_filter","size_server_bounds_requested",code=offset)
            UnifiedLog.event("file_filter","size_query_custom_order",code=2)
            UnifiedLog.event("file_filter","size_query_recursive",code=if(source.recursive)1 else 0)
            UnifiedLog.event("file_filter","size_query_type",code=filter.serverFileType?:0)
            session.requireValid()
            check(page.isSuccess&&DirectoryScope.matches(source.cid,page.cid,page.path.lastOrNull()?.cid)){"无法核实大小筛选目录"}
            page
        }
    fun decision(source:FileListSource.Filter,page:FilesBean,previous:List<FileBean>,current:List<FileBean>):SizeBoundaryDecision{
        val filter=source.sizeWindow?:return SizeBoundaryDecision(false,false)
        val all=previous+current
        val files=all.filterNot{it.isFolder||it.fileId.isBlank()}
        val scopeVerified=source.recursive||files.all{it.parentId==source.cid}
        // Pinned files can violate ordering. In direct listing, folder-first must be confirmed.
        val folderOrderSafe=all.none{it.isFolder||it.fileId.isBlank()}
        val confirmed=scopeVerified&&source.sizeOrderVerified&&page.order==OrderEnum.size&&page.isAsc==source.queryOrder.asc&&folderOrderSafe&&files.none{it.isTop==1||it.isPinned}
        val result=SizeBoundaryPolicy.evaluate(filter,confirmed,files.map{it.size.toLongOrNull()})
        UnifiedLog.event("file_filter","size_min_mib",code=filter.minimum)
        UnifiedLog.event("file_filter","size_max_mib",code=filter.maximum)
        UnifiedLog.event("file_filter","size_query_asc",code=source.queryOrder.asc)
        UnifiedLog.event("file_filter","size_page_rows",code=current.size)
        val currentFiles=current.filterNot{it.isFolder||it.fileId.isBlank()}
        val sizes=currentFiles.mapNotNull{it.size.toLongOrNull()?.takeIf{n->n>=0}}
        val invalid=currentFiles.size-sizes.size
        val outside=sizes.count{(filter.minimumBytes?.let{min->it<min}?:false)||(filter.maximumBytes?.let{max->it>max}?:false)}
        UnifiedLog.event("file_filter","size_response_total",code=page.count)
        UnifiedLog.event("file_filter","size_response_order_is_size",code=if(page.order==OrderEnum.size)1 else 0)
        UnifiedLog.event("file_filter","size_response_asc",code=page.isAsc)
        UnifiedLog.event("file_filter","size_response_folder_rows",code=current.size-currentFiles.size)
        UnifiedLog.event("file_filter","size_response_outside_direct_scope",code=if(source.recursive)0 else currentFiles.count{it.parentId!=source.cid})
        UnifiedLog.event("file_filter","size_response_unknown_bytes",code=invalid)
        UnifiedLog.event("file_filter","size_response_outside_bounds",code=outside)
        if(outside>0)UnifiedLog.event("file_filter","size_server_bounds_not_fully_applied",code=outside)
        UnifiedLog.event("file_filter","size_response_pinned",code=currentFiles.count{it.isTop==1||it.isPinned})
        sizes.minOrNull()?.let{UnifiedLog.event("file_filter","size_response_min_mib",code=(it/1048576L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())}
        sizes.maxOrNull()?.let{UnifiedLog.event("file_filter","size_response_max_mib",code=(it/1048576L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())}
        UnifiedLog.event("file_filter","size_page_matched",code=current.count{!it.isFolder&&it.fileId.isNotBlank()&&FileFilterPolicy.matches(filter,false,it.name,it.icoString,it.isVideo==1,it.size)})
        UnifiedLog.event("file_filter",if(result.reached)"size_boundary_reached" else if(result.ordered)"size_order_verified" else "size_order_unverified")
        return result
    }
}
