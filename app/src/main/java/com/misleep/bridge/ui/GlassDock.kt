package com.misleep.bridge.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.misleep.bridge.R

/**
 * Floating bottom Dock. Only this surface uses the Liquid Glass treatment:
 * translucent material, an optional blurred backdrop snapshot, a soft edge
 * highlight and a moving selected pill. The rest of the App stays opaque.
 *
 * Layer order on Android 12+:
 *   1. blurred snapshot of the content behind the Dock (full alpha)
 *   2. translucent material tint + highlight stroke (so the blur is visible)
 *   3. selected pill
 *   4. icon/label row
 * On Android 8-11 the blurred snapshot is not used (no RenderEffect); the
 * Dock falls back to a plain translucent fill so no unblurred ghost appears.
 */
class GlassDock(
    context: Context,
    private val palette: Palette,
    labels: List<String>,
    private val icons: List<Int>,
    private val onSelect: (Int) -> Unit
) : FrameLayout(context) {

    private val backdrop = ImageView(context)
    private val glassTint = View(context)
    private val pill = View(context)
    private val row = LinearLayout(context)
    private val items = ArrayList<Item>()
    private var selected = 0
    private val hasBlurSupport = Build.VERSION.SDK_INT >= 31

    private data class Item(
        val container: LinearLayout,
        val icon: ImageView,
        val label: TextView
    )

    init {
        // No padding on the Dock itself: the glass layers must cover the full
        // rounded bounds (padding here would leave an opaque rim and a second
        // inner stroke). The icon row carries the content padding instead.
        setPadding(0, 0, 0, 0)
        clipToOutline = true
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = context.dp(34).toFloat()
            colors = intArrayOf(
                if (palette.isNight) Color.argb(0xF0, 24, 22, 29) else Color.argb(0xF0, 255, 255, 255),
                if (palette.isNight) Color.argb(0xE6, 36, 32, 43) else Color.argb(0xE6, 243, 237, 247)
            )
            orientation = GradientDrawable.Orientation.TL_BR
            setStroke(context.dp(1).coerceAtLeast(1), withAlpha(palette.white, if (palette.isNight) 0x4A else 0x8C))
        }
        elevation = context.dp(12).toFloat()
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, context.dp(34).toFloat())
            }
        }

        if (hasBlurSupport) {
            addView(backdrop, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            backdrop.scaleType = ImageView.ScaleType.FIT_XY
            backdrop.alpha = 1f
            val blurRadius = context.dp(16).toFloat().coerceAtLeast(1f)
            backdrop.setRenderEffect(
                RenderEffect.createBlurEffect(blurRadius, blurRadius, Shader.TileMode.CLAMP)
            )
            // Translucent material tint above the blurred snapshot. Keeping
            // this separate from the opaque fallback background is what makes
            // the blur visible instead of being covered by a 90% fill.
            glassTint.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = context.dp(34).toFloat()
                colors = intArrayOf(
                    if (palette.isNight) Color.argb(0x99, 40, 38, 48) else Color.argb(0x9E, 255, 255, 255),
                    if (palette.isNight) Color.argb(0xBA, 26, 24, 31) else Color.argb(0xB8, 243, 237, 247)
                )
                orientation = GradientDrawable.Orientation.TL_BR
                setStroke(context.dp(1).coerceAtLeast(1), withAlpha(palette.white, if (palette.isNight) 0x4A else 0x8C))
            }
            addView(glassTint, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }

        pill.setBackground(context.roundedBg(withAlpha(palette.primary, if (palette.isNight) 0x3A else 0x26), 26))
        addView(pill, LayoutParams(0, 0))

        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(context.dp(8), context.dp(5), context.dp(8), context.dp(5))
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        labels.forEachIndexed { index, label ->
            val item = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                contentDescription = label
                background = context.circleRippleBg(Color.TRANSPARENT, withAlpha(palette.primary, 36))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                setOnClickListener {
                    press(it)
                    setSelected(index, true)
                    onSelect(index)
                }
            }
            val iconRes = icons.getOrNull(index) ?: icons.firstOrNull() ?: R.drawable.ic_home
            val icon = context.iconView(iconRes, 23, palette.navInactive)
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
            updatePill(selected, false)
        }
        post { updatePill(0, false) }
    }

    fun setSelected(index: Int, animate: Boolean = true) {
        selected = index.coerceIn(0, (items.size - 1).coerceAtLeast(0))
        updatePill(selected, animate)
    }

    fun currentSelection(): Int = selected

    fun setBackdrop(bitmap: Bitmap?) {
        if (hasBlurSupport) backdrop.setImageBitmap(bitmap)
    }

    fun clearBackdrop() {
        if (hasBlurSupport) backdrop.setImageDrawable(null)
    }

    private fun updatePill(index: Int, animate: Boolean) {
        if (items.isEmpty()) return
        val itemWidth = (row.width - row.paddingLeft - row.paddingRight) / items.size
        if (itemWidth <= 0) return
        val targetX = row.paddingLeft + itemWidth * index.toFloat() + dpToPx(6f)
        val targetWidth = (itemWidth - dpToPx(12f)).coerceAtLeast(0)
        val contentHeight = (row.height - row.paddingTop - row.paddingBottom).coerceAtLeast(0)
        val targetHeight = (contentHeight - dpToPx(4f)).coerceAtLeast(0)
        val targetY = row.paddingTop + (contentHeight - targetHeight) / 2f
        val lp = pill.layoutParams
        lp.width = targetWidth
        lp.height = targetHeight
        pill.layoutParams = lp
        pill.translationY = targetY
        if (!animate || Motion.reducedMotion(context)) {
            pill.translationX = targetX
            pill.requestLayout()
        } else {
            pill.animate().translationX(targetX).setDuration(260L).start()
        }
        items.forEachIndexed { i, item ->
            val active = i == index
            item.icon.imageTintList = android.content.res.ColorStateList.valueOf(
                if (active) palette.primary else palette.navInactive
            )
            item.label.setTextColor(if (active) palette.primary else palette.navInactive)
            item.label.typeface = Typeface.create(
                "sans-serif-medium",
                if (active) Typeface.BOLD else Typeface.NORMAL
            )
            item.icon.animate()
                .scaleX(if (active) 1.08f else 1f)
                .scaleY(if (active) 1.08f else 1f)
                .setDuration(if (animate) 220L else 0L)
                .start()
        }
    }

    private fun press(view: View) {
        if (Motion.reducedMotion(context)) return
        view.animate().scaleX(0.94f).scaleY(0.94f).setDuration(80L).withEndAction {
            view.animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
        }.start()
    }

    private fun dpToPx(value: Float): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
}
