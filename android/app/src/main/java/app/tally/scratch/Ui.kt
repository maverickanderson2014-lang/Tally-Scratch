package app.tally.scratch

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

object C {
    val BG = Color.BLACK
    val CARD = Color.rgb(14, 14, 16)
    val CARD2 = Color.rgb(22, 22, 26)
    val LINE = Color.rgb(32, 32, 38)
    val TEXT = Color.WHITE
    val DIM = Color.rgb(140, 140, 150)
    val FAINT = Color.rgb(84, 84, 94)
    val MINT = Color.rgb(124, 243, 176)
    val RED = Color.rgb(255, 107, 107)
    val GOLD = Color.rgb(245, 200, 107)
}

val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
val BOLD: Typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
val REGULAR: Typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)

fun Context.dp(v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()
fun Context.dp(v: Int): Int = dp(v.toFloat())

fun Context.text(s: CharSequence, size: Float, color: Int = C.TEXT, face: Typeface = REGULAR): TextView =
    TextView(this).apply {
        text = s; textSize = size; setTextColor(color); typeface = face
        includeFontPadding = false
    }

fun Context.rounded(color: Int, radiusDp: Int, stroke: Int? = null): GradientDrawable =
    GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radiusDp).toFloat()
        stroke?.let { setStroke(dp(1), it) }
    }

fun Context.vbox(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
fun Context.hbox(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, weight: Float = 0f) =
    LinearLayout.LayoutParams(w, h, weight)

const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT

/** Makes a view shrink a little while pressed, then run [action]. */
fun View.pressable(action: () -> Unit) {
    isClickable = true
    setOnTouchListener { v, e ->
        when (e.action) {
            MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90).start()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f).setDuration(160).start()
        }
        false
    }
    setOnClickListener { action() }
}

/** A round icon button. */
fun Context.iconButton(icon: Int, action: () -> Unit): ImageView = ImageView(this).apply {
    setImageResource(icon)
    background = rounded(C.CARD2, 22)
    val p = dp(11); setPadding(p, p, p, p)
    layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
    pressable(action)
}

/** A thin rounded bar showing how much of something is left. */
class BarView(context: Context) : View(context) {
    var fraction = 0f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    var color = C.MINT
    private var shown = 0f
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.LINE }
    private val fg = Paint(Paint.ANTI_ALIAS_FLAG)

    fun animateIn(delay: Long = 0) {
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 700; startDelay = delay; interpolator = DecelerateInterpolator(2f)
            addUpdateListener { shown = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val r = height / 2f
        canvas.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), r, r, bg)
        val w = width * fraction * shown
        if (w > 0) {
            fg.color = color
            canvas.drawRoundRect(RectF(0f, 0f, maxOf(w, height.toFloat()), height.toFloat()), r, r, fg)
        }
    }
}

/** Loads ticket pictures from the Texas Lottery site, keeping recent ones in memory. */
object Images {
    private val pool = Executors.newFixedThreadPool(4)
    private val main = Handler(Looper.getMainLooper())
    private val failed = mutableSetOf<String>()

    private object Sized : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun load(url: String, into: ImageView, maxSide: Int) {
        into.tag = url
        Sized.get(url)?.let { into.setImageBitmap(it); return }
        if (url in failed) return
        pool.execute {
            val bmp = try {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 10000; c.readTimeout = 20000
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) Tally/1.0")
                val bytes = c.inputStream.use { it.readBytes() }
                c.disconnect()
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
                var s = 1
                while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= maxSide) s *= 2
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s })
            } catch (_: Exception) { null }
            main.post {
                if (bmp == null) { failed += url; return@post }
                Sized.put(url, bmp)
                if (into.tag == url) {
                    into.alpha = 0f; into.setImageBitmap(bmp); into.animate().alpha(1f).setDuration(250).start()
                }
            }
        }
    }
}
