package github.zerorooot.nap511.y115

import android.app.AlertDialog
import android.content.Intent
import android.widget.LinearLayout
import android.widget.CheckBox
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.google.gson.Gson
import github.zerorooot.nap511.data.model.*
import github.zerorooot.nap511.data.repository.FileRepository
import github.zerorooot.nap511.data.repository.SettingsRepository
import github.zerorooot.nap511.ui.activity.VideoActivity
import github.zerorooot.nap511.ui.navigation.extractSubtitles
import github.zerorooot.nap511.util.ConfigKeyUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

/** Explicit confirmation, isolated cloud staging, review, playback or move. */
class MagnetPreview(
    private val activity: ComponentActivity,
    private val repo: FileRepository,
    private val settings: SettingsRepository
) {
    private val prefs = activity.getSharedPreferences("y115_filter", 0)
    private var videoOnly = prefs.getBoolean("video_only", true)
    private var minMiB = prefs.getInt("min_mib", 100).coerceIn(0, 500)
    private var job: Job? = null
    private var dialog: AlertDialog? = null
    private data class Entry(val file: FileBean, val parent: String, val path: String)
    private fun toast(message: String) = Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
    private fun finish() { dialog?.dismiss(); activity.finishAndRemoveTask() }
    private fun savePrefs() = prefs.edit().putBoolean("video_only", videoOnly).putInt("min_mib", minMiB).apply()
    private fun controls(): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(32, 8, 32, 8)
        addView(CheckBox(activity).apply {
            text = "默认只选视频"; isChecked = videoOnly
            setOnCheckedChangeListener { _, checked -> videoOnly = checked; savePrefs() }
        })
        val label = TextView(activity).apply { text = "最小文件大小：$minMiB MiB" }
        addView(label)
        addView(SeekBar(activity).apply {
            max = 500; progress = minMiB
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) { minMiB = value; label.text = "最小文件大小：$value MiB" }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) { savePrefs() }
            })
        })
        addView(TextView(activity).apply { text = "115 将先提交云下载。资源出现在独立目录后才能过滤。不会自动删除云端文件。" })
    }
    fun show(magnet: String) {
        dialog = AlertDialog.Builder(activity).setTitle("Y115 · 磁力处理")
            .setView(controls()).setPositiveButton("解析并选择") { _, _ -> savePrefs(); submit(magnet) }
            .setNegativeButton("取消") { _, _ -> finish() }.setOnCancelListener { finish() }.show()
    }
    private fun submit(magnet: String) {
        val status = TextView(activity).apply { setPadding(32, 24, 32, 24); text = "正在提交云下载…" }
        dialog = AlertDialog.Builder(activity).setTitle("磁力资源").setView(status)
            .setNegativeButton("关闭") { _, _ -> job?.cancel(); finish() }.setOnCancelListener { job?.cancel(); finish() }.show()
        job = activity.lifecycleScope.launch {
            try {
                val dest = settings.getDataSuspend(ConfigKeyUtil.DEFAULT_OFFLINE_CID, "0").ifBlank { "0" }
                val name = "Y115-preview-${UUID.randomUUID().toString().take(12)}"
                val folder = repo.createFolder(dest, name)
                check(folder.state && folder.cid.isNotBlank() && folder.cid != dest) { "无法创建独立预览目录" }
                val cid = folder.cid
                val response = try { repo.addOfflineTask(listOf(magnet), cid, name) { } }
                    finally { withContext(NonCancellable) { try { repo.setDownloadPath(dest) } catch (_: Exception) { } } }
                check(response.first) { response.second }
                var entries = emptyList<Entry>()
                repeat(30) { attempt ->
                    status.text = "已提交，等待115返回文件… ${attempt + 1}/30\n目录：$name"
                    entries = scan(cid)
                    if (entries.any { it.file.pickCode.isNotBlank() && MagnetFilter.isVideo(it.file.name, it.file.isVideo == 1) }) {
                        dialog?.dismiss(); review(entries, dest, cid, name); return@launch
                    }
                    delay(3000)
                }
                dialog?.dismiss()
                if (entries.isNotEmpty()) review(entries, dest, cid, name)
                else { toast("云下载仍在处理，请在网盘目录 $name 或离线任务中查看"); finish() }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { dialog?.dismiss(); toast(e.message ?: "磁力处理失败"); finish() }
        }
    }
    private suspend fun scan(root: String): List<Entry> {
        val results = mutableListOf<Entry>()
        val queue = ArrayDeque<Pair<String, String>>().apply { add(root to "") }
        val visited = mutableSetOf<String>()
        while (queue.isNotEmpty() && visited.size < 200 && results.size < 5000) {
            val (cid, prefix) = queue.removeFirst()
            if (!visited.add(cid)) continue
            var offset = 0
            val seenPages = mutableSetOf<List<String>>()
            while (offset < 5000 && results.size < 5000) {
                val page = repo.getFiles(cid = cid, limit = 200, offset = offset, fcMix = 1)
                check(page.isSuccess) { "115 文件列表读取失败" }
                val items = page.fileBeanList
                if (items.isEmpty()) break
                if (!seenPages.add(items.map { it.fileId.ifEmpty { it.categoryId } })) break
                for (file in items) {
                    val path = if (prefix.isEmpty()) file.name else "$prefix/${file.name}"
                    if (file.fileId.isBlank() && file.categoryId.isNotBlank() && file.categoryId != cid) queue.add(file.categoryId to path)
                    else if (file.fileId.isNotBlank()) results.add(Entry(file, cid, path))
                }
                offset += items.size
                if (page.count > 0 && offset >= page.count) break
            }
        }
        return results.distinctBy { it.file.fileId }.sortedBy { it.path }
    }
    private fun review(entries: List<Entry>, dest: String, staging: String, name: String) {
        val checked = BooleanArray(entries.size) { i -> entries[i].file.let { MagnetFilter.matches(it.name, it.size.toLongOrNull() ?: -1, minMiB, videoOnly, it.isVideo == 1) } }
        val labels = entries.map { "${it.path}\n${(it.file.size.toLongOrNull() ?: 0) / 1048576} MiB" }.toTypedArray()
        val picker = AlertDialog.Builder(activity).setTitle("选择文件（已发现 ${entries.size}）")
            .setMultiChoiceItems(labels, checked) { _, i, value -> checked[i] = value }
            .setPositiveButton("播放", null).setNeutralButton("保存所选", null)
            .setNegativeButton("关闭") { _, _ -> finish() }.setOnCancelListener { finish() }.create()
        dialog = picker; picker.show()
        picker.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val selected = entries.filterIndexed { i, _ -> checked[i] }
                .filter { MagnetFilter.isVideo(it.file.name, it.file.isVideo == 1) && it.file.pickCode.isNotBlank() }
            if (selected.isEmpty()) { toast("请选择已可预览的视频"); return@setOnClickListener }
            picker.dismiss(); play(selected, entries)
        }
        picker.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val selected = entries.filterIndexed { i, _ -> checked[i] }
            if (selected.isEmpty()) { toast("请先选择文件"); return@setOnClickListener }
            AlertDialog.Builder(activity).setTitle("保存所选 ${selected.size} 个文件？")
                .setMessage("移动到默认离线目录，未选文件仍留在 $name。子目录结构不会保留；如有重名，服务端可能拒绝移动。")
                .setNegativeButton("取消", null).setPositiveButton("确认保存") { _, _ ->
                    picker.dismiss(); moveSelected(selected, dest, staging)
                }.show()
        }
    }
    private fun play(selected: List<Entry>, all: List<Entry>) {
        job = activity.lifecycleScope.launch {
            try {
                val first = selected.first().file
                val video = VideoInfoBean(index = 0, fileName = first.name, pickCode = first.pickCode,
                    fileId = first.fileId, parentId = selected.first().parent, fileSize = first.size,
                    videoUrl = "http://115.com/api/video/m3u8/${first.pickCode}.m3u8")
                val params = LaunchVideoParams(video, VideoAttributeBean(videoLinkMode = false),
                    extractSubtitles(all.filter { it.parent == selected.first().parent }.map { it.file }),
                    selected.map { VideoBean(pickCode = it.file.pickCode, fileId = it.file.fileId, name = it.file.name) }, selected.first().parent)
                activity.startActivity(Intent(activity, VideoActivity::class.java).putExtra("bean", Gson().toJson(params)))
                activity.finish()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { toast(e.message ?: "播放启动失败"); finish() }
        }
    }
    private fun moveSelected(selected: List<Entry>, dest: String, staging: String) {
        job = activity.lifecycleScope.launch {
            try {
                check(dest != staging && selected.all { it.file.fileId.isNotBlank() })
                val res = repo.removeAllFile(dest, selected.map { it.file })
                check(res.state) { res.errorMsg.ifBlank { res.message } }
                toast("已提交所选文件的移动请求；未选文件仍在独立目录")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { toast(e.message ?: "保存失败，请在网盘检查结果") }
            finally { finish() }
        }
    }
}
