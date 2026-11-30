package ro.aigaming.agent.ui

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import ro.aigaming.agent.core.AgentEngine
import ro.aigaming.agent.marix.MarixBook
import ro.aigaming.agent.marix.MarixRunner
import ro.aigaming.agent.marix.gym.CrowdSim
import ro.aigaming.agent.marix.gym.MarixGym
import ro.aigaming.agent.memory.GameMemory
import kotlin.math.min

/**
 * Sala de antrenament MARIX: un Count Masters simulat în care MARIX (același creier, aceeași memorie ca în jocul real)
 * repetă niveluri până le trece curat. Se vede cum joacă; viteza se poate schimba (1× ca să te uiți, MAX ca să învețe).
 */
class GymActivity : Activity() {
    companion object { const val GAME = "freeplay.crowdrun.com" }

    private lateinit var memory: GameMemory
    private lateinit var runner: MarixRunner
    private lateinit var gym: MarixGym
    private val lock = Any()
    @Volatile private var speed = 1          // 0 = pauză, 1 = 1×, 10 = 10×, -1 = cât de repede se poate
    @Volatile private var alive = true
    private var lastSave = 0L
    private var autoplayBefore = false
    private lateinit var view: GymView
    private lateinit var tvTop: TextView
    private lateinit var tvReason: TextView
    private val ui = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)   // ecranul rămâne aprins cât te uiți
        // jocul real și sala NU trebuie să lucreze deodată (și-ar suprascrie memoria): opresc jocul real cât timp e sala deschisă
        autoplayBefore = AgentEngine.autoplay
        if (AgentEngine.autoplay) AgentEngine.setAutoplay(this, false)
        if (AgentEngine.running) AgentEngine.stop()

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.rgb(16, 22, 38)) }
        tvTop = TextView(this).apply { setTextColor(Color.WHITE); textSize = 13f; setPadding(20, 90, 20, 8) }
        view = GymView(this)
        tvReason = TextView(this).apply { setTextColor(Color.rgb(170, 220, 255)); textSize = 13f; setPadding(20, 8, 20, 8); minLines = 3 }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(8, 4, 8, 150) }
        fun btn(t: String, f: () -> Unit) = Button(this).apply { text = t; isAllCaps = false; setOnClickListener { f() } }
            .also { row.addView(it, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)) }
        btn("⏸") { speed = 0 }
        btn("1×") { speed = 1 }
        btn("10×") { speed = 10 }
        btn("MAX") { speed = -1 }
        btn("−") { synchronized(lock) { gym.changeTier(gym.tier - 1) } }
        btn("+") { synchronized(lock) { gym.changeTier(gym.tier + 1) } }
        root.addView(tvTop)
        root.addView(view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(tvReason)
        root.addView(row)
        setContentView(root)

        intent.getStringExtra("speed")?.let { speed = if (it == "max") -1 else it.toIntOrNull() ?: 1 }

        Thread {
            SystemClock.sleep(1500)            // las jocul real să-și salveze memoria
            memory = GameMemory(applicationContext, GAME)
            runner = MarixRunner().also { r ->
                memory.strategyState("marix_runner").optString("data").takeIf { it.isNotBlank() }?.let { runCatching { r.import(it) } }
                r.applyBook(loadBook())
                r.log = { android.util.Log.i("AIAgent", "SALĂ $it") }
            }
            gym = MarixGym(runner, tier = intent.getIntExtra("tier", 0), seed = (System.currentTimeMillis() % 100000).toInt())
            view.gym = gym
            loop()
        }.start()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("speed")?.let { speed = if (it == "max") -1 else it.toIntOrNull() ?: 1 }
        if (intent.hasExtra("tier") && ::gym.isInitialized) synchronized(lock) { gym.changeTier(intent.getIntExtra("tier", 0)) }
    }

    private fun loadBook(): MarixBook? {
        val am = assets
        val all = (am.list("books") ?: emptyArray()).mapNotNull { f ->
            runCatching { f to MarixBook.parse(am.open("books/$f").bufferedReader().readText()) }.getOrNull()
        }
        val general = all.firstOrNull { it.first == "general.txt" }?.second
        val game = all.filter { it.first != "general.txt" }.map { it.second }.firstOrNull { it.matches(GAME, "Count Masters") }
        return MarixBook.merge(general, game)
    }

    private fun loop() {
        var lastDraw = 0L
        while (alive) {
            val t0 = SystemClock.uptimeMillis()
            val sp = speed
            if (sp == 0) { SystemClock.sleep(50) } else {
                val budgetEnd = t0 + 40
                var n = 0
                synchronized(lock) {
                    while (true) {
                        gym.tick()?.let { r -> android.util.Log.i("AIAgent", "SALĂ NIVEL treapta ${r.tier} încercarea ${r.attempt}: " +
                            (if (r.won) "câștigat cu ${r.count} (ideal ~${r.ideal})" else "pierdut") + (if (r.clean) " CURAT" else ", pierduți ${r.lost}")) }
                        n++
                        if (sp > 0 && n >= sp) break
                        if (sp < 0 && SystemClock.uptimeMillis() >= budgetEnd) break
                    }
                }
                if (sp > 0) { val left = 50 - (SystemClock.uptimeMillis() - t0); if (left > 0) SystemClock.sleep(left) }
            }
            val now = SystemClock.uptimeMillis()
            if (now - lastDraw > 33) { lastDraw = now; ui.post { refresh() } }
            if (now - lastSave > 30000) { lastSave = now; save() }
        }
    }

    private fun refresh() {
        if (!::gym.isInitialized) return
        synchronized(lock) {
            val g = gym
            tvTop.text = "Treapta ${g.tier} ${tierName(g.tier)} · nivel ${g.sim.seed} încercarea ${g.attempt} · " +
                "jucate ${g.levelsPlayed}, câștigate ${g.levelsWon} · curate la rând ${g.cleanStreak} · " +
                "cât de bine joacă: ${(g.skill() * 100).toInt()}%" + (if (speed < 0) " · MAX" else if (speed > 1) " · ${speed}×" else "")
            tvReason.text = g.lastReason
        }
        view.invalidate()
    }

    private fun tierName(t: Int) = when (t) { 0 -> "(porți)"; 1 -> "(+ obstacole)"; 2 -> "(+ obstacole mobile)"; 3 -> "(+ dușmani)"; else -> "(tot)" }

    private fun save() {
        if (!::runner.isInitialized) return
        val data = synchronized(lock) { runner.export() }
        memory.setStrategyState("marix_runner", JSONObject().put("data", data))
        memory.save()
    }

    override fun onPause() {
        super.onPause()
        Thread { save() }.start()
    }

    override fun onDestroy() {
        alive = false
        Thread { save() }.start()
        if (autoplayBefore) AgentEngine.setAutoplay(this, true)
        super.onDestroy()
    }

    /** Desenul sălii: drumul văzut de sus, cum îl „vede” MARIX. */
    class GymView(ctx: Context) : View(ctx) {
        @Volatile var gym: MarixGym? = null
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }

        override fun onDraw(c: Canvas) {
            val g = gym ?: return
            try { draw(c, g) } catch (_: Exception) { postInvalidate() }   // simularea merge în paralel: un cadru ratat nu contează
        }

        private fun draw(c: Canvas, g: MarixGym) {
            val w = width.toFloat(); val h = height.toFloat() * 0.86f
            c.drawColor(Color.rgb(28, 40, 70))
            p.color = Color.rgb(225, 228, 238); c.drawRect(w * 0.03f, 0f, w * 0.97f, h, p)
            val sim = synchronized(g) { g.sim }
            for (o in sim.objs) {
                val yB = sim.selfTop - (o.wy - sim.pos); val yT = yB - o.h
                if (yB < 0f || yT > 1f) continue
                val r = RectF(o.xL * w, yT * h, o.xR * w, yB * h)
                when (o.kind) {
                    CrowdSim.Kind.GATE -> {
                        p.color = if (o.done) Color.argb(90, 60, 200, 230) else Color.argb(170, 60, 200, 230); c.drawRect(r, p)
                        txt.textSize = h * 0.035f
                        c.drawText((if (o.sym == 'X') "x" else o.sym.toString()) + o.num, r.centerX(), r.centerY() + txt.textSize * 0.35f, txt)
                    }
                    CrowdSim.Kind.SPIKES -> {
                        p.color = Color.rgb(225, 50, 50)
                        val n = ((o.xR - o.xL) / 0.04f).toInt().coerceAtLeast(2)
                        for (k in 0 until n) {
                            val x0 = r.left + k * r.width() / n; val x1 = x0 + r.width() / n
                            c.drawPath(Path().apply { moveTo(x0, r.bottom); lineTo((x0 + x1) / 2, r.top); lineTo(x1, r.bottom); close() }, p)
                        }
                    }
                    CrowdSim.Kind.WALL -> { p.color = Color.rgb(140, 70, 200); c.drawRect(r, p) }
                    CrowdSim.Kind.BAR -> { p.color = Color.rgb(170, 90, 230); c.drawRoundRect(r, 12f, 12f, p) }
                    CrowdSim.Kind.HAMMER -> { p.color = Color.rgb(70, 75, 85); c.drawRoundRect(r, 8f, 8f, p) }
                    CrowdSim.Kind.RAMP -> { p.color = Color.rgb(250, 200, 40); c.drawRect(r, p) }
                    CrowdSim.Kind.ENEMY -> {
                        p.color = if (o.done) Color.argb(80, 220, 40, 40) else Color.rgb(220, 40, 40)
                        c.drawOval(r, p)
                        bubble(c, o.num.toString(), r.centerX(), r.top - h * 0.02f, Color.rgb(200, 30, 30), h)
                    }
                }
            }
            // eu
            val cx = sim.x * w; val top = sim.selfTop * h; val hw = sim.halfW * w
            p.color = Color.rgb(90, 200, 70)
            c.drawOval(RectF(cx - hw, top, cx + hw, (sim.selfTop + sim.selfH) * h), p)
            bubble(c, sim.count.toString(), cx, top - h * 0.02f, Color.rgb(40, 140, 230), h)
            // ultimele întâmplări
            txt.textSize = h * 0.028f; txt.textAlign = Paint.Align.LEFT
            sim.events.takeLast(3).forEachIndexed { i, e -> txt.color = Color.rgb(30, 30, 40); c.drawText(e, w * 0.05f, h * (0.05f + i * 0.035f), txt) }
            txt.color = Color.WHITE; txt.textAlign = Paint.Align.CENTER
            // istoria: o bară pe nivel (verde = câștigat curat, galben = câștigat cu pierderi, roșu = pierdut)
            val hist = g.history.takeLast(60)
            val bw = w / 60f; val base = height.toFloat() - 4f; val hh = height * 0.12f
            for ((i, r) in hist.withIndex()) {
                p.color = when { r.clean -> Color.rgb(80, 210, 90); r.won -> Color.rgb(240, 200, 50); else -> Color.rgb(220, 60, 60) }
                val q = if (r.won) min(1f, (Math.log(1.0 + r.count) / Math.log(2.0 + r.ideal)).toFloat()) else 0.15f
                c.drawRect(i * bw + 1, base - hh * q, (i + 1) * bw - 1, base, p)
            }
        }

        private fun bubble(c: Canvas, s: String, x: Float, y: Float, col: Int, h: Float) {
            txt.textSize = h * 0.03f
            val tw = txt.measureText(s) + h * 0.02f
            p.color = col
            c.drawRoundRect(RectF(x - tw / 2, y - h * 0.03f, x + tw / 2, y + h * 0.008f), 14f, 14f, p)
            c.drawText(s, x, y - h * 0.002f, txt)
        }
    }
}
