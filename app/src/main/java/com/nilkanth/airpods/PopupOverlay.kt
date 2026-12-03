package com.nilkanth.airpods

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView

/**
 * iPhone-style floating bottom card drawn over other apps when the AirPods case opens.
 */
object PopupOverlay {
    private var rootView: View? = null
    private var isDarkTheme: Boolean = true
    private val handler = Handler(Looper.getMainLooper())
    private val autoDismissRunnable = Runnable { dismissInternal() }

    private var appContext: Context? = null

    fun show(context: Context, r: PodsReading) {
        val app = context.applicationContext
        if (!Settings.canDrawOverlays(app)) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { showOnMain(app, r) }
        } else {
            showOnMain(app, r)
        }
    }

    fun dismiss(context: Context) {
        appContext = context.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { dismissInternal() }
        } else {
            dismissInternal()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showOnMain(app: Context, r: PodsReading) {
        appContext = app
        handler.removeCallbacks(autoDismissRunnable)

        val existing = rootView
        if (existing != null && existing.isAttachedToWindow) {
            bindReading(existing, r, isDarkTheme)
            handler.postDelayed(autoDismissRunnable, AUTO_DISMISS_MS)
            return
        }

        val density = app.resources.displayMetrics.density
        fun dp(v: Int): Float = v * density

        val nightMode = app.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        isDarkTheme = nightMode == Configuration.UI_MODE_NIGHT_YES

        val view = LayoutInflater.from(app).inflate(R.layout.popup_airpods, null)

        val bg = GradientDrawable().apply {
            cornerRadius = dp(28)
            if (isDarkTheme) {
                setColor(Color.argb(248, 28, 28, 30))
                setStroke(dp(1).toInt().coerceAtLeast(1), Color.argb(180, 56, 56, 58))
            } else {
                setColor(Color.argb(250, 252, 252, 254))
                setStroke(dp(1).toInt().coerceAtLeast(1), Color.argb(120, 210, 210, 215))
            }
        }
        view.background = bg
        view.elevation = dp(18)

        val dotBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.rgb(52, 199, 89))
        }
        view.findViewById<View>(R.id.popupStatusDot).background = dotBg

        val closeBtn = view.findViewById<ImageButton>(R.id.popupClose)
        closeBtn.setOnClickListener { dismissInternal() }

        // Swipe down to dismiss gesture
        var startY = 0f
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startY = event.rawY
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = (event.rawY - startY).coerceAtLeast(0f)
                    if (dy > 8f) {
                        v.translationY = dy
                        v.alpha = (1f - dy / dp(160)).coerceIn(0.25f, 1f)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dy = event.rawY - startY
                    if (dy > dp(56)) {
                        dismissInternal()
                    } else {
                        v.animate()
                            .translationY(0f)
                            .alpha(1f)
                            .setDuration(180)
                            .start()
                    }
                    true
                }
                else -> false
            }
        }

        bindReading(view, r, isDarkTheme)

        val width = (app.resources.displayMetrics.widthPixels - dp(24).toInt())
            .coerceAtMost(dp(420).toInt())
        val lp = WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(28).toInt()
        }

        view.translationY = dp(120)
        view.alpha = 0f

        try {
            val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            wm.addView(view, lp)
            rootView = view
            view.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(320L)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .start()
            handler.postDelayed(autoDismissRunnable, AUTO_DISMISS_MS)
        } catch (_: Exception) {
            rootView = null
        }
    }

    private fun bindReading(view: View, r: PodsReading, dark: Boolean) {
        val primaryText = if (dark) Color.WHITE else Color.rgb(28, 28, 30)
        val secondaryText = if (dark) Color.rgb(142, 142, 147) else Color.rgb(99, 99, 102)
        val trackColor = if (dark) Color.argb(55, 142, 142, 147) else Color.argb(40, 142, 142, 147)

        val title = view.findViewById<TextView>(R.id.popupTitle)
        val subtitle = view.findViewById<TextView>(R.id.popupSubtitle)
        title.text = r.modelName
        title.setTextColor(primaryText)
        subtitle.text = if (r.isCaseOpen) "Case Open" else "Connected"
        subtitle.setTextColor(secondaryText)

        bindPod(
            ring = view.findViewById(R.id.popupRingLeft),
            pctView = view.findViewById(R.id.popupPctLeft),
            labelView = view.findViewById(R.id.popupLabelLeft),
            boltView = view.findViewById(R.id.popupBoltLeft),
            level = r.left,
            charging = r.leftCharging,
            primaryColor = primaryText,
            secondaryColor = secondaryText,
            trackColor = trackColor
        )
        bindPod(
            ring = view.findViewById(R.id.popupRingRight),
            pctView = view.findViewById(R.id.popupPctRight),
            labelView = view.findViewById(R.id.popupLabelRight),
            boltView = view.findViewById(R.id.popupBoltRight),
            level = r.right,
            charging = r.rightCharging,
            primaryColor = primaryText,
            secondaryColor = secondaryText,
            trackColor = trackColor
        )
        bindPod(
            ring = view.findViewById(R.id.popupRingCase),
            pctView = view.findViewById(R.id.popupPctCase),
            labelView = view.findViewById(R.id.popupLabelCase),
            boltView = view.findViewById(R.id.popupBoltCase),
            level = r.casePct,
            charging = r.caseCharging,
            primaryColor = primaryText,
            secondaryColor = secondaryText,
            trackColor = trackColor
        )
    }

    private fun bindPod(
        ring: BatteryRingView,
        pctView: TextView,
        labelView: TextView,
        boltView: ImageView,
        level: Int,
        charging: Boolean,
        primaryColor: Int,
        secondaryColor: Int,
        trackColor: Int
    ) {
        ring.setTrackColor(trackColor)
        ring.setBattery(level, animate = true)
        pctView.text = PodsFormat.pctOnly(level)
        pctView.setTextColor(primaryColor)
        labelView.setTextColor(secondaryColor)
        boltView.visibility = if (charging && level >= 0) View.VISIBLE else View.GONE
    }

    private fun dismissInternal() {
        handler.removeCallbacks(autoDismissRunnable)
        val v = rootView ?: return
        rootView = null
        val app = appContext ?: return
        val dy = 100f * app.resources.displayMetrics.density
        v.animate()
            .translationY(dy)
            .alpha(0f)
            .setDuration(220L)
            .withEndAction {
                try {
                    val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                    wm.removeViewImmediate(v)
                } catch (_: Exception) {
                }
            }
            .start()
    }

    private const val AUTO_DISMISS_MS = 7000L
}
