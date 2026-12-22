package app.tally.scratch

import android.Manifest
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.Executors

/** Reads a ticket through the camera (or from a photo) and finds its game. */
class ScanActivity : ComponentActivity() {

    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val worker = Executors.newSingleThreadExecutor()
    private var games: List<Game> = emptyList()

    @Volatile private var busy = false
    @Volatile private var paused = false
    private var lastRun = 0L
    private var lastBest = 0
    private var sameCount = 0

    private lateinit var root: FrameLayout
    private lateinit var preview: PreviewView
    private lateinit var guide: GuideView
    private lateinit var hint: TextView
    private lateinit var card: LinearLayout

    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startCamera() else hint.text = "Tally needs the camera to scan. You can still pick a photo instead."
    }
    private val pickPhoto = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) readPhoto(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        games = Repo(this).cached()?.games.orEmpty()
        build()
        setContentView(root)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        else askCamera.launch(Manifest.permission.CAMERA)
        if (games.isEmpty()) hint.text = "Open Tally once with internet first so it has the list of games."
    }

    private fun build() {
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
        root.addView(preview, FrameLayout.LayoutParams(MATCH, MATCH))
        guide = GuideView(this)
        root.addView(guide, FrameLayout.LayoutParams(MATCH, MATCH))

        val top = hbox().apply { setPadding(dp(20), dp(20), dp(20), 0) }
        top.addView(iconButton(R.drawable.ic_close) { finish() })
        top.addView(View(this), lp(0, 1, 1f))
        top.addView(iconButton(R.drawable.ic_photo) {
            pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        })
        root.addView(top, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP))

        hint = text("Point at the ticket's name or its game number", 15f, Color.WHITE, MEDIUM).apply {
            gravity = Gravity.CENTER
            background = rounded(0xB3000000.toInt(), 18)
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        root.addView(hint, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(48) })

        card = vbox().apply {
            background = rounded(C.CARD, 26, C.LINE)
            setPadding(dp(20), dp(20), dp(20), dp(20))
            visibility = View.GONE
            isClickable = true
        }
        root.addView(card, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM).apply {
            leftMargin = dp(12); rightMargin = dp(12); bottomMargin = dp(16)
        })
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val p = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(worker) { analyze(it) }
            try {
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, p, analysis)
            } catch (e: Exception) {
                hint.text = "The camera couldn't start. You can still pick a photo."
            }
        }, ContextCompat.getMainExecutor(this))
    }

    @androidx.annotation.OptIn(ExperimentalGetImage::class)
    private fun analyze(proxy: ImageProxy) {
        val now = SystemClock.elapsedRealtime()
        val img = proxy.image
        if (busy || paused || img == null || now - lastRun < 450 || games.isEmpty()) { proxy.close(); return }
        busy = true; lastRun = now
        recognizer.process(InputImage.fromMediaImage(img, proxy.imageInfo.rotationDegrees))
            .addOnSuccessListener { t -> onText(t.text, fromPhoto = false) }
            .addOnCompleteListener { proxy.close(); busy = false }
    }

    private fun readPhoto(uri: Uri) {
        paused = true
        hint.text = "Reading the photo…"
        val img = try { InputImage.fromFilePath(this, uri) } catch (e: Exception) { null }
        if (img == null) { hint.text = "Couldn't open that photo."; paused = false; return }
        recognizer.process(img)
            .addOnSuccessListener { t -> onText(t.text, fromPhoto = true) }
            .addOnFailureListener { hint.text = "Couldn't read that photo."; paused = false }
    }

    private fun onText(text: String, fromPhoto: Boolean) {
        if (paused && !fromPhoto) return
        val found = Matcher.match(text, games)
        if (found.isEmpty()) {
            sameCount = 0
            if (fromPhoto) {
                hint.text = "Couldn't find a game in that photo. Try one that shows the game's name or number clearly."
                paused = false
            } else if (text.length > 20) hint.text = "Getting closer… hold the name steady"
            return
        }
        val (best, score) = found[0]
        if (best.num == lastBest) sameCount++ else { lastBest = best.num; sameCount = 1 }
        if (fromPhoto || score >= 1.2 || sameCount >= 2) showResult(found)
        else hint.text = "Hold steady…"
    }

    private fun showResult(found: List<Pair<Game, Double>>) {
        paused = true
        val g = found[0].first
        root.performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)
        guide.found = true
        hint.visibility = View.GONE
        card.removeAllViews()

        card.addView(text("FOUND THE GAME", 11f, C.MINT, BOLD).apply { letterSpacing = 0.2f })
        card.addView(text(g.name, 24f, C.TEXT, BOLD).apply { setPadding(0, dp(8), 0, 0) })
        card.addView(text("${Fmt.money(g.price)} ticket  ·  Game #${g.num}", 14f, C.DIM).apply { setPadding(0, dp(6), 0, 0) })

        val color = if (g.topGone) C.RED else C.MINT
        val status = when {
            g.topGone -> "All ${g.topTotal} top prizes are gone. Only smaller prizes are left in this game."
            else -> "${g.topLeft} of ${g.topTotal} top prizes (${g.top?.let { Fmt.prizeLabel(it) } ?: ""}) are still out there."
        }
        card.addView(text(status, 15f, color, MEDIUM).apply { setLineSpacing(0f, 1.2f); setPadding(0, dp(14), 0, 0) })
        val more = buildList {
            g.odds?.let { add("Any prize ${Fmt.oneIn(it)}") }
            g.returnNow?.let { add("Value ${Fmt.cents(it)} per \$1") }
            add("${Math.round(g.fracLeft * 100)}% of prizes left")
        }.joinToString("  ·  ")
        card.addView(text(more, 13f, C.DIM).apply { setPadding(0, dp(8), 0, 0) })
        card.addView(text(
            "This shows what's left in the game. It can't tell whether this ticket is a winner.",
            12f, C.FAINT
        ).apply { setLineSpacing(0f, 1.2f); setPadding(0, dp(10), 0, 0) })

        if (found.size > 1) {
            card.addView(text("Not it? Did you mean:", 13f, C.DIM).apply { setPadding(0, dp(14), 0, dp(2)) })
            found.drop(1).forEach { (alt, _) ->
                card.addView(text("${alt.name}  ·  ${Fmt.money(alt.price)}", 14f, C.TEXT).apply {
                    setPadding(0, dp(8), 0, dp(4))
                    pressable { showResult(listOf(alt to 1.0) + found.filter { it.first.num != alt.num }) }
                })
            }
        }

        val buttons = hbox().apply { setPadding(0, dp(18), 0, 0) }
        buttons.addView(text("Scan again", 15f, C.TEXT, MEDIUM).apply {
            gravity = Gravity.CENTER; background = rounded(C.CARD2, 16, C.LINE); setPadding(0, dp(14), 0, dp(14))
            pressable { hideResult() }
        }, lp(0, WRAP, 1f))
        buttons.addView(text("See details", 15f, C.BG, BOLD).apply {
            gravity = Gravity.CENTER; background = rounded(C.MINT, 16); setPadding(0, dp(14), 0, dp(14))
            pressable { setResult(RESULT_OK, Intent().putExtra("num", g.num)); finish() }
        }, lp(0, WRAP, 1f).apply { leftMargin = dp(10) })
        card.addView(buttons)

        if (card.visibility != View.VISIBLE) {
            card.visibility = View.VISIBLE
            card.translationY = dp(400).toFloat()
            card.animate().translationY(0f).setDuration(320).setInterpolator(DecelerateInterpolator(2f)).start()
        }
    }

    private fun hideResult() {
        card.animate().translationY(dp(400).toFloat()).setDuration(220).withEndAction {
            card.visibility = View.GONE
            guide.found = false
            hint.visibility = View.VISIBLE
            hint.text = "Point at the ticket's name or its game number"
            sameCount = 0; lastBest = 0
            paused = false
        }.start()
    }

    override fun onDestroy() {
        super.onDestroy()
        worker.shutdown()
        recognizer.close()
    }
}

/** Dims the edges and draws a framed window with a moving scan line. */
class GuideView(context: Context) : View(context) {
    var found = false
        set(v) { field = v; invalidate() }
    private var t = 0f
    private val shade = Paint().apply { color = 0x88000000.toInt() }
    private val corner = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = context.dp(4).toFloat(); strokeCap = Paint.Cap.ROUND; color = Color.WHITE
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG)
    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1800; repeatCount = ValueAnimator.INFINITE; repeatMode = ValueAnimator.REVERSE
        interpolator = LinearInterpolator()
        addUpdateListener { t = it.animatedValue as Float; invalidate() }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); anim.start() }
    override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val bw = w * 0.84f; val bh = bw * 0.62f
        val r = RectF((w - bw) / 2, h * 0.42f - bh / 2, (w + bw) / 2, h * 0.42f + bh / 2)
        val rad = context.dp(22).toFloat()
        val hole = Path().apply {
            fillType = Path.FillType.EVEN_ODD
            addRect(0f, 0f, w, h, Path.Direction.CW)
            addRoundRect(r, rad, rad, Path.Direction.CW)
        }
        canvas.drawPath(hole, shade)
        corner.color = if (found) C.MINT else Color.WHITE
        val c = context.dp(28).toFloat()
        fun arm(x: Float, y: Float, dx: Float, dy: Float) {
            canvas.drawLine(x, y + dy * rad, x, y + dy * (rad + c), corner)
            canvas.drawLine(x + dx * rad, y, x + dx * (rad + c), y, corner)
            canvas.drawArc(
                RectF(
                    if (dx > 0) x else x - 2 * rad, if (dy > 0) y else y - 2 * rad,
                    if (dx > 0) x + 2 * rad else x, if (dy > 0) y + 2 * rad else y
                ),
                when { dx > 0 && dy > 0 -> 180f; dx < 0 && dy > 0 -> 270f; dx < 0 && dy < 0 -> 0f; else -> 90f }, 90f, false, corner
            )
        }
        arm(r.left, r.top, 1f, 1f); arm(r.right, r.top, -1f, 1f)
        arm(r.right, r.bottom, -1f, -1f); arm(r.left, r.bottom, 1f, -1f)
        if (!found) {
            val y = r.top + rad + (r.height() - 2 * rad) * t
            line.shader = LinearGradient(r.left, y, r.right, y,
                intArrayOf(Color.TRANSPARENT, C.MINT, Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
            line.strokeWidth = context.dp(2).toFloat()
            canvas.drawLine(r.left + rad, y, r.right - rad, y, line)
        }
    }
}
