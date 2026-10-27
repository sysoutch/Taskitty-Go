package net.urage.taskitty.android

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.*

/** Exact Taskitty light-family tokens from desktop base/_foundation.scss. */
data class Palette(val id: String, val label: String, val shell: Int, val rail: Int, val panel: Int, val list: Int, val line: Int, val accent: Int, val strong: Int) {
    val text = Color.rgb(45, 38, 9)
    val soft = Color.rgb(93, 84, 38)
    val white = Color.WHITE
    companion object {
        private fun c(s: String) = Color.parseColor(s)
        val all = listOf(
            Palette("yellow", "Yellow", c("#f7e94d"), c("#fdf8dc"), c("#fdf7d8"), c("#fcf4c0"), c("#e5d67c"), c("#f97316"), c("#9e4200")),
            Palette("orange", "Orange", c("#f6a13c"), c("#fdf3e0"), c("#fdf6e8"), c("#fcf0d2"), c("#eec98a"), c("#1678f9"), c("#0759bb")),
            Palette("blue", "Blue", c("#4dcff7"), c("#dcfbfd"), c("#ecfafd"), c("#d2f3fc"), c("#7cd5e5"), c("#f97316"), c("#9e4200"))
        )
        fun get(id: String) = all.firstOrNull { it.id == id } ?: all.first()
    }
}

class Design(val ctx: Context, val p: Palette) {
    fun dp(v: Int) = (ctx.resources.displayMetrics.density * v).toInt()
    fun shape(color: Int, radius: Int = 18, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat(); stroke?.let { setStroke(dp(1), it) }
    }
    fun column() = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    fun row() = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    fun text(value: String, size: Int = 14, bold: Boolean = false, color: Int = p.text) = TextView(ctx).apply {
        text = value; textSize = size.toFloat(); setTextColor(color)
        typeface = Typeface.create(if (bold) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
        setLineSpacing(dp(2).toFloat(), 1f)
    }
    fun button(label: String, primary: Boolean = false, icon: String? = null, action: () -> Unit): LinearLayout = row().apply {
        minimumHeight = dp(48); gravity = Gravity.CENTER; setPadding(dp(16), dp(10), dp(16), dp(10))
        val bg = if (primary) p.accent else p.white
        val fg = if (primary && p.id == "orange") p.white else p.text
        background = RippleDrawable(ColorStateList.valueOf(0x22000000), shape(bg, 14, if (primary) null else p.line), null)
        if (icon != null) addView(IconView(ctx, icon, fg), LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(8) })
        addView(text(label, 14, true, fg)); isClickable = true; isFocusable = true; contentDescription = label
        setOnClickListener { action() }
    }
    fun iconButton(icon: String, description: String, action: () -> Unit) = FrameLayout(ctx).apply {
        minimumWidth = dp(48); minimumHeight = dp(48); contentDescription = description
        background = RippleDrawable(ColorStateList.valueOf(0x22000000), shape(p.rail, 16), null)
        addView(IconView(ctx, icon, p.text), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
        isClickable = true; isFocusable = true; setOnClickListener { action() }
    }
    fun input(hintText: String, value: String = "", multiline: Boolean = false) = EditText(ctx).apply {
        hint = hintText; setText(value); textSize = 16f; setTextColor(p.text); setHintTextColor(p.soft)
        background = shape(p.white, 14, p.line); setPadding(dp(14), dp(12), dp(14), dp(12)); minimumHeight = dp(52)
        inputType = android.text.InputType.TYPE_CLASS_TEXT or if(multiline) android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES else android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        if (multiline) { minLines = 3; gravity = Gravity.TOP } else setSingleLine(true)
    }
    fun card() = column().apply { background = shape(p.white, 20, p.line); setPadding(dp(18), dp(18), dp(18), dp(18)) }
    fun gap(height: Int = 12) = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(1, dp(height)); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
}

/** Small vector icons drawn at any density; no emoji glyph or icon-font dependency. */
class IconView(context: Context, private val kind: String, private val color: Int) : View(context) {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.7f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas); canvas.save(); canvas.scale(width / 24f, height / 24f); pen.color = color
        fun line(x: Float, y: Float, a: Float, b: Float) = canvas.drawLine(x,y,a,b,pen)
        fun box(x: Float,y: Float,a: Float,b: Float) = canvas.drawRoundRect(x,y,a,b,2f,2f,pen)
        when(kind) {
            "boards" -> { box(3f,4f,10f,20f); box(14f,4f,21f,13f) }
            "plus" -> { line(12f,5f,12f,19f); line(5f,12f,19f,12f) }
            "search" -> { canvas.drawCircle(10f,10f,6f,pen); line(15f,15f,21f,21f) }
            "check" -> { line(5f,12f,10f,17f); line(10f,17f,20f,7f) }
            "sync" -> { canvas.drawArc(4f,4f,20f,20f,40f,270f,false,pen); line(17f,3f,19f,7f); line(19f,7f,15f,8f) }
            "settings" -> { canvas.drawCircle(12f,12f,4f,pen); for(i in 0..7) { canvas.save(); canvas.rotate(i*45f,12f,12f); line(12f,2f,12f,5f); canvas.restore() } }
            "today" -> { box(3f,5f,21f,21f); line(3f,10f,21f,10f); line(8f,2f,8f,7f); line(16f,2f,16f,7f) }
            "down" -> { line(6f,9f,12f,15f); line(12f,15f,18f,9f) }
            "arrow" -> { line(4f,12f,20f,12f); line(14f,6f,20f,12f); line(14f,18f,20f,12f) }
            "sparkles" -> { line(12f,3f,12f,8f); line(12f,16f,12f,21f); line(3f,12f,8f,12f); line(16f,12f,21f,12f); line(7f,7f,9f,9f); line(15f,15f,17f,17f); line(17f,7f,15f,9f); line(9f,15f,7f,17f) }
            "close" -> { line(6f,6f,18f,18f); line(18f,6f,6f,18f) }
            "desktop" -> { box(2f,3f,22f,17f); line(12f,17f,12f,21f); line(7f,21f,17f,21f) }
            "folder" -> { box(3f,6f,21f,19f); line(3f,6f,3f,4.5f); line(3f,4.5f,8f,4.5f); line(8f,4.5f,10f,6f) }
            "inbox" -> { box(3f,4f,21f,20f); line(3f,14f,8f,14f); line(8f,14f,10f,17f); line(10f,17f,14f,17f); line(14f,17f,16f,14f); line(16f,14f,21f,14f) }
            "image" -> { box(3f,4f,21f,20f); canvas.drawCircle(8f,9f,1.7f,pen); line(5f,18f,10f,13f); line(10f,13f,13f,16f); line(13f,16f,16f,12f); line(16f,12f,20f,17f) }
            "file" -> { line(6f,3f,14f,3f); line(14f,3f,19f,8f); line(19f,8f,19f,21f); line(19f,21f,6f,21f); line(6f,21f,6f,3f); line(14f,3f,14f,8f); line(14f,8f,19f,8f); line(9f,13f,16f,13f); line(9f,17f,16f,17f) }
            "download" -> { line(12f,4f,12f,15f); line(7f,10f,12f,15f); line(17f,10f,12f,15f); line(5f,20f,19f,20f) }
            "trash" -> { box(6f,7f,18f,21f); line(4f,7f,20f,7f); line(9f,4f,15f,4f); line(10f,10f,10f,18f); line(14f,10f,14f,18f) }
            else -> { canvas.drawCircle(12f,12f,9f,pen); line(12f,7f,12f,12f); line(12f,12f,16f,14f) }
        }
        canvas.restore()
    }
}
