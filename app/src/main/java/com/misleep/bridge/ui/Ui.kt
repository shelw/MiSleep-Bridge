package com.misleep.bridge.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.misleep.bridge.R

/**
 * Shared visual tokens. New screens should use these instead of ad-hoc
 * spacing/radius values; the card helper below normalises legacy radii so
 * older screens converge on the same shape without a risky full rewrite.
 */
object UiTokens {
    object Space {
        const val screenH = 20
        const val screenTop = 16
        const val cardGap = 14
        const val cardPadding = 16
    }

    object Radius {
        const val card = 24
        const val small = 16
        const val pill = 28
    }

    object Type {
        const val screenTitle = 24f
        const val sectionTitle = 16f
        const val body = 13f
        const val caption = 11.5f
    }
}

class Palette(private val context: Context) {
    val isNight: Boolean =
        (context.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    private fun c(id: Int): Int = context.getColor(id)

    val background = c(R.color.background)
    val surface = c(R.color.surface)
    val surfaceContainer = c(R.color.surface_container)
    val surfaceContainerHigh = c(R.color.surface_container_high)
    val primary = c(R.color.primary)
    val onPrimary = c(R.color.on_primary)
    val primaryContainer = c(R.color.primary_container)
    val onPrimaryContainer = c(R.color.on_primary_container)
    val secondary = c(R.color.secondary)
    val secondaryContainer = c(R.color.secondary_container)
    val onSecondaryContainer = c(R.color.on_secondary_container)
    val textPrimary = c(R.color.text_primary)
    val textSecondary = c(R.color.text_secondary)
    val outline = c(R.color.outline)
    val outlineVariant = c(R.color.outline_variant)
    val success = c(R.color.success)
    val successContainer = c(R.color.success_container)
    val onSuccessContainer = c(R.color.on_success_container)
    val warning = c(R.color.warning)
    val warningContainer = c(R.color.warning_container)
    val onWarningContainer = c(R.color.on_warning_container)
    val error = c(R.color.error)
    val errorContainer = c(R.color.error_container)
    val onErrorContainer = c(R.color.on_error_container)
    val chipNeutral = c(R.color.chip_neutral)
    val onChipNeutral = c(R.color.on_chip_neutral)
    val bannerStart = c(R.color.banner_start)
    val bannerEnd = c(R.color.banner_end)
    val bannerText = c(R.color.banner_text)
    val bannerTextSecondary = c(R.color.banner_text_secondary)
    val bannerMoon = c(R.color.banner_moon)
    val stageAwake = c(R.color.stage_awake)
    val stageLight = c(R.color.stage_light)
    val stageDeep = c(R.color.stage_deep)
    val stageRem = c(R.color.stage_rem)
    val miOrange = c(R.color.mi_orange)
    val hcBlue = c(R.color.hc_blue)
    val checkGreen = c(R.color.check_green)
    val dataTypeHeart = c(R.color.data_type_heart)
    val dataTypeActivity = c(R.color.data_type_activity)
    val navInactive = c(R.color.nav_inactive)
    val white = c(R.color.white)
    val black = c(R.color.black)
}

fun Context.dp(value: Int): Int =
    (value * resources.displayMetrics.density + 0.5f).toInt()

fun withAlpha(color: Int, alpha: Int): Int =
    Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

fun Context.roundedBg(
    color: Int,
    radiusDp: Int,
    strokeColor: Int? = null,
    strokeDp: Float = 1f
): GradientDrawable = GradientDrawable().apply {
    shape = GradientDrawable.RECTANGLE
    cornerRadius = dp(radiusDp).toFloat()
    setColor(color)
    if (strokeColor != null) {
        setStroke(dp(strokeDp.toInt()).coerceAtLeast(1), strokeColor)
    }
}

fun Context.topRoundedBg(color: Int, radiusDp: Int): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(color)
        cornerRadii = floatArrayOf(
            dp(radiusDp).toFloat(), dp(radiusDp).toFloat(),
            dp(radiusDp).toFloat(), dp(radiusDp).toFloat(),
            0f, 0f,
            0f, 0f
        )
    }

fun Context.gradientBg(start: Int, end: Int, radiusDp: Int): GradientDrawable =
    GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(start, end)).apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radiusDp).toFloat()
    }

fun Context.rippleBg(content: Drawable, rippleColor: Int): RippleDrawable =
    RippleDrawable(ColorStateList.valueOf(rippleColor), content, null)

fun Context.circleRippleBg(contentColor: Int, rippleColor: Int): RippleDrawable {
    val mask = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.WHITE)
    }
    return RippleDrawable(ColorStateList.valueOf(rippleColor), ColorDrawable(contentColor), mask)
}

fun Context.appText(
    text: String,
    sizeSp: Float,
    color: Int,
    medium: Boolean = false,
    bold: Boolean = false,
    lineSpacing: Float = 1f
): TextView = TextView(this).apply {
    this.text = text
    setTextColor(color)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    typeface = when {
        bold -> Typeface.create("sans-serif", Typeface.BOLD)
        medium -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
        else -> Typeface.create("sans-serif", Typeface.NORMAL)
    }
    includeFontPadding = false
    setLineSpacing(0f, lineSpacing)
}

fun Context.iconView(res: Int, sizeDp: Int, tint: Int, paddingDp: Int = 0): ImageView =
    ImageView(this).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(tint)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        if (paddingDp > 0) setPadding(dp(paddingDp), dp(paddingDp), dp(paddingDp), dp(paddingDp))
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

fun Context.iconButton(
    res: Int,
    sizeDp: Int,
    tint: Int,
    palette: Palette,
    contentDescription: String,
    onClick: () -> Unit
): ImageView = ImageView(this).apply {
    setImageResource(res)
    imageTintList = ColorStateList.valueOf(tint)
    scaleType = ImageView.ScaleType.CENTER_INSIDE
    setPadding(dp((sizeDp - 24) / 2), dp((sizeDp - 24) / 2), dp((sizeDp - 24) / 2), dp((sizeDp - 24) / 2))
    layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    background = circleRippleBg(Color.TRANSPARENT, withAlpha(palette.primary, 48))
    this.contentDescription = contentDescription
    isClickable = true
    isFocusable = true
    setOnClickListener { onClick() }
}

fun Context.pillButton(
    text: String,
    iconRes: Int?,
    bg: Int,
    fg: Int,
    palette: Palette,
    contentDescription: String = text,
    onClick: () -> Unit
): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER
    minimumHeight = dp(56)
    setPadding(dp(20), 0, dp(20), 0)
    background = rippleBg(roundedBg(bg, 28), withAlpha(fg, 44))
    this.contentDescription = contentDescription
    isClickable = true
    isFocusable = true
    setOnClickListener { onClick() }

    if (iconRes != null) {
        val icon = iconView(iconRes, 20, fg)
        addView(icon)
    }
    val label = appText(text, 15f, fg, medium = true)
    if (iconRes != null) {
        (label.layoutParams as? LinearLayout.LayoutParams)?.let {
            it.marginStart = dp(8)
        } ?: run {
            label.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) }
        }
    }
    addView(label)
}

fun Context.chip(text: String, bg: Int, fg: Int): TextView =
    appText(text, 11f, fg, medium = true).apply {
        setPadding(dp(10), dp(4), dp(10), dp(4))
        background = roundedBg(bg, 50)
    }

fun Context.card(
    palette: Palette,
    radiusDp: Int = 28,
    paddingDp: Int = 20,
    color: Int? = null
): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    // All cards share one radius. Compact cards keep their smaller padding.
    val radius = UiTokens.Radius.card
    val padding = paddingDp.coerceIn(14, 18)
    setPadding(dp(padding), dp(padding), dp(padding), dp(padding))
    background = roundedBg(
        color ?: palette.surface,
        radius,
        withAlpha(palette.outlineVariant, 0x66)
    )
}

fun Context.sectionTitle(text: String, iconRes: Int, palette: Palette): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val icon = iconView(iconRes, 20, palette.primary)
        addView(icon)
        val label = appText(text, UiTokens.Type.sectionTitle, palette.textPrimary, medium = true)
        label.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(10) }
        addView(label)
    }

fun Context.statCell(value: String, label: String, palette: Palette): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        addView(appText(value, 18f, palette.textPrimary, medium = true))
        addView(appText(label, 11f, palette.textSecondary).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(5) }
        })
    }

fun Context.divider(palette: Palette): View =
    View(this).apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(1)
        ).apply {
            topMargin = dp(14)
            bottomMargin = dp(14)
        }
        setBackgroundColor(withAlpha(palette.outlineVariant, 0x80))
    }

fun Context.spacer(heightDp: Int): View =
    View(this).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(heightDp))
    }
