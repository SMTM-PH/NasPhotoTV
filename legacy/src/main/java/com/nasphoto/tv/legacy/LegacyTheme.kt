/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.legacy

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/** 对齐主端 Tokens、DarkPalette 的 960 × 540 设计画布。旧系统没有 Compose。 */
internal class LegacyTheme(private val activity: Activity) {
    private val metrics = activity.resources.displayMetrics
    private val scale = minOf(metrics.widthPixels / 960f, metrics.heightPixels / 540f)
    val stage = 0xff06131e.toInt()
    val panel = 0xff122a3a.toInt()
    val muted = 0xffa9b0be.toInt()
    val accent = 0xff31b6ed.toInt()
    val ink = 0xfff5f7fa.toInt()
    val xs = dp(8)
    val space = dp(12)
    val padding = dp(32)
    val height = dp(48)
    val fill = LinearLayout.LayoutParams.MATCH_PARENT
    val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
    fun dp(n: Int) = (n * scale).roundToInt().coerceAtLeast(1)

    fun label(text: String, size: Int = 16) = TextView(activity).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_PX, dp(size).toFloat())
        setTextColor(ink)
        gravity = Gravity.CENTER_VERTICAL
        setSingleLine(true)
        ellipsize = TextUtils.TruncateAt.END
    }

    fun row(vertical: Boolean = false) = LinearLayout(activity).apply {
        orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        setClipChildren(false)
        setClipToPadding(false)
        setGravity(Gravity.CENTER)
    }

    private fun box(color: Int, stroke: Int = 0) = GradientDrawable().apply {
        setCornerRadius(dp(10).toFloat())
        setColor(color)
        if (stroke != 0) setStroke(dp(3), stroke)
    }

    @Suppress("DEPRECATION")
    fun highlight(view: View, active: Boolean, selected: Boolean = false) {
        val color = if (selected || active) panel else stage
        view.scaleX = if (active) 1.05f else 1f
        view.scaleY = view.scaleX
        val x = view.paddingLeft
        val y = view.paddingTop
        view.setBackgroundDrawable(if (active) {
            LayerDrawable(arrayOf(box(0x8031b6ed.toInt()), box(color, Color.WHITE))).apply {
                val glow = dp(3)
                setLayerInset(1, glow, glow, glow, glow)
            }
        } else box(color))
        // 老版 View 更换背景时会套用 Drawable 的内边距，导致焦点环被图片遮住。
        view.setPadding(x, y, x, y)
    }

    fun button(text: String, selected: Boolean = false, click: () -> Unit) = label(text).apply {
        gravity = Gravity.CENTER
        isFocusable = true
        setTextColor(if (selected) accent else ink)
        highlight(this, false, selected)
        setOnFocusChangeListener { view, focused -> highlight(view, focused, selected) }
        setOnClickListener { click() }
    }
}
