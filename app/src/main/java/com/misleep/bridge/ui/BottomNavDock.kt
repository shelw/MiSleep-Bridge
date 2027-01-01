package com.misleep.bridge.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.misleep.bridge.R

/**
 * Native-style bottom navigation bar.
 *
 * It is an opaque surface with a 1dp top divider and a Material-style
 * selected indicator around the active icon. No blur, transparency snapshot,
 * refraction or elevation shadow is used. Only the selection indicator and a
 * small icon scale animate; system reduced-motion settings are respected.
 */
class BottomNavDock(
    context: Context,
    private val palette: Palette,
    labels: List<String>,
    private val icons: List<Int>,
    private val onSelect: (Int) -> Unit
) : FrameLayout(context) {

    private val indicator = View(context)
    private val row = LinearLayout(context)
    private val items = ArrayList<Item>()
    private var selected = 0

    private data class Item(
        val container: LinearLayout,
        val icon: ImageView,
        val label: TextView
    )

    init {
        setBackgroundColor(palette.surface)
        clipToOutline = false
        elevation = 0f

        indicator.background = context.roundedBg(
            withAlpha(palette.primary, if (palette.isNight) 0x33 else 0x1F),
            UiTokens.Radius.small
        )
        addView(indicator, LayoutParams(0, 0))

        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(context.dp(8), context.dp(6), context.dp(8), context.dp(6))
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        labels.forEachIndexed { index, label ->
            val item = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                contentDescription = label
                background = context.rippleBg(
                    context.roundedBg(Color.TRANSPARENT, UiTokens.Radius.small),
                    withAlpha(palette.primary, 32)
                )
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                setOnClickListener {
                    press(it)
                    setSelected(index, true)
                    onSelect(index)
                }
            }
            val iconRes = icons.getOrNull(index) ?: icons.firstOrNull() ?: R.drawable.ic_home
            val icon = context.iconView(iconRes, 24, palette.navInactive)
            val labelView = context.appText(label, 10.5f, palette.navInactive, medium = true).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = context.dp(3) }
            }
            item.addView(icon)
            item.addView(labelView)
            row.addView(item)
            items += Item(item, icon, labelView)
        }
        row.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateIndicator(selected, false)
        }
        post { updateIndicator(0, false) }

        // 1dp divider sits above the row so it is never hidden by a child.
        addView(
            View(context).apply { setBackgroundColor(withAlpha(palette.outlineVariant, 0x99)) },
            LayoutParams(LayoutParams.MATCH_PARENT, context.dp(1)).apply { gravity = Gravity.TOP }
        )
    }

    fun setSelected(index: Int, animate: Boolean = true) {
        selected = index.coerceIn(0, (items.size - 1).coerceAtLeast(0))
        updateIndicator(selected, animate)
    }

    fun currentSelection(): Int = selected

    private fun updateIndicator(index: Int, animate: Boolean) {
        if (items.isEmpty()) return
        val itemWidth = (row.width - row.paddingLeft - row.paddingRight) / items.size
        if (itemWidth <= 0) return
        val indicatorWidth = (itemWidth * 0.56f)
            .coerceAtLeast(dpToPx(48f).toFloat())
            .coerceAtMost(dpToPx(64f).toFloat())
        val indicatorHeight = dpToPx(30f)
        val targetX = row.paddingLeft + itemWidth * index.toFloat() +
            (itemWidth - indicatorWidth) / 2f
        val contentHeight = (row.height - row.paddingTop - row.paddingBottom).coerceAtLeast(0)
        // Icon centre sits slightly above the icon+label group centre.
        val targetY = row.paddingTop + (contentHeight - indicatorHeight) / 2f - dpToPx(7f)
        val lp = indicator.layoutParams
        lp.width = indicatorWidth.toInt()
        lp.height = indicatorHeight
        indicator.layoutParams = lp
        indicator.translationY = targetY
        if (!animate || Motion.reducedMotion(context)) {
            indicator.translationX = targetX
            indicator.requestLayout()
        } else {
            indicator.animate().translationX(targetX).setDuration(220L).start()
        }
        items.forEachIndexed { i, item ->
            val active = i == index
            item.icon.imageTintList = ColorStateList.valueOf(
                if (active) palette.primary else palette.navInactive
            )
            item.label.setTextColor(if (active) palette.primary else palette.navInactive)
            item.label.typeface = Typeface.create(
                "sans-serif-medium",
                if (active) Typeface.BOLD else Typeface.NORMAL
            )
            item.container.isSelected = active
            item.icon.animate()
                .scaleX(if (active) 1.06f else 1f)
                .scaleY(if (active) 1.06f else 1f)
                .setDuration(if (animate) 200L else 0L)
                .start()
        }
    }

    private fun press(view: View) {
        if (Motion.reducedMotion(context)) return
        view.animate().scaleX(0.95f).scaleY(0.95f).setDuration(80L).withEndAction {
            view.animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
        }.start()
    }

    private fun dpToPx(value: Float): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
}
