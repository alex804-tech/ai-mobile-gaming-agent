package ro.aigaming.agent.ui

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import ro.aigaming.agent.R
import ro.aigaming.agent.core.AgentEngine
import kotlin.math.abs

/**
 * Panoul plutitor afișat PESTE joc: START/STOP, AUTO PLAY, ce gândește AI-ul.
 * Se poate muta trăgând de „🎮 AI” și se strânge/desface apăsând pe el.
 * E o fereastră a serviciului de accesibilitate, deci nu cere permisiuni în plus.
 */
class OverlayController(private val service: AccessibilityService) {
    private val wm = service.getSystemService(WindowManager::class.java)
    private val dp = service.resources.displayMetrics.density
    private var root: LinearLayout? = null
    private lateinit var params: WindowManager.LayoutParams
    private lateinit var body: LinearLayout
    private lateinit var btnRun: Button
    private lateinit var btnAuto: Button
    private lateinit var status: TextView
    private lateinit var thought: TextView
    private var expanded = false
    private val listener: () -> Unit = { refresh() }

    /** Unde e panoul pe ecran (pentru ca AI-ul să nu-l atingă din greșeală). */
    val bounds: Rect
        get() {
            val v = root ?: return Rect()
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            return Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
        }

    @SuppressLint("SetTextI18n", "ClickableViewAccessibility")
    fun show() {
        if (root != null) return
        val ctx = service
        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.overlay_bg)
            setPadding(px(8), px(6), px(8), px(6))
        }
        val handle = TextView(ctx).apply {
            text = "🎮 AI"
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(px(6), px(6), px(6), px(6))
        }
        panel.addView(handle)

        body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        btnRun = smallButton("▶ START") {
            if (AgentEngine.running) AgentEngine.stop()
            else AgentEngine.startFromOverlay(service)
        }
        btnAuto = smallButton("⟳ AUTO") { AgentEngine.setAutoplay(service, !AgentEngine.autoplay) }
        row.addView(btnRun)
        row.addView(btnAuto)
        body.addView(row)
        status = TextView(ctx).apply {
            setTextColor(Color.parseColor("#A5F3FC")); textSize = 11f
            setPadding(px(2), px(4), px(2), 0)
        }
        thought = TextView(ctx).apply {
            setTextColor(Color.WHITE); textSize = 12f; maxLines = 4
            maxWidth = px(250)
            setPadding(px(2), px(2), px(2), px(2))
        }
        body.addView(status)
        body.addView(thought)
        panel.addView(body)

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = px(8)
            y = px(160)
        }

        // tragere = mutare; apăsare scurtă = strânge / desface
        var startX = 0f; var startY = 0f; var origX = 0; var origY = 0; var moved = false
        handle.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = e.rawX; startY = e.rawY; origX = params.x; origY = params.y; moved = false; true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - startX
                    val dy = e.rawY - startY
                    if (abs(dx) > px(6) || abs(dy) > px(6)) moved = true
                    if (moved) {
                        params.x = (origX + dx).toInt(); params.y = (origY + dy).toInt()
                        root?.let { runCatching { wm.updateViewLayout(it, params) } }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) toggle()
                    true
                }
                else -> false
            }
        }

        runCatching { wm.addView(panel, params) }.onSuccess {
            root = panel
            AgentEngine.addListener(listener)
            refresh()
        }
    }

    fun hide() {
        AgentEngine.removeListener(listener)
        root?.let { runCatching { wm.removeView(it) } }
        root = null
    }

    /** Cât timp AI-ul atinge ecranul, panoul lasă atingerile să treacă prin el spre joc. */
    fun setPassThrough(enabled: Boolean) {
        val v = root ?: return
        val flag = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val newFlags = if (enabled) params.flags or flag else params.flags and flag.inv()
        if (newFlags == params.flags) return
        params.flags = newFlags
        runCatching { wm.updateViewLayout(v, params) }
    }

    private fun toggle() {
        expanded = !expanded
        body.visibility = if (expanded) View.VISIBLE else View.GONE
        refresh()
    }

    @SuppressLint("SetTextI18n")
    private fun refresh() {
        if (root == null) return
        btnRun.text = if (AgentEngine.running) "■ STOP" else "▶ START"
        btnRun.setBackgroundResource(if (AgentEngine.running) R.drawable.btn_stop else R.drawable.btn_start)
        btnAuto.text = if (AgentEngine.autoplay) "⟳ AUTO: ON" else "⟳ AUTO"
        btnAuto.setBackgroundResource(if (AgentEngine.autoplay) R.drawable.btn_auto_on else R.drawable.btn_secondary)
        val s = AgentEngine.stats
        status.text = if (AgentEngine.running)
            "${AgentEngine.strategyShort} · ${s.actions} acțiuni · ${s.games} partide · ${s.wins} victorii"
        else "Oprit. Deschide jocul și apasă START."
        thought.text = AgentEngine.lastThought()
        (root?.getChildAt(0) as? TextView)?.text = if (AgentEngine.running) "🎮 AI ●" else "🎮 AI"
    }

    private fun smallButton(label: String, onClick: () -> Unit) = Button(service).apply {
        text = label
        isAllCaps = false
        textSize = 12f
        setTextColor(Color.WHITE)
        minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        setPadding(px(10), px(6), px(10), px(6))
        setBackgroundResource(R.drawable.btn_secondary)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, px(36)
        ).apply { marginEnd = px(6) }
        setOnClickListener { onClick() }
    }

    private fun px(v: Int) = (v * dp).toInt()
}
