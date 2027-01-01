package github.zerorooot.nap511.data.repository

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import github.zerorooot.nap511.y115.OfflineUrlQueue
import github.zerorooot.nap511.y115.OfflineLink
import github.zerorooot.nap511.y115.UnifiedLog
import com.elvishew.xlog.XLog
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import github.zerorooot.nap511.R
import github.zerorooot.nap511.data.model.Base115Response
import github.zerorooot.nap511.data.model.BaseReturnMessage
import github.zerorooot.nap511.data.model.CreateFolderMessage
import github.zerorooot.nap511.data.model.FileBean
import github.zerorooot.nap511.data.model.FileInfo
import github.zerorooot.nap511.data.model.FilesBean
import github.zerorooot.nap511.data.model.ImageDate
import github.zerorooot.nap511.data.model.InitUploadBean
import github.zerorooot.nap511.data.model.OfflineSubmissionReceipt
import github.zerorooot.nap511.data.model.OfflineSubmissionState
import github.zerorooot.nap511.data.model.OfflineInfo
import github.zerorooot.nap511.data.model.OfflineListCount
import github.zerorooot.nap511.data.model.OfflineTaskType
import github.zerorooot.nap511.data.model.OrderBean
import github.zerorooot.nap511.data.model.OrderType
import github.zerorooot.nap511.data.model.QuotaBean
import github.zerorooot.nap511.data.model.RecycleInfo
import github.zerorooot.nap511.data.model.SignBean
import github.zerorooot.nap511.data.model.TorrentFileBean
import github.zerorooot.nap511.data.model.UploadBean
import github.zerorooot.nap511.data.model.VideoInfoBean
import github.zerorooot.nap511.data.model.ZipBean
import github.zerorooot.nap511.data.model.ZipBeanList
import github.zerorooot.nap511.data.model.ZipStatus
import github.zerorooot.nap511.data.network.api.FileApi
import github.zerorooot.nap511.data.network.api.OfflineApi
import github.zerorooot.nap511.util.ConfigKeyUtil
import github.zerorooot.nap511.util.crypto.Sha1Util
import github.zerorooot.nap511.util.formatFileSize
import github.zerorooot.nap511.data.network.client.NetworkClient
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.y115.CloudReadCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import java.io.IOException
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.StringJoiner
import kotlin.time.Duration.Companion.milliseconds

import javax.inject.Inject
import javax.inject.Singleton

/**
 * 生产环境默认的文件数据仓库实现
 * 依赖显式注入的 [FileApi] 与 [OfflineApi]，内部杜绝任何静态单例调用。
 */
@Singleton
class DefaultFileRepository @Inject constructor(
    private val fileApi: FileApi,
    private val offlineApi: OfflineApi,
    @ApplicationContext private val context:Context,
    private val settingsRepository:SettingsRepository
) : FileRepository {

    private val offlineSubmissionMutex = Mutex()

    //-----------------离线下载相关--------------------------------
    override suspend fun getOfflineSign(): SignBean {
        return CloudReadCoordinator.read(UserSessionManager.uid){offlineApi.getSign()}
    }

    override suspend fun getOfflineTaskCount(): OfflineListCount {
        return CloudReadCoordinator.read(UserSessionManager.uid){offlineApi.taskCount()}
    }

    override suspend fun getOfflineTaskList(
        uid: String, sign: String, page: Int, offlineTaskType: OfflineTaskType
    ): OfflineInfo {
        val session=github.zerorooot.nap511.y115.SessionGuard.capture(uid)
        val result=CloudReadCoordinator.read(uid){offlineApi.taskList(uid, sign, page, offlineTaskType.stat)}
        session.requireValid()
        if(result.state)withContext(Dispatchers.IO){
            session.requireValid()
            github.zerorooot.nap511.y115.MagnetIndex.cacheCloudTasks(uid,offlineTaskType,result.tasks)
            if(offlineTaskType==OfflineTaskType.CompletedList)
                github.zerorooot.nap511.y115.MagnetIndex.recordCompletedTasks(uid,result.tasks)
        }
        return result
    }


    override suspend fun getAllOfflineTaskList(uid:String,page:Int):OfflineInfo {
        val session=github.zerorooot.nap511.y115.SessionGuard.capture(uid)
        val result=CloudReadCoordinator.read(uid){offlineApi.allTaskList(page)}
        session.requireValid()
        if(result.state)withContext(Dispatchers.IO){
            session.requireValid()
            val ed2k=result.tasks.filter{it.url.startsWith("ed2k:",true)}
            for((type,tasks) in ed2k.groupBy{when(it.status){2->OfflineTaskType.CompletedList;3->OfflineTaskType.FailedList;else->OfflineTaskType.DownloadingList}})
                github.zerorooot.nap511.y115.MagnetIndex.cacheCloudTasks(uid,type,tasks)
        }
        return result
    }

    override suspend fun getOfflineTorrentTaskList(
        sha1: String,
        sign: String,
        uid: String,
    ): TorrentFileBean {
        return CloudReadCoordinator.read(uid){offlineApi.getTorrentTaskList(sha1, sign, uid)}
    }

    override suspend fun addOfflineTorrentTask(
        infoHash: String,
        wanted: String,
        savePath: String,
        uid: String,
        sign: String,
    ): BaseReturnMessage {
        return offlineSubmissionMutex.withLock {
            val session=try{github.zerorooot.nap511.y115.SessionGuard.capture(uid)}
                catch(_:Exception){return@withLock BaseReturnMessage(errorMsg="账号已切换或未登录")}
            if(!infoHash.matches(Regex("[0-9a-fA-F]{40}")) || !wanted.matches(Regex("[0-9]+(,[0-9]+)*")) || sign.isBlank())
                return@withLock BaseReturnMessage(errorMsg="种子标识或文件索引无效")
            session.requireValid()
            val cfg=settingsRepository.settingUiStateFlow.value
            check(cfg.isLoaded&&cfg.uid==uid){"账号配置尚未载入"}
            val target=github.zerorooot.nap511.y115.resolveOfflineDestination(context,this,uid,cfg,"BT")
            submitAndTrackSeed(infoHash,uid,target,wanted){offlineApi.addTorrentTask(infoHash,wanted,savePath,uid,sign,targetCid=target.ifBlank{null})}.also{session.requireValid()}
        }
    }

    override suspend fun addManagedOfflineTorrentTask(infoHash:String,wanted:String,savePath:String,uid:String,sign:String,targetCid:String):BaseReturnMessage =
        offlineSubmissionMutex.withLock {
            val session=github.zerorooot.nap511.y115.SessionGuard.capture(uid)
            require(targetCid!="0"&&github.zerorooot.nap511.y115.DirectoryScope.validId(targetCid)&&infoHash.matches(Regex("[0-9a-fA-F]{40}"))&&wanted.matches(Regex("[0-9]+(,[0-9]+)*"))&&sign.isNotBlank()){"种子参数或目录无效"}
            session.requireValid()
            github.zerorooot.nap511.y115.verifyOfflineFolder(this,uid,targetCid)
            submitAndTrackSeed(infoHash,uid,targetCid,wanted){offlineApi.addTorrentTask(infoHash,wanted,savePath,uid,sign,targetCid=targetCid)}.also{session.requireValid()}
        }

    private fun trackExternal(account:String,link:String,cid:String,receipt:OfflineSubmissionReceipt,seed:Boolean=false){
        if(UserSessionManager.uid!=account)return
        runCatching{
            if(OfflineUrlQueue(context).trackExternal(account,link,cid,receipt,seed))OfflineUrlQueue.schedule(context,account)
        }.onFailure{UnifiedLog.event("offline","external_tracking_failed",error=it)}
    }

    private suspend fun submitAndTrackSeed(hash:String,account:String,cid:String,wanted:String,submit:suspend()->BaseReturnMessage):BaseReturnMessage{
        val session=github.zerorooot.nap511.y115.SessionGuard.capture(account)
        val queue=OfflineUrlQueue(context)
        val attempt=queue.beginSeed(account,hash,cid,wanted)
        OfflineUrlQueue.schedule(context,account)
        val result=try{submit()}catch(e:CancellationException){throw e}
            catch(e:Exception){if(session.valid())queue.finishSeed(account,attempt,OfflineSubmissionReceipt(OfflineSubmissionState.UNKNOWN));throw e}
        session.requireValid()
        val duplicate=result.errno=="10008"||Regex("(?<![0-9])10008(?![0-9])").containsMatchIn(result.errorMsg+" "+result.error+" "+result.message)
        val state=when{
            duplicate->OfflineSubmissionState.DUPLICATE
            result.state->OfflineSubmissionState.ACCEPTED
            else->OfflineSubmissionState.REJECTED
        }
        queue.finishSeed(account,attempt,OfflineSubmissionReceipt(state))
        OfflineUrlQueue.schedule(context,account)
        return result
    }

    override suspend fun quota(): QuotaBean {
        return offlineApi.quota()
    }

    override suspend fun addOfflineTask(
        list: List<String>, currentCid: String, offlinePath: String, handle: (Boolean) -> Unit
    ): Pair<Boolean, String> = submitOfflineUrls(list,currentCid,offlinePath,true,handle)

    override suspend fun addManagedOfflineTask(list:List<String>,currentCid:String,offlinePath:String):Pair<Boolean,String>{
        require(currentCid!="0"&&github.zerorooot.nap511.y115.DirectoryScope.validId(currentCid)){"禁止自动下载到根目录"}
        require(list.size==1&&github.zerorooot.nap511.y115.MagnetIdentity.hash(list.single()).isNotBlank()){"Y115独立磁力任务只能逐条提交"}
        return submitOfflineUrls(list,currentCid,offlinePath,false){}
    }

    override suspend fun submitTrackedOfflineUrl(link:String,cid:String):OfflineSubmissionReceipt = offlineSubmissionMutex.withLock {
        val parsed=github.zerorooot.nap511.y115.OfflineLink.parse(link)
            ?:return@withLock OfflineSubmissionReceipt(OfflineSubmissionState.REJECTED,message="离线链接无效")
        if(cid.isNotBlank()&&!cid.matches(Regex("[0-9]{1,32}")))return@withLock OfflineSubmissionReceipt(OfflineSubmissionState.REJECTED,message="目标目录无效")
        val uid=UserSessionManager.uid
        val session=github.zerorooot.nap511.y115.SessionGuard.capture(uid)
        val auth=getOfflineSign()
        if(auth.sign.isBlank())return@withLock OfflineSubmissionReceipt(OfflineSubmissionState.REJECTED,message="无法获取离线授权")
        val body=hashMapOf("savepath" to "", "uid" to uid,"sign" to auth.sign,
            "time" to (if(auth.time>0)auth.time.toLong() else System.currentTimeMillis()/1000).toString(),"url[0]" to parsed.original)
        if(cid.isNotBlank())body["wp_path_id"]=cid
        session.requireValid()
        github.zerorooot.nap511.y115.UnifiedLog.event("offline","submit_"+parsed.protocol.name)
        val response=offlineApi.addTask(body)
        session.requireValid()
        val receipt=response.singleReceipt()
        github.zerorooot.nap511.y115.UnifiedLog.event("offline","response_"+receipt.state.name,code=receipt.code?.toIntOrNull())
        receipt
    }

    private suspend fun submitOfflineUrls(list:List<String>,currentCid:String,offlinePath:String,trackExternalSubmission:Boolean,handle:(Boolean)->Unit):Pair<Boolean,String> = offlineSubmissionMutex.withLock {
        val account = UserSessionManager.uid
        val session=try{github.zerorooot.nap511.y115.SessionGuard.capture(account)}
            catch(_:Exception){return@withLock Pair(false,"请先登录115或等待账号切换完成")}
        val links=github.zerorooot.nap511.y115.OfflineQueuePolicy.normalize(list)
        if(links.isEmpty() || currentCid.isNotBlank()&&!currentCid.matches(Regex("[0-9]{1,32}")))return@withLock Pair(false,"离线链接或目标目录无效")
        // Never mutate the account-global default path for a single download.
        if(currentCid.isNotBlank())github.zerorooot.nap511.y115.verifyOfflineFolder(this,account,currentCid)
        val quota = offlineApi.quota()
        val surplus = quota.surplus - links.size

        val map = HashMap<String, String>()
        map["savepath"] = ""
        if(currentCid.isNotBlank())map["wp_path_id"] = currentCid
        map["uid"] = account
        map["sign"] = getOfflineSign().sign
        map["time"] = (System.currentTimeMillis() / 1000).toString()
        if(map["sign"].isNullOrBlank())return@withLock Pair(false,"无法获取离线授权")
        links.forEachIndexed { index, s ->
            map["url[$index]"] = s
        }
        session.requireValid()
        val addTask = try{offlineApi.addTask(map)}catch(e:CancellationException){throw e}
            catch(e:Exception){
                if(trackExternalSubmission&&session.valid())links.forEach{trackExternal(account,it,currentCid,OfflineSubmissionReceipt(OfflineSubmissionState.UNKNOWN))}
                throw e
            }
        session.requireValid()
        val rows=addTask.result
        if(trackExternalSubmission){
            for(link in links){
                val parsed=OfflineLink.parse(link)?:continue
                val row=rows?.filter{OfflineLink.parse(it.url.orEmpty())?.key==parsed.key}?.singleOrNull()
                val receipt=when{
                    row!=null->row.singleReceipt()
                    links.size==1->addTask.singleReceipt()
                    rows==null&&addTask.state->OfflineSubmissionReceipt(OfflineSubmissionState.ACCEPTED)
                    else->OfflineSubmissionReceipt(OfflineSubmissionState.UNKNOWN)
                }
                trackExternal(account,link,currentCid,receipt)
            }
        }
        val accepted=addTask.state&&(rows==null||rows.size==links.size&&rows.all{it.state})
        val details=when{
            !addTask.state->addTask.failureMessage()
            rows!=null&&rows.size!=links.size->"服务器返回的任务数量不匹配"
            rows!=null->rows.filterNot{it.state}.joinToString("；"){it.failureMessage()}
            else->""
        }
        val message=if(accepted)"成功将任务添加到‘${offlinePath}’目录，剩余配额${surplus}个"
            else "任务添加失败，$details"
        if(!accepted&&details.contains("请验证账号"))handle.invoke(true)
        Pair(accepted,message)
    }

    override suspend fun deleteOfflineTask(body: HashMap<String, String>): BaseReturnMessage {
        return offlineApi.deleteTask(body)
    }

    override suspend fun clearOfflineError(): BaseReturnMessage {
        return offlineApi.clearError()
    }

    override suspend fun clearOfflineFinish(): BaseReturnMessage {
        return offlineApi.clearFinish()
    }

    //-----------------离线下载结束--------------------------------

    override suspend fun getDirectFileCount(cid:String):Int?{
        val account=UserSessionManager.uid
        val session=github.zerorooot.nap511.y115.SessionGuard.capture(account)
        val result=github.zerorooot.nap511.y115.DirectoryRequestGuard.read(listOf(account,
            github.zerorooot.nap511.y115.AccountRuntime.namespace,"direct_file_count",cid)){fileApi.directFileCount(cid)}
        session.requireValid()
        if(!result.isSuccess||!github.zerorooot.nap511.y115.DirectoryScope.matches(cid,result.cid,result.path.lastOrNull()?.cid)||
            result.count<0||result.fileBeanList.any{it.fileId.isBlank()}||
            (result.count>0&&result.fileBeanList.isEmpty()))return null
        return result.count
    }

    override suspend fun getFiles(
        cid: String,
        showDir: Int,
        aid: Int,
        asc: Int,
        naturalSort: Int,
        order: String,
        limit: Int,
        format: String,
        offset: Int,
        fcMix: Int,
    ): FilesBean {
        val account=UserSessionManager.uid
        val revision=UserSessionManager.revision.value
        val epoch=github.zerorooot.nap511.y115.Ed2kHistory.epoch()
        val result=github.zerorooot.nap511.y115.DirectoryRequestGuard.read(listOf(account,
            github.zerorooot.nap511.y115.AccountRuntime.namespace,revision,cid,showDir,aid,asc,naturalSort,order,limit,format,offset,fcMix)) { fileApi.getFiles(
            cid,
            showDir,
            aid,
            asc,
            order,
            limit,
            naturalSort,
            format,
            offset,
            fcMix
        ) }
        if(result.isSuccess&&account.isNotBlank())withContext(Dispatchers.IO){
            if(UserSessionManager.uid==account&&UserSessionManager.revision.value==revision&&!github.zerorooot.nap511.y115.AccountRuntime.switching.get())
                github.zerorooot.nap511.y115.MagnetIndex.observeEd2k(account,cid,result,epoch)
        }
        return result
    }

    override suspend fun remainingSpace(countSpaceNum: Int): JsonObject {
        return fileApi.remainingSpace(countSpaceNum)
    }

    override suspend fun order(body: Map<String, String>): BaseReturnMessage {
        return fileApi.order(body)
    }

    override suspend fun deleteMultiple(data: Map<String, String>): BaseReturnMessage {
        val account=UserSessionManager.uid
        return executeWithRetry { fileApi.deleteMultiple(data) }.also { if(it.state) github.zerorooot.nap511.y115.MagnetIndex.invalidateRemote(account,data.filterKeys{key->key=="fid"||key.startsWith("fid[")}.values) }
    }

    override suspend fun search(
        cid: String,
        searchValue: String,
        aid: Int,
        offset: Int,
        limit: Int
    ): FilesBean {
        return fileApi.search(
            cid = cid,
            searchValue = searchValue,
            aid = aid,
            offset = offset,
            limit = limit
        )
    }

    override suspend fun filterFile(
        cid: String,
        type: Int,
        order: String,
        asc: Int,
        offset: Int,
        limit: Int,
        fcMix: Int
    ): FilesBean {
        return fileApi.filterFile(
            cid = cid,
            type = type,
            order = order,
            asc = asc,
            offset = offset,
            limit = limit,
            fcMix = fcMix
        )
    }

    override suspend fun recursiveFiles(cid:String,type:Int?,order:String,asc:Int,offset:Int,limit:Int,fcMix:Int):FilesBean{
        require(type==null||type in 1..6)
        require(github.zerorooot.nap511.y115.DirectoryScope.validId(cid))
        val session=github.zerorooot.nap511.y115.SessionGuard.capture(UserSessionManager.uid)
        val response=github.zerorooot.nap511.y115.DirectoryRequestGuard.read(
            listOf("recursive-files",UserSessionManager.uid,UserSessionManager.revision.value,cid,type,order,asc,offset,limit,fcMix)){
            fileApi.recursiveFiles(cid,type,order,asc,offset,limit,fcMix)
        }
        session.requireValid()
        check(response.isSuccess&&github.zerorooot.nap511.y115.DirectoryScope.matches(cid,response.cid,response.path.lastOrNull()?.cid)){
            "递归筛选返回异常或目录范围无法核实"
        }
        return response
    }

    override suspend fun sizeFilteredFiles(cid:String,type:Int?,recursive:Boolean,order:String,asc:Int,offset:Int,limit:Int,
        minSize:Long?,maxSize:Long?):FilesBean{
        require(type==null||type in 1..6||type==99)
        require(minSize==null||minSize>0)
        require(maxSize==null||maxSize>0)
        require(minSize==null||maxSize==null||minSize<=maxSize)
        require(github.zerorooot.nap511.y115.DirectoryScope.validId(cid))
        val session=github.zerorooot.nap511.y115.SessionGuard.capture(UserSessionManager.uid)
        val result=github.zerorooot.nap511.y115.DirectoryRequestGuard.read(
            listOf("size-filter",UserSessionManager.uid,UserSessionManager.revision.value,cid,type,recursive,order,asc,offset,limit,minSize,maxSize)){
            fileApi.sizeFilteredFiles(cid,type?:0,if(recursive)0 else 1,order,asc,offset,limit,minSize?:0L,maxSize?:0L)
        }
        session.requireValid()
        check(result.isSuccess&&github.zerorooot.nap511.y115.DirectoryScope.matches(cid,result.cid,result.path.lastOrNull()?.cid)){
            "大小筛选返回异常或目录范围无法核实"
        }
        return result
    }

    override suspend fun starFile(
        offset: Int,
        order: OrderBean,
        fcMix: Int,
        limit: Int,
    ): FilesBean {
        return if (order.orderType == OrderType.STAR) {
            fileApi.starFile(
                asc = order.asc,
                offset = 0,
                limit = limit,
            )
        } else {
            fileApi.starFile(
                asc = order.asc,
                offset = 0,
                limit = limit,
                order = order.type,
                fcMix = fcMix,
                //加了这个，文件夹置顶就无效了
//                customOrder = 2
            )
        }
    }

    /**
     * 文件加⭐，true 表示加上，false 表示取消
     */
    override suspend fun star(fid: String, star: Boolean): BaseReturnMessage {
        val starString = if (star) "1" else "0"
        return fileApi.star(fid, starString)
    }

    /**
     * 文件置顶，true 表示置顶，false 表示取消
     */
    override suspend fun top(fid: String, top: Boolean): BaseReturnMessage {
        val topString = if (top) "1" else "0"
        return fileApi.top(fid, topString)
    }

    override suspend fun image(pickCode: String, current: Long): ImageDate {
        return fileApi.image(pickCode, current)
    }


    /**
     * 更新并提交视频播放进度至 115 云端历史记录
     *
     * 具备以下特性：
     * 1. 线程切换至 Dispatchers.IO；
     * 2. 包裹在 NonCancellable 中，确保即使外部协程取消，网络请求依然坚持完成；
     * 3. 基础参数与 0 秒过滤保护；
     * 4. 统一日志打印与异常捕获。
     *
     * @param pickCode 视频文件的唯一提取码
     * @param currentDuration 播放进度（秒）
     * @param name 视频文件名（用于调试日志）
     * @return 是否同步成功
     */
    override suspend fun updateVideoHistory(
        pickCode: String,
        currentDuration: Int,
        name: String
    ): Boolean = withContext(Dispatchers.IO + NonCancellable) {
        if (pickCode.isEmpty() || currentDuration <= 5) return@withContext false
        val map = mapOf(
            "op" to "update",
            "pick_code" to pickCode,
            "time" to currentDuration.toString(),
            "category" to "1",
            "format" to "json"
        )
        runCatching {
            val videoHistory = fileApi.videoHistory(map)
            if (!videoHistory.state) {
                XLog.e("更新视频时间失败！ name: $name, time: $currentDuration, pickCode: $pickCode, result: $videoHistory")
                false
            } else {
                XLog.d("更新视频时间成功 name: $name, time: $currentDuration, pickCode: $pickCode, result: $videoHistory")
                true
            }
        }.onFailure { e ->
            XLog.e("更新视频时间异常 name: $name, time: $currentDuration, pickCode: $pickCode", e)
        }.getOrDefault(false)
    }

    override suspend fun video(pickCode: String): VideoInfoBean {
        return fileApi.video(pickCode)
    }

    override suspend fun getFileInfo(cid: String): FileInfo {
        return fileApi.getFileInfo(cid)
    }

    override suspend fun createFolder(
        pid: String, folderName: String
    ): CreateFolderMessage {
        return fileApi.createFolder(pid, folderName)
    }

    private suspend fun executeWithRetry(
        maxRetries: Int = 20,
        delayMs: Long = 1000L,
        block: suspend () -> BaseReturnMessage
    ): BaseReturnMessage {
        val session=github.zerorooot.nap511.y115.SessionGuard.capture()
        var retries = 0
        while (true) {
            session.requireValid()
            val res = block()
            session.requireValid()
            if (res.state) {
                return res
            }
            val err = res.error + res.errorMsg + res.message
            if ((err.contains("尚未执行完成") || err.contains("请稍后再试") || err.contains("尚未完成") || err.contains(
                    "操作尚未完成"
                )) && retries < maxRetries
            ) {
                retries++
                delay(delayMs.milliseconds)
                continue
            }
            return res
        }
    }

    /**
     *  @param currentCid 要移动到的目录
     *  @param removeAllFile 要移动的文件
     */
    override suspend fun removeAllFile(
        currentCid: String,
        removeAllFile: List<FileBean>
    ): BaseReturnMessage {
        val hashMapOf = hashMapOf<String, String>()
        hashMapOf["pid"] = currentCid
        removeAllFile.forEachIndexed { index, fileBean ->
            hashMapOf["fid[$index]"] = fileBean.fileId
        }
        return move(hashMapOf)
    }

    override suspend fun setDownloadPath(cid: String): BaseReturnMessage {
        return fileApi.setDownloadPath(cid)
    }

    override suspend fun move(body: Map<String, String>): BaseReturnMessage {
        val account=UserSessionManager.uid
        return executeWithRetry { fileApi.move(body) }.also { if(it.state) github.zerorooot.nap511.y115.MagnetIndex.relocateRemote(account,body.filterKeys{key->key=="fid"||key.startsWith("fid[")}.values,body["pid"].orEmpty()) }
    }

    override suspend fun recycleList(
        aid: String,
        cid: String,
        offset: String,
        limit: String
    ): RecycleInfo {
        return fileApi.recycleList(aid, cid, offset, limit)
    }

    override suspend fun revert(rid: String): BaseReturnMessage {
        return fileApi.revert(rid)
    }

    override suspend fun recycleCleanAll(password: String): BaseReturnMessage {
        return fileApi.recycleCleanAll(password)
    }

    /**
     * 根据文件名，创建一个去除后缀的文件夹，如果文件夹存在则返回当前cid,不存在则返回文件夹cid
     */
    override suspend fun createFolderAndReturnCid(cid: String, fileName: String): String {
        val unzipFolderName = fileName.substringBeforeLast(".")
        val createFolderMessage = createFolder(
            cid, unzipFolderName
        )
        val returnCid = createFolderMessage.let { if (it.cid == "") cid else it.cid }
        XLog.i("createFolderAndReturnCid $createFolderMessage  inputCid:$cid returnCid:$returnCid ")
        return returnCid
    }

    override suspend fun delete(pid: String, fid: String): BaseReturnMessage {
        val account=UserSessionManager.uid
        return executeWithRetry { fileApi.delete(pid, fid) }.also { if(it.state) github.zerorooot.nap511.y115.MagnetIndex.invalidateRemote(account,listOf(fid)) }
    }

    override suspend fun rename(renameBean: RequestBody): BaseReturnMessage {
        return executeWithRetry { fileApi.rename(renameBean) }.also { if(it.state) github.zerorooot.nap511.y115.MagnetIndex.invalidateArchiveNames(UserSessionManager.uid) }
    }

    override suspend fun unzipFile(
        pickCode: String,
        zipFileCid: String,
        files: List<String>?,
        dirs: List<String>?,
        unzipFolderName: String
    ): Pair<Boolean, String> {
        var state: Boolean
        val unzipFile = fileApi.unzipFile(pickCode, zipFileCid, files, dirs)
        XLog.v("unzipFile JsonElement $unzipFile")
        //解压失败时处理 unzipFile {"state":false,"message":"压缩包已损坏，无法解压","code":51005,"data":[]}
        //{"state":false,"message":"参数错误。","code":990002,"data":[]}
        state = unzipFile.state
        var message = if (state) {
            "后台解压中～"
        } else {
//            "解压失败～${jsonObject.get("message").asString}"
            unzipFile.message
        }
        //当解压失败时，返回
        if (!state) {
            return Pair(false, message)
        }
        //解压
        val extractId = unzipFile.data?.extractId?.toLongOrNull() ?: return Pair(
            false,
            message.ifEmpty { "获取解压任务ID失败" }
        )

        // {"state":true,"message":"","code":"","data":{"extract_id":"id","to_pid":"pid","percent":100}}

        for (i in 1..50) {
            val json = fileApi.unzipFileProcess(extractId)
            XLog.v("unzipFile process $i $json")
            state = json.state
            if (!state) {
                message = json.message
                break
            }
            val process = json.data?.percent ?: 0
            if (process == 100) {
                state = true
                message = "${unzipFolderName}后台解压完成～"
                break
            }
            delay(1000.milliseconds)
        }
        return Pair(state, message)
    }

    /**
     * {"state":true,"message":"","code":"","data":{"extract_status":{"unzip_status":4,"progress":100}}}
     */
    override suspend fun tryToExtract(pickCode: String): Boolean {
        //{"state":true,"message":"","code":"","data":{"extract_status":{"unzip_status":4,"progress":100}}}
        val checkDecryptZip = fileApi.getDecryptZipProcess(pickCode)
        val asInt = checkDecryptZip.data?.extractStatus?.unzipStatus
        XLog.v("Get files/push_extract tryToExtract.checkDecryptZip $checkDecryptZip")
        //之前解压过，密码在115缓存中
        if (asInt == 1) {
            return true
        }
        //6为加密文件
        if (asInt == 6) {
            return false
        }

        //等待解压中
        for (i in 1..100) {
            val json = fileApi.getDecryptZipProcess(pickCode)
            val process = json.data?.extractStatus?.progress
            XLog.v("tryToExtract zip $i $json")
            if (process == 100) {
                return true
            }
            delay(1000.milliseconds)
        }
        return false
    }

    private fun formatZipBean(bean: ZipBean): ZipBean {
        if (bean.fileCategory == 0) {
            return bean.copy(fileIco = R.drawable.folder)
        }
        val timeStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(
            bean.time.toLong() * 1000
        )
        val sizeStr = bean.size.formatFileSize()
        val ico = when (bean.icoString) {
            "apk" -> R.drawable.apk
            "iso" -> R.drawable.iso
            "zip", "7z", "rar" -> R.drawable.zip
            "png", "jpg" -> R.drawable.png
            "mp3" -> R.drawable.mp3
            "txt" -> R.drawable.txt
            "torrent" -> R.drawable.torrent
            else -> R.drawable.other
        }
        return bean.copy(fileIco = ico, timeString = timeStr, sizeString = sizeStr)
    }

    override suspend fun getZipListFile(
        pickCode: String,
        fileName: String,
        paths: String
    ): ZipBeanList {
        val zipListFile = fileApi.getZipListFile(pickCode, fileName, paths)
        val data = zipListFile.getAsJsonObject("data")
        XLog.d("FileRepository.getZipListFile $zipListFile")

        val rawZipBeanList = Gson().fromJson(data, ZipBeanList::class.java) ?: ZipBeanList()
        val sj = StringJoiner("/")
        data.getAsJsonArray("paths")?.forEach { sj.add(it.asJsonObject.get("file_name").asString) }
        val pathStr = sj.toString()
        val formattedItems = rawZipBeanList.list.map { formatZipBean(it) }
        return rawZipBeanList.copy(pathString = pathStr, list = formattedItems)
    }


    override suspend fun decryptZip(pickCode: String, secret: String): Boolean {
        //{"state":true,"message":"","code":"","data":{"unzip_status":4}}
        val json = fileApi.decryptZip(pickCode, secret)
        XLog.v("Post files/push_extract decryptZip $json")
        val asInt = json.data?.unzipStatus ?: -1
        //4 is success,6 is decrypt error,1 is having been done
        return json.state && asInt != 6 && asInt != -1
    }


    override suspend fun checkZipStatus(pickCode: String): ZipStatus {
        return try {
            val response = fileApi.getDecryptZipProcess(pickCode)
            //加密压缩包 {"state":true,"message":"","code":"","data":{"extract_status":{"unzip_status":6,"progress":88}}}
            //正常无加密压缩包 {"state":true,"message":"","code":"","data":{"extract_status":{"unzip_status":4,"progress":100}}}
            //官网显示正在服务器解压 {"state":true,"message":"","code":"","data":{"extract_status":{"unzip_status":1,"progress":5}}}
            //官网显示正在服务器解压,意味着加密或者非加密文件{"state":true,"message":"","code":"","data":{"extract_status":{"unzip_status":0,"progress":0}}}
            //官网显示正在服务器解压,意味着加密或者非加密文件{"state":true,"message":"","code":"","data":{"extract_status":{"unzip_status":2,"progress":30}}}
            XLog.v("Get files/push_extract checkZipStatus $response")
            if (!response.state) {
                ZipStatus.UnsupportedOrError(response.message)
            } else {
                val status = response.data?.extractStatus ?: return ZipStatus.UnsupportedOrError(
                    response.message.ifEmpty { "获取压缩包状态失败" })
                var unzipStatus = status.unzipStatus

                // 2. 特殊状态码二次校验
                if (unzipStatus == 0 || unzipStatus == 2) {
                    val encryptResponse = fileApi.checkEncryptionStatus(pickCode)
                    XLog.v("checkEncryptionStatus: $encryptResponse")

                    if (!encryptResponse.state) {
                        return ZipStatus.UnsupportedOrError(encryptResponse.message)
                    }
                    unzipStatus = encryptResponse.data?.unzipStatus ?: -1
                }

                // 3. 映射到密封类
                when (unzipStatus) {
                    1 -> ZipStatus.Loading(status.progress)
                    4 -> ZipStatus.Normal
                    6 -> ZipStatus.Encrypted
                    else -> ZipStatus.UnsupportedOrError("未知状态: $response")
                }
            }
        } catch (e: CancellationException) {
            XLog.w("checkZipStatus 任务被取消 $e")
            ZipStatus.UnsupportedOrError("任务被取消")
        } catch (e: Exception) {
            // 4. 捕获网络异常、Json语法解析异常等，确保不崩溃
            XLog.e("checkZipStatus 发生异常", e)
            ZipStatus.UnsupportedOrError("网络或系统异常: ${e.localizedMessage}")
        }
    }

    override fun getDownloadUrl(pickCode: String, fileId: String): String? {
        val sha1Util = Sha1Util()
        val okHttpClient = NetworkClient.sharedOkHttpClient
        val tm = System.currentTimeMillis() / 1000
        val m115Encode = sha1Util.m115_encode(pickCode, tm)
        val map = FormBody.Builder().add("data", m115Encode.data).build()

        val request: Request =
            Request.Builder().url("https://proapi.115.com/app/chrome/downurl?t=$tm")
                .addHeader("cookie", UserSessionManager.cookie)
                .addHeader("Content-Type", "application/x-www-form-urlencoded").addHeader(
                    "User-Agent",
                    ConfigKeyUtil.USER_AGENT
                ).post(map).build()

        val returnJson = okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            JsonParser.parseString(response.body.string()).asJsonObject
        }
        val data = returnJson.get("data")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: return null
        val m115Decode = sha1Util.m115_decode(data, m115Encode.key)

        //{"fileId":{"file_name":"a","file_size":"0","pick_code":"pick_code","url":false}}
        val downloadUrl = try {
            JsonParser.parseString(m115Decode).asJsonObject.getAsJsonObject(fileId)
                .getAsJsonObject("url").get("url").asString
        } catch (e: Exception) {
            XLog.w("FileRepository getDownloadUrl: 响应没有可用文件地址")
            null
        }
        return downloadUrl;
    }

    override fun getDownloadInputStream(
        pickCode: String, fileId: String
    ): InputStream? {
        val downloadUrl = getDownloadUrl(pickCode, fileId) ?: return null
        val okHttpClient = NetworkClient.sharedOkHttpClient
        val builder = Request.Builder().url(downloadUrl)
            .addHeader("User-Agent", ConfigKeyUtil.USER_AGENT)
        val host = builder.build().url.host
        if (host == "115.com" || host.endsWith(".115.com")) {
            builder.addHeader("cookie", UserSessionManager.cookie)
        }
        val requestDownload = builder.get().build()
        val responseDownload = okHttpClient.newCall(requestDownload).execute()
        if (!responseDownload.isSuccessful) {
            val code = responseDownload.code
            responseDownload.close()
            throw java.io.IOException("下载请求失败 HTTP $code")
        }
        return responseDownload.body.byteStream()
    }


    override suspend fun music(pickCode: String): String {
        val musicBean = fileApi.music(pickCode, "weixin", "json")
        XLog.d("DefaultFileRepository.music pickCode=$pickCode, state=${musicBean.state}, url=${musicBean.url}, audioUrl=${musicBean.audioUrl}")
        return musicBean.url.ifBlank { musicBean.audioUrl }
    }

    /**
     * 上传本地文件到 115 目录
     * @param file 要上传的本地文件
     * @param targetCid 115 目标目录 CID
     * @param uploadFileName 自定义上传文件名（默认使用 file.name）
     * @param mimeType 文件的 MIME 类型
     */
    override suspend fun uploadFile(
        file: File,
        targetCid: String,
        uploadFileName: String,
        mimeType: String
    ): Base115Response<UploadBean> =
        uploadStream(file.length(),targetCid,uploadFileName,mimeType,{file.inputStream()},{_,_->})

    override suspend fun uploadStream(size:Long,targetCid:String,uploadFileName:String,mimeType:String,
        source:()->InputStream,onProgress:(Long,Long)->Unit):Base115Response<UploadBean> = withContext(Dispatchers.IO) {
        val uid = UserSessionManager.uid
        val cookie = UserSessionManager.cookie
        check(uid.isNotBlank() && cookie.isNotBlank()) { "请先登录115" }
        require(size>=0 && targetCid.matches(Regex("[0-9]{1,32}"))) { "文件大小或目标目录无效" }
        val job=currentCoroutineContext()[Job]
        val client=NetworkClient.sharedOkHttpClient.newBuilder().retryOnConnectionFailure(false)
            .followRedirects(false).followSslRedirects(false).build()
        val gson = Gson()

        val initUrl = "https://uplb.115.com/3.0/sampleinitupload.php"
        val postBody = FormBody.Builder()
            .add("userid", uid).add("filename", uploadFileName)
            .add("filesize", size.toString()).add("target", "U_1_$targetCid").build()

        val initRequest = Request.Builder()
            .url(initUrl)
            .addHeader("cookie", cookie)
            .addHeader("User-Agent", ConfigKeyUtil.USER_AGENT)
            .post(postBody)
            .build()

        val bodyString = uploadResponseText(client.newCall(initRequest))
        val initUploadBean = runCatching {
            gson.fromJson(bodyString, InitUploadBean::class.java)
        }.getOrNull()

        if (initUploadBean == null || initUploadBean.host.isBlank()) {
            XLog.e("FileRepository.uploadFile: 解析初始化上传响应失败")
            return@withContext Base115Response(state = false, message = "解析初始化上传结果失败")
        }

        val host=initUploadBean.host.toHttpUrlOrNull()
        check(host!=null && host.isHttps && (host.host=="115.com" || host.host.endsWith(".115.com") ||
            host.host=="aliyuncs.com" || host.host.endsWith(".aliyuncs.com"))) { "115返回的上传地址不在可信HTTPS范围内" }
        check(UserSessionManager.uid==uid && UserSessionManager.cookie==cookie) { "账号凭证已变化" }
        val streamBody=github.zerorooot.nap511.y115.StreamingUploadBody(size,mimeType.toMediaType(),source,job,
            { check(UserSessionManager.uid==uid && UserSessionManager.cookie==cookie) { "账号凭证已变化" } },onProgress)
        val requestBody: RequestBody = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("name", uploadFileName)
            .addFormDataPart("key", initUploadBean.key)
            .addFormDataPart("policy", initUploadBean.policy)
            .addFormDataPart("OSSAccessKeyId", initUploadBean.oSSAccessKeyId)
            .addFormDataPart("success_action_status", "200")
            .addFormDataPart("callback", initUploadBean.callback)
            .addFormDataPart("signature", initUploadBean.signature)
            .addFormDataPart(
                "file",
                uploadFileName,
                streamBody
            )
            .build()

        val uploadRequest = Request.Builder()
            .url(host)
            .addHeader("origin", "https://115.com")
            .addHeader("referer", "https://115.com")
            .addHeader("User-Agent", ConfigKeyUtil.USER_AGENT)
            .post(requestBody)
            .build()

        val uploadBody = uploadResponseText(client.newCall(uploadRequest))
        check(UserSessionManager.uid==uid) { "账号已切换，请检查原账号上传结果" }

        val type = object : TypeToken<Base115Response<UploadBean>>() {}.type
        runCatching {
            gson.fromJson<Base115Response<UploadBean>>(uploadBody,type)
        }.getOrNull() ?: Base115Response(state=false,message="无法确认上传结果，请检查网盘")
    }

    private suspend fun uploadResponseText(call:Call):String = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object:Callback {
            override fun onFailure(call:Call,e:IOException) {
                if(continuation.isActive) continuation.resumeWithException(IOException("上传连接中断，请检查网盘结果"))
            }
            override fun onResponse(call:Call,response:Response) {
                response.use {
                    try {
                        if(!it.isSuccessful) throw IOException("上传请求失败 HTTP ${it.code}")
                        val body=it.body.string()
                        if(continuation.isActive) continuation.resume(body)
                    } catch(e:Exception) {
                        if(continuation.isActive) continuation.resumeWithException(e)
                    }
                }
            }
        })
    }
}
