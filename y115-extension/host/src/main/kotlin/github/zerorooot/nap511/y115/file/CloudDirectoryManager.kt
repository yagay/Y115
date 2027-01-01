package github.zerorooot.nap511.y115

import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.data.local.cache.FileCacheManager
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Account-scoped, validated folder resolution. Never falls back to root for content. */
class CloudDirectoryManager(private val repo:FileRepository,private val store:PreviewStore) {
    private val verifiedFolders=mutableMapOf<Triple<String,String,String>,Triple<Long,Long,PlayedRoot>>()
    suspend fun resolve(account:String,layout:CloudDirectoryLayout,folder:CloudFolder):PlayedRoot=mutex.withLock{
        layout.validate()
        val session=SessionGuard.capture(account)
        val root=ensure(account,session,"0",layout.root)
        ensure(account,session,root.cid,layout.name(folder))
    }
    suspend fun ltxArchive(account:String,layout:CloudDirectoryLayout):PlayedRoot=mutex.withLock{
        layout.validate()
        check(CloudDirectoryPolicy.validName(layout.ltxDir)&&listOf(layout.temp,layout.played,layout.saved,layout.seeds).none{it.equals(layout.ltxDir,true)}){"LTX 归档目录与其他专属目录冲突"}
        val session=SessionGuard.capture(account)
        val root=ensure(account,session,"0",layout.root)
        ensure(account,session,root.cid,layout.ltxDir)
    }
    /** Resolve the category below the configured temporary root, not beside it. */
    suspend fun temporary(account:String,layout:CloudDirectoryLayout,magnet:String,resolvedName:String?=null):PlayedRoot=mutex.withLock{
        layout.validate()
        val session=SessionGuard.capture(account)
        val root=ensure(account,session,"0",layout.root)
        val temp=ensure(account,session,root.cid,layout.temp)
        val category=layout.tempCategory(magnet,resolvedName)
        if(category==null)temp else ensure(account,session,temp.cid,layout.categoryName(category))
    }
    suspend fun tempCategory(account:String,layout:CloudDirectoryLayout,category:String):PlayedRoot=mutex.withLock{
        require(category in TempCategoryPolicy.categories&&layout.classifyTemp)
        layout.validate()
        val session=SessionGuard.capture(account)
        val root=ensure(account,session,"0",layout.root)
        val temp=ensure(account,session,root.cid,layout.temp)
        ensure(account,session,temp.cid,layout.categoryName(category))
    }
    suspend fun manual(account:String,layout:CloudDirectoryLayout,explicitCid:String?=null,sourceCid:String?=null):String{
        layout.validate()
        val cid=explicitCid?.takeIf{it.isNotBlank()&&it!="0"} ?: layout.manualCid.ifBlank{null}
        if(cid==null)return resolve(account,layout,CloudFolder.SAVED).cid
        require(DirectoryScope.validId(cid)&&cid!="0"&&cid!=sourceCid){"手动保存目标无效"}
        val session=SessionGuard.capture(account)
        val page=repo.getFiles(cid=cid,limit=1,fcMix=1)
        session.requireValid()
        check(page.isSuccess&&DirectoryScope.matches(cid,page.cid,page.path.lastOrNull()?.cid)){"无法验证手动保存目录"}
        check(sourceCid==null||page.path.none{it.cid==sourceCid}){"不能保存到临时任务自身或子目录"}
        return cid
    }
    private suspend fun ensure(account:String,session:SessionGuard,parent:String,name:String):PlayedRoot{
        session.requireValid()
        val key=Triple(account,parent,name)
        val now=android.os.SystemClock.elapsedRealtime()
        verifiedFolders[key]?.let{(at,epoch,root)->if(now-at in 0..30_000L&&epoch==MagnetIndex.epoch())return root}
        fun remember(root:PlayedRoot):PlayedRoot{
            verifiedFolders[key]=Triple(android.os.SystemClock.elapsedRealtime(),MagnetIndex.epoch(),root)
            return root
        }
        store.cloudDirectory(account,parent,name)?.let{cid->
            val page=repo.getFiles(cid=cid,limit=1,fcMix=1)
            session.requireValid()
            val last=page.path.lastOrNull()
            if(page.isSuccess&&DirectoryScope.matches(cid,page.cid,last?.cid)&&last?.name==name&&last?.pid==parent)
                return remember(PlayedRoot(cid,name,parent))
        }
        var offset=0
        val seen=mutableSetOf<List<String>>()
        val matches=mutableListOf<String>()
        var complete=false
        while(offset<10000){
            val page=repo.getFiles(cid=parent,limit=200,offset=offset,fcMix=1)
            session.requireValid()
            check(page.isSuccess&&DirectoryScope.matches(parent,page.cid,page.path.lastOrNull()?.cid)){"无法验证专属目录的父目录"}
            val entries=page.fileBeanList
            if(entries.isEmpty()){
                check(page.count<=offset){"目录列表提前结束"}
                complete=true;break
            }
            check(seen.add(entries.map{it.fileId.ifBlank{it.categoryId}})){"云端目录分页异常"}
            entries.filter{it.name.equals(name,true)}.forEach{
                check(it.name==name&&it.fileId.isBlank()&&DirectoryScope.childFolder(parent,it.categoryId,it.parentId)){"同名文件或目录冲突，请调整目录设置"}
                matches.add(it.categoryId)
            }
            offset+=entries.size
            if(page.count>0&&offset>=page.count){complete=true;break}
        }
        check(complete&&matches.distinct().size<=1){"无法唯一确认云端目录，请在网盘检查同名文件夹"}
        val cid=matches.firstOrNull()?:run{
            session.requireValid()
            val created=repo.createFolder(parent,name)
            session.requireValid()
            check(created.state&&DirectoryScope.childFolder(parent,created.cid,parent)){"创建云端目录失败，不会回退到根目录"}
            FileCacheManager.notifyRemoteRefresh(parent)
            UnifiedLog.event("magnet","managed_directory_created")
            created.cid
        }
        val verification=repo.getFiles(cid=cid,limit=1,fcMix=1)
        session.requireValid()
        val last=verification.path.lastOrNull()
        check(verification.isSuccess&&DirectoryScope.matches(cid,verification.cid,last?.cid)&&last?.name==name&&last?.pid==parent){"云端目录归属验证失败，不会提交下载"}
        store.putCloudDirectory(account,parent,name,cid)
        return remember(PlayedRoot(cid,name,parent))
    }
    companion object { private val mutex=Mutex() }
}
