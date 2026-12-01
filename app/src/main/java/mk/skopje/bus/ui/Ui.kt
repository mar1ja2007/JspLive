package mk.skopje.bus.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import mk.skopje.bus.core.Schedule
import java.time.LocalTime

object C {
    const val PRIMARY = 0xFFC62828.toInt()   // ЈСП црвена
    const val PRIMARY_DARK = 0xFF8E0000.toInt()
    const val BG = 0xFFF4F4F6.toInt()
    const val CARD = 0xFFFFFFFF.toInt()
    const val TEXT = 0xFF1C1C1E.toInt()
    const val SUB = 0xFF6B6B70.toInt()
    const val LINE = 0xFFE3E3E8.toInt()
    const val GREEN = 0xFF1B7F3B.toInt()
    const val CHIP = 0xFFF0E1E1.toInt()
}

fun Context.dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()

fun round(color: Int, radius: Float, strokeColor: Int? = null, strokePx: Int = 0) = GradientDrawable().apply {
    setColor(color); cornerRadius = radius
    if (strokeColor != null) setStroke(strokePx, strokeColor)
}

fun Context.text(s: CharSequence, sp: Float = 16f, bold: Boolean = false, color: Int = C.TEXT): TextView =
    TextView(this).apply {
        text = s; textSize = sp; setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

fun Context.vbox(padDp: Int = 0) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL; val p = dp(padDp); setPadding(p, p, p, p)
}

fun Context.hbox(padDp: Int = 0) = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
    val p = dp(padDp); setPadding(p, p, p, p)
}

fun Context.card(): LinearLayout = vbox(14).apply { background = round(C.CARD, dp(16).toFloat()); elevation = dp(1).toFloat() }

fun Context.pill(label: String, filled: Boolean = true, onClick: (View) -> Unit): TextView =
    text(label, 15f, true, if (filled) Color.WHITE else C.PRIMARY).apply {
        gravity = Gravity.CENTER
        setPadding(dp(16), dp(11), dp(16), dp(11))
        background = if (filled) round(C.PRIMARY, dp(24).toFloat()) else round(C.CARD, dp(24).toFloat(), C.PRIMARY, dp(1))
        isClickable = true; isFocusable = true
        setOnClickListener(onClick)
    }

fun Context.lineBadge(name: String, color: String, sp: Float = 18f): TextView =
    text(name, sp, true, Color.WHITE).apply {
        gravity = Gravity.CENTER
        minWidth = dp(44)
        setPadding(dp(8), dp(5), dp(8), dp(5))
        val c = runCatching { if (color.length == 6) Color.parseColor("#$color") else C.PRIMARY }.getOrDefault(C.PRIMARY)
        // премногу светли бои → црвена
        val bg = if (Color.red(c) + Color.green(c) + Color.blue(c) > 600) C.PRIMARY else c
        background = round(bg, dp(8).toFloat())
    }

fun LinearLayout.add(v: View, w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
                     top: Int = 0, weight: Float = 0f): View {
    val lp = LinearLayout.LayoutParams(w, h, weight)
    lp.topMargin = top
    addView(v, lp)
    return v
}

fun nowSec(): Int = LocalTime.now().toSecondOfDay()

fun hhmm(sec: Int) = Schedule.hhmm(sec)

/** „за 5 мин“ / „сега“ */
fun inMinutes(sec: Int, now: Int = nowSec()): String {
    val m = (sec - now) / 60
    return when {
        m <= 0 -> "сега"
        m < 60 -> "за $m мин"
        else -> "за ${m / 60} ч ${m % 60} мин"
    }
}
