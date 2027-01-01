package github.zerorooot.nap511.y115

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import github.zerorooot.nap511.ui.model.SettingUiState

/** A bounded system window. Its unused screen area belongs to the app underneath. */
internal class OfflineWorkbenchWindow(
    private val context: Context,
    private val windows: WindowManager,
    onClose: () -> Unit,
    onDetails: () -> Unit,
    onConfirm: (Boolean) -> Unit,
    onAdvanced: (Boolean) -> Unit,
    onCancel: () -> Unit
) {
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density + 0.5f).toInt()
    private val dark = (context.resources.configuration.uiMode and 0x30) == 0x20
    private val textColor = if (dark) Color.WHITE else Color.rgb(32, 33, 36)
    private val background = if (dark) Color.rgb(36, 38, 42) else Color.rgb(250, 250, 252)

    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun label(value: String, size: Float = 14f) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(textColor)
    }
    private fun button(value: String, action: () -> Unit) = Button(context).apply {
        text = value
        isAllCaps = false
        setOnClickListener { action() }
    }

    private val root = column().apply {
        setPadding(dp(14), dp(12), dp(14), dp(12))
        elevation = dp(8).toFloat()
        background = GradientDrawable().apply {
            setColor(this@OfflineWorkbenchWindow.background)
            cornerRadius = dp(18).toFloat()
        }
    }
    private val draft = column()
    private val rows = column()
    private val status = label("")
    private val choices = RadioGroup(context)
    private val parseChoice = RadioButton(context).apply {
        id = android.view.View.generateViewId()
        text = "解析并选择文件"
        setTextColor(textColor)
    }
    private val directChoice = RadioButton(context).apply {
        id = android.view.View.generateViewId()
        text = "完整离线（不解析种子）"
        setTextColor(textColor)
    }
    private val confirm = button("加入任务台") { onConfirm(isDirect()) }
    private val advanced = button("下载目录与更多选项") { onAdvanced(isDirect()) }
    private val cancel = button("取消新任务", onCancel)
    private val draftTitle = label("新建离线任务", 16f)
    private val destination = label("")

    init {
        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(label("离线任务台", 19f), LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(button("收起", onClose))
        root.addView(header)
        root.addView(status)
        val content = column()
        content.addView(draft)
        content.addView(button("查看完整任务与文件", onDetails))
        content.addView(rows)
        root.addView(ScrollView(context).apply { addView(content) }, LinearLayout.LayoutParams(-1, 0, 1f))
        choices.addView(parseChoice)
        choices.addView(directChoice)
        draft.addView(draftTitle)
        draft.addView(choices)
        draft.addView(destination)
        draft.addView(confirm)
        draft.addView(advanced)
        draft.addView(cancel)
        draft.visibility = android.view.View.GONE

        val display = context.resources.displayMetrics
        val params = WindowManager.LayoutParams(
            minOf(dp(370), (display.widthPixels - dp(24)).coerceAtLeast(dp(1))),
            minOf(dp(455), (display.heightPixels * 0.70f).toInt().coerceAtLeast(dp(1))),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            x = dp(8)
            title = "Y115 离线任务台"
        }
        windows.addView(root, params)
    }

    val attached get() = root.isAttachedToWindow

    fun showDraft(links: List<OfflineLink>, config: SettingUiState?, explicit: String?, direct: Boolean) {
        draft.visibility = if (links.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
        if (links.isEmpty()) return
        val hasMagnet = links.any { it.protocol == OfflineProtocol.MAGNET }
        draftTitle.text = "新建离线任务 · ${links.size} 条"
        choices.visibility = if (hasMagnet) android.view.View.VISIBLE else android.view.View.GONE
        directChoice.isEnabled = config?.effectiveLtxOnly == false
        choices.check(if (direct && directChoice.isEnabled) directChoice.id else parseChoice.id)
        destination.text = when {
            !explicit.isNullOrBlank() -> "使用指定网盘目录"
            config == null -> "正在读取下载设置…"
            else -> links.map { it.protocol.name }.distinct()
                .joinToString("\n") { "$it：${config.offlineDirectory().label(it)}" }
        }
        confirm.isEnabled = config != null
    }

    fun isDirect() = choices.checkedRadioButtonId == directChoice.id

    fun busy(busy: Boolean) {
        confirm.isEnabled = !busy
        advanced.isEnabled = !busy
        cancel.isEnabled = !busy
        parseChoice.isClickable = !busy
        directChoice.isClickable = !busy
    }

    fun message(message: String) { status.text = message }

    fun showTasks(tasks: List<String>) {
        rows.removeAllViews()
        if (tasks.isEmpty()) rows.addView(label("暂无离线任务"))
        tasks.forEach { task ->
            rows.addView(label(task).apply { setPadding(0, dp(7), 0, dp(7)) })
        }
    }

    fun close() { if (attached) windows.removeViewImmediate(root) }
}
