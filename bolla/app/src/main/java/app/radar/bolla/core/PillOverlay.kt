package app.radar.bolla.core

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.radar.bolla.data.Rule
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * La pillola in alto: si allarga, resta qualche secondo e si richiude.
 * Usa View e non Compose perché fuori da un'Activity Compose vuole un lifecycle costruito a mano.
 */
class PillOverlay(private val c: Context) {
    private val wm = c.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val autoHide = Runnable { hide() }
    private lateinit var card: FrameLayout
    private var anim: ValueAnimator? = null
    private var opened = 0f // 0 = pillola chiusa, 1 = aperta

    var window: FrameLayout? = null // null quando non è a schermo
        private set

    private fun dp(v: Number) = (v.toFloat() * c.resources.displayMetrics.density).roundToInt()
    private val fullWidth get() = min(c.resources.displayMetrics.widthPixels - dp(20), dp(420))

    /** false se non può apparire: manca il permesso, oppure schermo spento o bloccato. */
    fun show(e: AlertEvent, rule: Rule): Boolean {
        if (!Settings.canDrawOverlays(c)) return false
        if (!c.getSystemService(PowerManager::class.java).isInteractive) return false
        if (c.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return false
        if (window == null && !attach()) return false
        (card.background as GradientDrawable).setColor(rule.color)
        card.removeAllViews()
        card.addView(content(e), FrameLayout.LayoutParams(fullWidth, -1, Gravity.CENTER))
        setTouch(e.open)
        animateTo(1f)
        handler.removeCallbacks(autoHide)
        handler.postDelayed(autoHide, rule.seconds * 1000L)
        return true
    }

    fun hide() {
        handler.removeCallbacks(autoHide)
        if (window != null) animateTo(0f)
    }

    private fun detach() {
        window?.let(wm::removeView)
        window = null
        opened = 0f
    }

    private fun attach(): Boolean {
        card = FrameLayout(c).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(36).toFloat()
                setStroke(dp(1), 0x33FFFFFF) // si stacca anche su sfondo nero
            }
            clipToOutline = true
        }
        val root = FrameLayout(c)
        root.addView(card, FrameLayout.LayoutParams(dp(110), dp(30), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        val lp = WindowManager.LayoutParams(
            fullWidth + dp(16), dp(80),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        )
        lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        lp.y = statusBarHeight() + dp(4) // sotto la barra di stato: il sistema le resta sempre sopra
        lp.title = "Bolla"
        try {
            wm.addView(root, lp)
        } catch (ex: RuntimeException) { // permesso revocato fra il controllo e qui
            Log.e(TAG, "pillola non mostrata", ex)
            return false
        }
        window = root
        apply(0f)
        return true
    }

    @SuppressLint("DiscouragedApi", "InternalInsetResource")
    private fun statusBarHeight(): Int {
        val id = c.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) c.resources.getDimensionPixelSize(id) else dp(24)
    }

    private fun apply(v: Float) {
        opened = v
        card.layoutParams = card.layoutParams.apply {
            width = (dp(110) + (fullWidth - dp(110)) * v).roundToInt()
            height = (dp(30) + dp(42) * v).roundToInt()
        }
        card.alpha = (0.2f + v * 3f).coerceIn(0f, 1f)
        card.getChildAt(0)?.alpha = ((v - 0.55f) / 0.4f).coerceIn(0f, 1f)
    }

    private fun animateTo(target: Float) {
        anim?.cancel()
        anim = ValueAnimator.ofFloat(opened, target).apply {
            duration = if (target == 1f) 430 else 260
            interpolator = if (target == 1f) OvershootInterpolator(1.1f) else AccelerateInterpolator()
            addUpdateListener { apply(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(a: Animator) { cancelled = true }
                override fun onAnimationEnd(a: Animator) { if (!cancelled && target == 0f) detach() }
            })
            start()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setTouch(open: PendingIntent?) {
        card.setOnClickListener {
            open?.let(::launch)
            hide()
        }
        var y0 = 0f
        card.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> y0 = e.rawY
                // Scorrendo in su si chiude; un tocco apre.
                MotionEvent.ACTION_UP -> if (e.rawY - y0 < -dp(12)) hide() else v.performClick()
            }
            true
        }
    }

    private fun launch(open: PendingIntent) {
        val options = if (Build.VERSION.SDK_INT >= 34) {
            ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED,
            ).toBundle()
        } else null
        try {
            open.send(c, 0, null, null, null, null, options)
        } catch (ex: PendingIntent.CanceledException) {
            Log.w(TAG, "destinazione non più apribile", ex)
        }
    }

    private fun content(e: AlertEvent) = LinearLayout(c).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), 0, dp(8), 0)
        addView(ImageView(c).apply { setImageBitmap(avatar(e)) }, LinearLayout.LayoutParams(dp(48), dp(48)))
        addView(
            LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, dp(4), 0)
                addView(line(e.title, 16f, Color.WHITE).apply { typeface = Typeface.create("sans-serif-medium", 0) })
                if (e.text.isNotEmpty()) addView(line(e.text, 14f, 0xFFD5DBE1.toInt()))
            },
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        addView(
            TextView(c).apply {
                text = "✕"
                textSize = 16f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                contentDescription = "Chiudi"
                setOnClickListener { hide() }
            },
            LinearLayout.LayoutParams(dp(48), dp(48)),
        )
    }

    private fun line(s: String, sp: Float, color: Int) = TextView(c).apply {
        text = s
        textSize = sp
        setTextColor(color)
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        setPadding(0, dp(2), 0, dp(2))
    }

    /** Immagine arrivata con l'evento, oppure l'iniziale. */
    private fun avatar(e: AlertEvent): Bitmap {
        val s = dp(48)
        val r = s / 2f
        val out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val image = try {
            e.icon?.loadDrawable(c)
        } catch (ex: RuntimeException) {
            Log.w(TAG, "immagine non leggibile", ex)
            null
        }
        if (image != null) {
            val square = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
            image.setBounds(0, 0, s, s)
            image.draw(Canvas(square))
            paint.shader = BitmapShader(square, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            canvas.drawCircle(r, r, r, paint)
            return out
        }
        paint.color = 0xFF3DDC84.toInt()
        canvas.drawCircle(r, r, r, paint)
        paint.color = 0xFF08130D.toInt()
        paint.textSize = s * 0.48f
        paint.textAlign = Paint.Align.CENTER
        val initial = if (e.title.isEmpty()) "•" else String(Character.toChars(e.title.codePointAt(0))).uppercase()
        canvas.drawText(initial, r, r - (paint.ascent() + paint.descent()) / 2, paint)
        return out
    }

    private companion object {
        const val TAG = "Bolla"
    }
}
