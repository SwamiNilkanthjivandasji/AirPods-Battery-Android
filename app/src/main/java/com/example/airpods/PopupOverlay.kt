package com.example.airpods

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/** iOS-style "case opened" card drawn over other apps. Needs the "Display over other apps" permission. */
object PopupOverlay {
    private var view: View? = null
    private val handler = Handler(Looper.getMainLooper())

    fun show(context: Context, r: PodsReading) {
        val app = context.applicationContext
        if (!Settings.canDrawOverlays(app)) return
        dismiss(app)

        val density = app.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val root = LinearLayout(app)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(20), dp(16), dp(20), dp(18))
        val bg = GradientDrawable()
        bg.setColor(Color.argb(245, 34, 34, 34))
        bg.cornerRadius = dp(24).toFloat()
        root.background = bg

        val title = TextView(app)
        title.text = "AirPods"
        title.setTextColor(Color.WHITE)
        title.textSize = 17f
        title.gravity = Gravity.CENTER
        root.addView(title)

        val row = LinearLayout(app)
        row.orientation = LinearLayout.HORIZONTAL
        row.setPadding(0, dp(12), 0, 0)
        row.addView(column(app, "L", PodsFormat.pct(r.left, r.leftCharging)), weighted())
        row.addView(column(app, "R", PodsFormat.pct(r.right, r.rightCharging)), weighted())
        row.addView(column(app, "CASE", PodsFormat.pct(r.casePct, r.caseCharging)), weighted())
        root.addView(row)

        val lp = WindowManager.LayoutParams(
            app.resources.displayMetrics.widthPixels - dp(32),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        lp.y = dp(56)

        root.setOnClickListener { dismiss(app) }

        try {
            val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            wm.addView(root, lp)
            view = root
            handler.postDelayed({ dismiss(app) }, 6000)
        } catch (_: Exception) {
            view = null
        }
    }

    fun dismiss(context: Context) {
        handler.removeCallbacksAndMessages(null)
        val v = view ?: return
        view = null
        try {
            val wm = context.applicationContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            wm.removeViewImmediate(v)
        } catch (_: Exception) {
        }
    }

    private fun weighted(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)

    private fun column(ctx: Context, label: String, value: String): LinearLayout {
        val col = LinearLayout(ctx)
        col.orientation = LinearLayout.VERTICAL
        col.gravity = Gravity.CENTER

        val l = TextView(ctx)
        l.text = label
        l.setTextColor(Color.rgb(170, 170, 170))
        l.textSize = 12f
        l.gravity = Gravity.CENTER

        val v = TextView(ctx)
        v.text = value
        v.setTextColor(Color.WHITE)
        v.textSize = 22f
        v.gravity = Gravity.CENTER

        col.addView(l)
        col.addView(v)
        return col
    }
}
