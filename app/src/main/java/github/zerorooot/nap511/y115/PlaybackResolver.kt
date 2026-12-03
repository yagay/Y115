package github.zerorooot.nap511.y115

import github.zerorooot.nap511.data.model.VideoBean
import github.zerorooot.nap511.data.model.VideoInfoBean
import github.zerorooot.nap511.data.network.client.UserSessionManager
import github.zerorooot.nap511.data.repository.FileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Shared by file browser, magnet preview, episode switching and recovery. */
class PlaybackResolver(private val repo: FileRepository) {
    private fun secureAddress(raw: String): String {
        val url = raw.toHttpUrlOrNull() ?: return ""
        return if (url.isHttps) raw else if (url.host == "115.com" || url.host.endsWith(".115.com"))
            url.newBuilder().scheme("https").build().toString() else ""
    }
    suspend fun resolve(file: VideoBean, index: Int, forceTranscode: Boolean = false): VideoInfoBean =
        withContext(Dispatchers.IO) {
            require(file.pickCode.isNotBlank()) { "视频提取码缺失" }
            val account = UserSessionManager.uid
            check(account.isNotBlank() && UserSessionManager.cookie.isNotBlank()) { "请先登录115" }
            val fallback = VideoInfoBean(index = index, fileName = file.name, pickCode = file.pickCode, fileId = file.fileId,
                videoUrl = "https://115.com/api/video/m3u8/${file.pickCode}.m3u8", sourceMode = "transcode")
            if (!forceTranscode && file.fileId.isNotBlank()) {
                val original = try { secureAddress(repo.getDownloadUrl(file.pickCode, file.fileId).orEmpty()) }
                catch (e: CancellationException) { throw e } catch (_: Exception) { "" }
                check(UserSessionManager.uid == account) { "账号已切换" }
                if (original.isNotBlank()) return@withContext fallback.copy(videoUrl = original, sourceMode = "original")
            }
            val parsed = try { repo.video(file.pickCode) }
                catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            check(UserSessionManager.uid == account) { "账号已切换" }
            val address = parsed?.let { secureAddress(it.videoUrl) }.orEmpty()
            if (address.isBlank()) fallback else parsed!!.copy(index = index, fileName = parsed.fileName.ifBlank { file.name },
                pickCode = file.pickCode, fileId = file.fileId.ifBlank { parsed.fileId }, videoUrl = address, sourceMode = "transcode")
        }
}
