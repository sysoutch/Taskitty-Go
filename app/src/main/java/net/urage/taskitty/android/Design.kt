package net.urage.taskitty.android

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils

/**
 * Size, radius and spacing steps every screen draws from (dp, or sp for text).
 * They follow the same scale as the desktop app's base/_tokens.scss so both
 * clients read as one product.
 */
object Tokens {
    /** Corner radii: chips and thumbnails, controls, cards and sheets. */
    const val RADIUS_SM = 10
    const val RADIUS_MD = 14
    const val RADIUS_LG = 20

    /** Smallest comfortable touch target (Material guidance). */
    const val TOUCH_MIN = 48
    const val FIELD_MIN = 52

    /** Nothing in the app is set smaller than this; 10-11sp labels were hard to read. */
    const val TEXT_MIN_SP = 12
    const val TEXT_BODY_SP = 14
    const val TEXT_FIELD_SP = 16

    const val STROKE = 1
    /** A focused field doubles its outline so the active one is obvious. */
    const val STROKE_FOCUS = 2

    /** Resting lift of cards and primary buttons. */
    const val ELEVATION_CARD = 2
    const val ELEVATION_BUTTON = 3

    /** Ripple tint for a press on any surface: 13% black. */
    const val PRESSED_OVERLAY = 0x22000000

    /** Quicksand weights the UI uses (the bundled file carries 300-700). */
    const val WEIGHT_REGULAR = 500
    const val WEIGHT_BOLD = 700
}

/** Exact Taskitty light-family tokens from desktop base/_foundation.scss. */
data class Palette(val id: String, val label: String, val shell: Int, val rail: Int, val panel: Int, val list: Int, val line: Int, val accent: Int, val strong: Int) {
    val text = Color.rgb(45, 38, 9)
    val soft = Color.rgb(93, 84, 38)
    val white = Color.WHITE
    /** Errors and destructive actions. */
    val danger = Color.rgb(155, 36, 59)
    /** "Completed" badge: text and its pale fill. */
    val success = Color.rgb(37, 107, 50)
    val successWash = Color.rgb(230, 244, 230)
    /** Dark or white text, whichever has the stronger contrast on the given fill (dark on orange, white on blue). */
    fun readableOn(fill: Int) = if (ColorUtils.calculateContrast(text, fill) >= ColorUtils.calculateContrast(white, fill)) text else white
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
    /** Quicksand, the brand face the desktop app and website use; null only if the resource cannot load. */
    private val brandFont: Typeface? = runCatching { ResourcesCompat.getFont(ctx, R.font.quicksand_family) }.getOrNull()

    /** The brand face at the regular or bold weight, falling back to the system sans. */
    fun typeface(bold: Boolean): Typeface {
        val base = brandFont ?: return Typeface.create(if (bold) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
        // Exact weights need API 28; older devices pick the family's nearest style.
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Typeface.create(base, if (bold) Tokens.WEIGHT_BOLD else Tokens.WEIGHT_REGULAR, false)
        else Typeface.create(base, if (bold) Typeface.BOLD else Typeface.NORMAL)
    }

    fun text(value: String, size: Int = Tokens.TEXT_BODY_SP, bold: Boolean = false, color: Int = p.text) = TextView(ctx).apply {
        text = value; textSize = maxOf(size, Tokens.TEXT_MIN_SP).toFloat(); setTextColor(color)
        typeface = typeface(bold)
        setLineSpacing(dp(2).toFloat(), 1f)
    }
    /** [danger] marks a destructive action (delete): red label and outline, never a filled button. */
    fun button(label: String, primary: Boolean = false, icon: String? = null, danger: Boolean = false, action: () -> Unit): LinearLayout = row().apply {
        minimumHeight = dp(Tokens.TOUCH_MIN); gravity = Gravity.CENTER; setPadding(dp(16), dp(10), dp(16), dp(10))
        val bg = if (primary) p.accent else p.white
        // Text follows the fill: white on the blue accent, dark on orange and white.
        val fg = if (danger) p.danger else p.readableOn(bg)
        background = RippleDrawable(ColorStateList.valueOf(Tokens.PRESSED_OVERLAY), shape(bg, Tokens.RADIUS_MD, if (primary) null else if (danger) p.danger else p.line), null)
        // The main action on a screen sits a little above the rest.
        if (primary) elevation = dp(Tokens.ELEVATION_BUTTON).toFloat()
        if (icon != null) addView(IconView(ctx, icon, fg), LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(8) })
        addView(text(label, Tokens.TEXT_BODY_SP, true, fg)); isClickable = true; isFocusable = true; contentDescription = label
        setOnClickListener { action() }
    }
    fun iconButton(icon: String, description: String, action: () -> Unit) = FrameLayout(ctx).apply {
        minimumWidth = dp(Tokens.TOUCH_MIN); minimumHeight = dp(Tokens.TOUCH_MIN); contentDescription = description
        background = RippleDrawable(ColorStateList.valueOf(Tokens.PRESSED_OVERLAY), shape(p.rail, 16), null)
        addView(IconView(ctx, icon, p.text), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
        isClickable = true; isFocusable = true; setOnClickListener { action() }
    }
    /** Field background: a thin outline at rest, a thicker accent-coloured one while typing. */
    private fun fieldBackground() = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
            setColor(p.white); cornerRadius = dp(Tokens.RADIUS_MD).toFloat(); setStroke(dp(Tokens.STROKE_FOCUS), p.strong)
        })
        addState(intArrayOf(), shape(p.white, Tokens.RADIUS_MD, p.line))
    }
    fun input(hintText: String, value: String = "", multiline: Boolean = false) = EditText(ctx).apply {
        hint = hintText; setText(value); textSize = Tokens.TEXT_FIELD_SP.toFloat(); setTextColor(p.text); setHintTextColor(p.soft)
        typeface = typeface(false)
        background = fieldBackground(); setPadding(dp(14), dp(12), dp(14), dp(12)); minimumHeight = dp(Tokens.FIELD_MIN)
        inputType = android.text.InputType.TYPE_CLASS_TEXT or if(multiline) android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES else android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        if (multiline) { minLines = 3; gravity = Gravity.TOP } else setSingleLine(true)
    }
    fun card() = column().apply {
        background = shape(p.white, Tokens.RADIUS_LG, p.line); setPadding(dp(18), dp(18), dp(18), dp(18))
        elevation = dp(Tokens.ELEVATION_CARD).toFloat()
    }
    /** Name of a field or group inside a sheet or screen. Sentence case: all-caps labels shout and read slower. */
    fun label(value: String) = text(value, 13, true, p.soft)
    /** Hairline between the bands of a sheet (head, body, foot). */
    fun divider() = View(ctx).apply { setBackgroundColor(p.line); layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(Tokens.STROKE)); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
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
