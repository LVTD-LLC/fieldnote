package dev.fieldnote

import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.view.View
import kotlin.math.*

val paper = Color.rgb(248,246,238)
val ink = Color.rgb(28,47,41)
val forest = Color.rgb(35,75,61)
val mute = Color.rgb(91,105,93)
val rule = Color.rgb(212,216,202)
val lime = Color.rgb(220,234,165)
fun Context.dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
fun shape(color: Int, radius: Int, stroke: Int? = null, context: Context) = GradientDrawable().apply {
    setColor(color); cornerRadius = context.dp(radius).toFloat()
    stroke?.let { setStroke(context.dp(1), it) }
}

class Symbol(context: Context, val kind: String, val tint: Int) : View(context) {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(canvas: Canvas) {
        val size = min(width,height).toFloat()
        canvas.save(); canvas.translate((width-size)/2,(height-size)/2); canvas.scale(size/24,size/24)
        pen.color = tint; pen.strokeWidth = 1.7f; pen.strokeCap = Paint.Cap.ROUND
        pen.style = Paint.Style.STROKE
        when(kind) {
            "mic" -> {
                canvas.drawRoundRect(9f,3f,15f,14f,3f,3f,pen)
                canvas.drawArc(5f,4f,19f,18f,0f,180f,false,pen)
                canvas.drawLine(12f,18f,12f,21f,pen); canvas.drawLine(9f,21f,15f,21f,pen)
            }
            "stop" -> { pen.style=Paint.Style.FILL; canvas.drawRoundRect(6f,6f,18f,18f,2f,2f,pen) }
            "library" -> {
                canvas.drawRoundRect(4f,4f,19f,20f,2f,2f,pen)
                canvas.drawLine(8f,4f,8f,20f,pen); canvas.drawLine(11f,9f,16f,9f,pen)
            }
            "search" -> { canvas.drawCircle(10f,10f,6f,pen); canvas.drawLine(14.4f,14.4f,20f,20f,pen) }
            "more" -> { pen.style=Paint.Style.FILL; for (x in listOf(5f,12f,19f)) canvas.drawCircle(x,12f,1.65f,pen) }
            "arrow" -> { canvas.drawLine(5f,12f,19f,12f,pen); canvas.drawLine(13f,6f,19f,12f,pen); canvas.drawLine(13f,18f,19f,12f,pen) }
            "back" -> { canvas.drawLine(5f,12f,19f,12f,pen); canvas.drawLine(5f,12f,11f,6f,pen); canvas.drawLine(5f,12f,11f,18f,pen) }
            else -> for ((i,n) in listOf(3,7,10,5,2).withIndex()) canvas.drawLine(3f+i*4.5f,12f-n,3f+i*4.5f,12f+n,pen)
        }
        canvas.restore()
    }
}

// A fixed engraved waveform becomes a scrolling microphone-level history during capture.
class Wave(context: Context, private val live: Boolean) : View(context) {
    private val history = FloatArray(82)
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap=Paint.Cap.ROUND }
    fun sample(peak: Float) {
        history.copyInto(history, 0, 1)
        history[history.lastIndex] = sqrt(peak.coerceIn(0f,1f))
        invalidate()
    }
    override fun onDraw(canvas: Canvas) {
        val step = width / history.size.toFloat()
        val middle = height / 2f
        pen.strokeWidth = (step * .42f).coerceAtLeast(1f)
        for (i in history.indices) {
            val t = i.toDouble()/history.lastIndex
            val envelope = .10 + .72*exp(-((t-.27)/.16).pow(2)) + .50*exp(-((t-.74)/.15).pow(2))
            val amplitude = if (live) history[i] else (envelope*(.18+.82*abs(sin(i*1.77)*cos(i*.49)))).toFloat()
            pen.color = if (live) lime else Color.rgb(171,197,151)
            val h = max(1f,amplitude*middle*.94f)
            canvas.drawLine((i+.5f)*step,middle-h,(i+.5f)*step,middle+h,pen)
        }
    }
}
