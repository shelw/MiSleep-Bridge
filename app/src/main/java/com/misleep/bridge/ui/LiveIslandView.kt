package com.misleep.bridge.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * In-App Live Island capsule. It is GONE when no live activity exists and
 * never requests a system overlay permission.
 */
class LiveIslandView(
    context: Context,
    private val palette: Palette,
    private val onClick: () -> Unit
) : LinearLayout(context) {

    private val dot = View(context)
    private val title = context.appText("", 12f, Color.WHITE, medium = true)
    private val detail = context.appText("", 11f, withAlpha(Color.WHITE, 0xD0))
    private var expanded = false
    private var autoHide: Runnable? = null
    /** Optional bridge to the native notification; called with (title, detail, tone, autoHideMs). */
    var onShown: ((String, String, Int, Long?) -> Unit)? = null
    var onHidden: (() -> Unit)? = null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(14), context.dp(8), context.dp(16), context.dp(8))
        background = context.roundedBg(
            if (palette.isNight) Color.argb(0xEE, 18, 17, 22) else Color.argb(0xEE, 28, 27, 33),
            28
        )
        elevation = context.dp(10).toFloat()
        isClickable = true
        isFocusable = true
        setOnClickListener {
            // First tap expands the capsule to show the detail line; a tap
            // while expanded opens the page that owns the live activity.
            if (!expanded && detail.text.isNotBlank()) {
                expanded = true
                detail.visibility = View.VISIBLE
            } else {
                expanded = false
                detail.visibility = View.GONE
                onClick()
            }
        }
        contentDescription = "实时状态胶囊，点击展开，再次点击进入对应页面"

        dot.layoutParams = LayoutParams(context.dp(8), context.dp(8))
        dot.background = context.roundedBg(palette.primary, 50)
        addView(dot)
        title.layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = context.dp(8)
        }
        title.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        addView(title)
        detail.layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = context.dp(10)
        }
        detail.visibility = View.GONE
        addView(detail)
        visibility = View.GONE
    }

    fun show(
        titleText: String,
        detailText: String = "",
        toneColor: Int = palette.primary,
        autoHideAfterMs: Long? = null,
        expanded: Boolean = false
    ) {
        autoHide?.let { removeCallbacks(it) }
        title.text = titleText
        detail.text = detailText
        dot.background = context.roundedBg(toneColor, 50)
        this.expanded = expanded
        detail.visibility = if (expanded) View.VISIBLE else View.GONE
        visibility = View.VISIBLE
        // Cancel a pending hide animation first: otherwise its end action
        // (visibility = GONE) can fire after this show() and hide the new state.
        animate().cancel()
        if (Motion.reducedMotion(context)) {
            alpha = 1f
            translationY = 0f
            scaleX = 1f
            scaleY = 1f
        } else {
            alpha = 0f
            translationY = -context.dp(14).toFloat()
            scaleX = 0.92f
            scaleY = 0.92f
            animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                .setDuration(240L).start()
        }
        autoHideAfterMs?.let { delay ->
            val runnable = Runnable { hideInternal(notify = false) }
            autoHide = runnable
            postDelayed(runnable, delay)
        }
        runCatching { onShown?.invoke(titleText, detailText, toneColor, autoHideAfterMs) }
    }

    fun hide() {
        hideInternal(notify = true)
    }

    private fun hideInternal(notify: Boolean) {
        autoHide?.let { removeCallbacks(it) }
        autoHide = null
        if (notify) runCatching { onHidden?.invoke() }
        if (visibility != View.VISIBLE) return
        if (Motion.reducedMotion(context)) {
            visibility = View.GONE
        } else {
            animate().alpha(0f).translationY(-context.dp(10).toFloat()).setDuration(180L)
                .withEndAction { if (alpha <= 0.01f) visibility = View.GONE }.start()
        }
    }
}
