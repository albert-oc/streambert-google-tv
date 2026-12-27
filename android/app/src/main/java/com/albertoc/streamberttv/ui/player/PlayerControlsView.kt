package com.albertoc.streamberttv.ui.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.isVisible
import kotlin.math.roundToInt

data class MenuEntry(
    val label: String,
    val kind: Kind = Kind.Option,
    val checked: Boolean = false,
    val action: (() -> Unit)? = null,
) {
    enum class Kind { Header, Info, Option }

    val selectable: Boolean get() = kind == Kind.Option && action != null
}

/** Netflix-style overlay drawn over the WebView. Pure view layer: the activity owns state and keys. */
class PlayerControlsView(context: Context) : FrameLayout(context) {
    private val accent = 0xFFE50914.toInt()
    private val textPrimary = 0xFFF5F7FA.toInt()
    private val textMuted = 0xFFB8C0CC.toInt()

    private val panel: LinearLayout
    private val titleView: TextView
    private val subtitleView: TextView
    private val currentView: TextView
    private val durationView: TextView
    private val seekBar: SeekBarView
    private val buttonsRow: LinearLayout
    private val centerIcon: TextView
    private val hintView: TextView
    private val menuPanel: LinearLayout
    private val menuTitle: TextView
    private val menuScroll: ScrollView
    private val menuList: LinearLayout
    private val countdownCard: TextView

    private var menuEntries: List<MenuEntry> = emptyList()
    var menuIndex = -1
        private set

    val panelVisible: Boolean get() = panel.isVisible
    val menuVisible: Boolean get() = menuPanel.isVisible
    val countdownVisible: Boolean get() = countdownCard.isVisible

    private val hideHint = Runnable { hintView.animate().alpha(0f).setDuration(250).withEndAction { hintView.isVisible = false } }
    private val hideCenter = Runnable { centerIcon.animate().alpha(0f).setDuration(200).withEndAction { centerIcon.isVisible = false } }

    init {
        isClickable = false
        isFocusable = false

        panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(48), dp(64), dp(48), dp(28))
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0xF0000000.toInt(), 0xB0000000.toInt(), 0x00000000),
            )
            isVisible = false
        }
        titleView = label(22f, textPrimary, bold = true)
        subtitleView = label(15f, textMuted)
        panel.addView(titleView)
        panel.addView(subtitleView)

        val seekRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14), 0, dp(10))
        }
        currentView = label(14f, textPrimary).apply { minWidth = dp(64) }
        seekBar = SeekBarView(context)
        durationView = label(14f, textPrimary).apply { minWidth = dp(64); gravity = Gravity.END }
        seekRow.addView(currentView)
        seekRow.addView(seekBar, LinearLayout.LayoutParams(0, dp(24), 1f).apply { marginStart = dp(12); marginEnd = dp(12) })
        seekRow.addView(durationView)
        panel.addView(seekRow)

        buttonsRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        panel.addView(buttonsRow)
        addView(panel, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))

        centerIcon = label(40f, textPrimary, bold = true).apply {
            gravity = Gravity.CENTER
            minWidth = dp(120)
            minHeight = dp(120)
            setPadding(dp(24), dp(12), dp(24), dp(12))
            background = rounded(0x99000000.toInt(), dp(60).toFloat())
            isVisible = false
        }
        addView(centerIcon, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        hintView = label(15f, textPrimary).apply {
            setPadding(dp(20), dp(10), dp(20), dp(10))
            background = rounded(0xCC14181F.toInt(), dp(20).toFloat())
            isVisible = false
        }
        addView(
            hintView,
            LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
                .apply { topMargin = dp(28) },
        )

        menuPanel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(36), dp(28), dp(28))
            setBackgroundColor(0xF20B0F14.toInt())
            isVisible = false
        }
        menuTitle = label(20f, textPrimary, bold = true).apply { setPadding(dp(12), 0, 0, dp(16)) }
        menuList = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        menuScroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false; addView(menuList) }
        menuPanel.addView(menuTitle)
        menuPanel.addView(menuScroll)
        addView(menuPanel, LayoutParams(dp(420), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END))

        countdownCard = label(16f, textPrimary).apply {
            setPadding(dp(22), dp(16), dp(22), dp(16))
            background = rounded(0xE614181F.toInt(), dp(14).toFloat()).apply { setStroke(dp(2), accent) }
            isVisible = false
        }
        addView(
            countdownCard,
            LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END)
                .apply { setMargins(0, 0, dp(48), dp(48)) },
        )
    }

    fun setTitle(title: String, subtitle: String?) {
        titleView.text = title
        subtitleView.text = subtitle.orEmpty()
        subtitleView.isVisible = !subtitle.isNullOrBlank()
    }

    fun setProgress(position: Double, duration: Double) {
        currentView.text = formatTime(position)
        durationView.text = if (duration > 0) formatTime(duration) else "--:--"
        seekBar.fraction = if (duration > 0) (position / duration).toFloat().coerceIn(0f, 1f) else 0f
    }

    /** [focusedButton] = -1 with [seekFocused] false shows the panel without a focus ring (peek). */
    fun showPanel(seekFocused: Boolean, buttons: List<String>, focusedButton: Int) {
        seekBar.focused = seekFocused
        renderButtons(buttons, focusedButton)
        panel.animate().cancel()
        if (!panel.isVisible) {
            panel.alpha = 0f
            panel.isVisible = true
        }
        panel.animate().alpha(1f).setDuration(150)
    }

    fun hidePanel() {
        if (!panel.isVisible) return
        panel.animate().cancel()
        panel.animate().alpha(0f).setDuration(200).withEndAction { panel.isVisible = false }
    }

    private fun renderButtons(labels: List<String>, focused: Int) {
        buttonsRow.removeAllViews()
        labels.forEachIndexed { i, text ->
            val isFocused = i == focused
            val button = label(15f, if (isFocused) 0xFF000000.toInt() else textPrimary, bold = isFocused).apply {
                this.text = text
                setPadding(dp(18), dp(9), dp(18), dp(9))
                background = rounded(if (isFocused) textPrimary else 0x33FFFFFF, dp(18).toFloat())
            }
            buttonsRow.addView(
                button,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { marginEnd = dp(12) },
            )
        }
    }

    fun flashCenter(text: String) {
        removeCallbacks(hideCenter)
        centerIcon.animate().cancel()
        centerIcon.text = text
        centerIcon.alpha = 1f
        centerIcon.isVisible = true
        postDelayed(hideCenter, 700)
    }

    fun showHint(text: String, durationMs: Long = 3_000) {
        removeCallbacks(hideHint)
        hintView.animate().cancel()
        hintView.text = text
        hintView.alpha = 1f
        hintView.isVisible = true
        postDelayed(hideHint, durationMs)
    }

    fun showMenu(title: String, entries: List<MenuEntry>, preferredIndex: Int = -1) {
        menuTitle.text = title
        menuEntries = entries
        menuIndex = when {
            preferredIndex in entries.indices && entries[preferredIndex].selectable -> preferredIndex
            else -> entries.indexOfFirst { it.selectable && it.checked }.takeIf { it >= 0 }
                ?: entries.indexOfFirst { it.selectable }
        }
        renderMenu()
        menuPanel.isVisible = true
    }

    fun hideMenu() {
        menuPanel.isVisible = false
        menuEntries = emptyList()
        menuIndex = -1
    }

    fun moveMenu(delta: Int) {
        if (menuEntries.isEmpty()) return
        var i = menuIndex
        repeat(menuEntries.size) {
            i += delta
            if (i !in menuEntries.indices) return
            if (menuEntries[i].selectable) {
                menuIndex = i
                renderMenu()
                return
            }
        }
    }

    fun selectedMenuAction(): (() -> Unit)? = menuEntries.getOrNull(menuIndex)?.takeIf { it.selectable }?.action

    private fun renderMenu() {
        menuList.removeAllViews()
        menuEntries.forEachIndexed { i, entry ->
            val row = when (entry.kind) {
                MenuEntry.Kind.Header -> label(13f, textMuted, bold = true).apply {
                    text = entry.label.uppercase()
                    letterSpacing = 0.08f
                    setPadding(dp(12), dp(18), dp(12), dp(6))
                }
                MenuEntry.Kind.Info -> label(14f, textMuted).apply {
                    text = entry.label
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                }
                MenuEntry.Kind.Option -> {
                    val focused = i == menuIndex
                    val color = if (focused) 0xFF000000.toInt() else textPrimary
                    LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(dp(12), dp(10), dp(12), dp(10))
                        background = if (focused) rounded(textPrimary, dp(10).toFloat()) else null
                        addView(
                            label(17f, color, bold = true).apply { text = if (entry.checked) "✓" else "" },
                            LinearLayout.LayoutParams(dp(22), LayoutParams.WRAP_CONTENT),
                        )
                        addView(
                            label(17f, color, bold = focused).apply { text = entry.label },
                            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
                        )
                    }
                }
            }
            menuList.addView(row)
        }
        menuScroll.post {
            val child = menuList.getChildAt(menuIndex) ?: return@post
            menuScroll.smoothScrollTo(0, (child.top - menuScroll.height / 3).coerceAtLeast(0))
        }
    }

    fun showCountdown(text: String) {
        countdownCard.text = text
        countdownCard.isVisible = true
    }

    fun hideCountdown() {
        countdownCard.isVisible = false
    }

    private fun label(size: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setShadowLayer(4f, 0f, 1f, 0x99000000.toInt())
    }

    private fun rounded(color: Int, radius: Float) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private class SeekBarView(context: Context) : View(context) {
        private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55FFFFFF }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE50914.toInt() }
        private val thumb = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
        private val rect = RectF()

        var fraction = 0f
            set(value) { field = value; invalidate() }
        var focused = false
            set(value) { field = value; invalidate() }

        override fun onDraw(canvas: Canvas) {
            val d = resources.displayMetrics.density
            val barHeight = (if (focused) 6f else 4f) * d
            val cy = height / 2f
            rect.set(0f, cy - barHeight / 2, width.toFloat(), cy + barHeight / 2)
            canvas.drawRoundRect(rect, barHeight, barHeight, track)
            val x = width * fraction
            rect.set(0f, cy - barHeight / 2, x, cy + barHeight / 2)
            canvas.drawRoundRect(rect, barHeight, barHeight, fill)
            canvas.drawCircle(x.coerceIn(0f, width.toFloat()), cy, (if (focused) 10f else 6f) * d, if (focused) thumb else fill)
        }
    }

    companion object {
        fun formatTime(seconds: Double): String {
            if (!seconds.isFinite() || seconds < 0) return "--:--"
            val total = seconds.toLong()
            val h = total / 3600
            val m = (total % 3600) / 60
            val s = total % 60
            return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
        }
    }
}
