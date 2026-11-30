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
import ro.aigaming.agent.marix.gym.NeuralPilot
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
        btn("🧠") {
            synchronized(lock) {
                gym.pilot = if (gym.pilot == null) runCatching { NeuralPilot(assets.open("pilot/count_masters.bin").readBytes()) }.getOrNull() else null
            }
        }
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
            if (intent.getBooleanExtra("pilot", false)) gym.pilot = runCatching { NeuralPilot(assets.open("pilot/count_masters.bin").readBytes()) }.getOrNull()
            view.gym = gym
            loop()
        }.start()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("speed")?.let { speed = if (it == "max") -1 else it.toIntOrNull() ?: 1 }
        if (intent.hasExtra("pilot") && ::gym.isInitialized) synchronized(lock) {
            gym.pilot = if (intent.getBooleanExtra("pilot", false)) runCatching { NeuralPilot(assets.open("pilot/count_masters.bin").readBytes()) }.getOrNull() else null
        }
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
            tvTop.text = (if (g.pilot != null) "🧠 CONDUCE REȚEAUA · " else "MARIX · ") + "Treapta ${g.tier} ${tierName(g.tier)} · nivel ${g.sim.seed} încercarea ${g.attempt} · " +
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

    /**
     * Desenul sălii, ca în Count Masters: drum în perspectivă (departe = mic), mulțimi de omuleți, porți de sticlă cu
     * număr, țepi roșii, ziduri, bare care se mișcă, dușmani cu numărul lor. (MARIX nu „vede” desenul — vede aceleași
     * date ca din jocul real; desenul e pentru tine.)
     */
    class GymView(ctx: Context) : View(ctx) {
        @Volatile var gym: MarixGym? = null
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }
        private val jitter = FloatArray(800).also { a -> val r = java.util.Random(7); for (i in a.indices) a[i] = r.nextFloat() }

        override fun onDraw(c: Canvas) {
            val g = gym ?: return
            try { draw(c, g) } catch (_: Exception) { postInvalidate() }   // simularea merge în paralel: un cadru ratat nu contează
        }

        // ---- perspectiva: y (0 = departe sus … 1 = aproape jos) -> ecran; lățimea drumului crește spre jos
        private var W = 1f; private var H = 1f
        private val horizon get() = H * 0.06f
        private fun sy(y: Float): Float { val t = y.coerceIn(-0.2f, 1.1f); return horizon + (H - horizon) * (0.12f + 0.88f * t) }
        private fun scale(y: Float) = 0.42f + 0.58f * y.coerceIn(-0.2f, 1.1f)
        private fun sx(x: Float, y: Float) = W / 2f + (x - 0.5f) * W * 0.98f * scale(y)

        private fun draw(c: Canvas, g: MarixGym) {
            W = width.toFloat(); H = height.toFloat() * 0.84f
            // cer + apă
            p.shader = android.graphics.LinearGradient(0f, 0f, 0f, H, Color.rgb(120, 205, 250), Color.rgb(40, 150, 225), android.graphics.Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, W, H, p); p.shader = null
            // drumul
            val road = Path().apply {
                moveTo(sx(0.02f, 0f), sy(0f)); lineTo(sx(0.98f, 0f), sy(0f)); lineTo(sx(0.98f, 1.1f), sy(1.1f)); lineTo(sx(0.02f, 1.1f), sy(1.1f)); close()
            }
            p.color = Color.rgb(236, 238, 246); c.drawPath(road, p)
            p.color = Color.rgb(205, 210, 226)
            val sim = g.sim
            // dungi care curg (se vede că alergăm)
            for (k in 0 until 12) {
                val y = ((k * 0.12f + (sim.pos % 0.12f)) % 1.2f) - 0.05f
                c.drawRect(sx(0.49f, y), sy(y), sx(0.51f, y), sy(y + 0.04f), p)
            }
            // marginile drumului
            p.color = Color.rgb(150, 160, 190); p.strokeWidth = 6f
            c.drawLine(sx(0.02f, 0f), sy(0f), sx(0.02f, 1.1f), sy(1.1f), p); c.drawLine(sx(0.98f, 0f), sy(0f), sx(0.98f, 1.1f), sy(1.1f), p)
            // linia de sosire
            val fy = sim.selfTop - (sim.length - sim.pos)
            if (fy > -0.1f && fy < 1.1f) for (k in 0 until 16) {
                p.color = if (k % 2 == 0) Color.BLACK else Color.WHITE
                val x0 = 0.02f + k * 0.06f
                c.drawRect(sx(x0, fy), sy(fy - 0.02f), sx(x0 + 0.06f, fy), sy(fy), p)
            }
            // lucrurile, de departe spre aproape
            for (o in sim.objs.sortedByDescending { it.wy }) {
                val yB = sim.selfTop - (o.wy - sim.pos); val yT = yB - o.h
                if (yB < -0.05f || yT > 1.1f) continue
                when (o.kind) {
                    CrowdSim.Kind.GATE -> gate(c, o, yT, yB)
                    CrowdSim.Kind.SPIKES -> spikes(c, o, yT, yB)
                    CrowdSim.Kind.WALL -> block(c, o, yT, yB, Color.rgb(150, 80, 215), Color.rgb(185, 125, 240))
                    CrowdSim.Kind.BAR -> block(c, o, yT, yB, Color.rgb(170, 60, 200), Color.rgb(210, 120, 235))
                    CrowdSim.Kind.HAMMER -> block(c, o, yT, yB, Color.rgb(60, 65, 78), Color.rgb(110, 115, 130))
                    CrowdSim.Kind.RAMP -> ramp(c, o, yT, yB)
                    CrowdSim.Kind.SAW -> saw(c, o, yT, yB, sim.time)
                    CrowdSim.Kind.ENEMY -> if (!o.done) {
                        crowd(c, o.cx, (o.xR - o.xL) / 2f, yB, o.num!!, Color.rgb(225, 45, 45), Color.rgb(160, 20, 20))
                        bubble(c, o.num.toString(), sx(o.cx, yT), sy(yT) - H * 0.03f * scale(yT), Color.rgb(205, 30, 30), scale(yT))
                    }
                }
            }
            // eu
            crowd(c, sim.x, sim.halfW, sim.selfTop + sim.selfH, sim.count, Color.rgb(95, 205, 70), Color.rgb(50, 140, 40))
            bubble(c, sim.count.toString(), sx(sim.x, sim.selfTop), sy(sim.selfTop) - H * 0.045f, Color.rgb(40, 140, 230), 1f)
            // ce s-a întâmplat
            txt.textAlign = Paint.Align.LEFT; txt.textSize = H * 0.026f
            sim.events.takeLast(3).forEachIndexed { i, e ->
                val y = H * (0.05f + i * 0.034f)
                p.color = Color.argb(150, 0, 0, 0); c.drawRoundRect(RectF(W * 0.03f, y - txt.textSize, W * 0.03f + txt.measureText(e) + 24f, y + 10f), 12f, 12f, p)
                txt.color = if (e.contains("−") || e.contains("PIERDUT")) Color.rgb(255, 140, 140) else Color.WHITE
                c.drawText(e, W * 0.03f + 12f, y, txt)
            }
            txt.color = Color.WHITE; txt.textAlign = Paint.Align.CENTER
            // progresul nivelului
            val prog = (sim.pos / sim.length).coerceIn(0f, 1f)
            p.color = Color.argb(120, 0, 0, 0); c.drawRoundRect(RectF(W * 0.3f, H * 0.01f, W * 0.7f, H * 0.025f), 10f, 10f, p)
            p.color = Color.rgb(80, 210, 90); c.drawRoundRect(RectF(W * 0.3f, H * 0.01f, W * (0.3f + 0.4f * prog), H * 0.025f), 10f, 10f, p)
            // istoria: o bară pe nivel (verde = câștigat curat, galben = cu pierderi, roșu = pierdut)
            val hist = g.history.takeLast(60)
            val bw = W / 60f; val base = height.toFloat() - 4f; val hh = height * 0.13f
            p.color = Color.rgb(20, 28, 48); c.drawRect(0f, H, W, height.toFloat(), p)
            txt.textSize = height * 0.022f; txt.textAlign = Paint.Align.LEFT; txt.color = Color.rgb(160, 175, 210)
            c.drawText("ultimele niveluri (verde = curat, galben = cu pierderi, roșu = pierdut)", 12f, H + txt.textSize + 6f, txt)
            txt.textAlign = Paint.Align.CENTER; txt.color = Color.WHITE
            for ((i, r) in hist.withIndex()) {
                p.color = when { r.clean -> Color.rgb(80, 210, 90); r.won -> Color.rgb(240, 200, 50); else -> Color.rgb(220, 60, 60) }
                val q = if (r.won) min(1f, (Math.log(1.0 + r.count) / Math.log(2.0 + r.ideal)).toFloat()).coerceAtLeast(0.1f) else 0.1f
                c.drawRect(i * bw + 1, base - hh * q, (i + 1) * bw - 1, base, p)
            }
        }

        private fun gate(c: Canvas, o: CrowdSim.Obj, yT: Float, yB: Float) {
            val top = yB - 0.13f
            val r = Path().apply { moveTo(sx(o.xL, yB), sy(yB)); lineTo(sx(o.xR, yB), sy(yB)); lineTo(sx(o.xR, top), sy(top)); lineTo(sx(o.xL, top), sy(top)); close() }
            p.color = if (o.done) Color.argb(60, 70, 190, 240) else Color.argb(150, 70, 190, 240); c.drawPath(r, p)
            p.color = Color.rgb(120, 130, 150); p.strokeWidth = 5f * scale(yB)
            c.drawLine(sx(o.xL, yB), sy(yB), sx(o.xL, top), sy(top), p); c.drawLine(sx(o.xR, yB), sy(yB), sx(o.xR, top), sy(top), p)
            txt.textSize = H * 0.05f * scale(yB)
            val label = (if (o.sym == 'X') "x" else o.sym.toString()) + o.num
            txt.color = if (o.sym == '-' || o.sym == '÷') Color.rgb(255, 225, 225) else Color.WHITE
            c.drawText(label, sx(o.cx, yB), (sy(yB) + sy(top)) / 2f + txt.textSize * 0.35f, txt)
            txt.color = Color.WHITE
        }

        private fun spikes(c: Canvas, o: CrowdSim.Obj, yT: Float, yB: Float) {
            val rows = 2
            for (rr in 0 until rows) {
                val y = yB - rr * (o.h / rows)
                val n = ((o.xR - o.xL) / 0.045f).toInt().coerceAtLeast(2)
                for (k in 0 until n) {
                    val x0 = o.xL + k * (o.xR - o.xL) / n; val x1 = x0 + (o.xR - o.xL) / n
                    val hgt = 0.06f
                    p.color = Color.rgb(230, 55, 55)
                    c.drawPath(Path().apply { moveTo(sx(x0, y), sy(y)); lineTo(sx((x0 + x1) / 2, y), sy(y - hgt)); lineTo(sx(x1, y), sy(y)); close() }, p)
                    p.color = Color.rgb(255, 120, 120)
                    c.drawPath(Path().apply { moveTo(sx(x0, y), sy(y)); lineTo(sx((x0 + x1) / 2, y), sy(y - hgt)); lineTo(sx((x0 * 0.7f + x1 * 0.3f), y), sy(y)); close() }, p)
                }
            }
        }

        private fun block(c: Canvas, o: CrowdSim.Obj, yT: Float, yB: Float, front: Int, topCol: Int) {
            val hgt = 0.05f
            p.color = topCol
            c.drawPath(Path().apply { moveTo(sx(o.xL, yT), sy(yT - hgt)); lineTo(sx(o.xR, yT), sy(yT - hgt)); lineTo(sx(o.xR, yB), sy(yB - hgt)); lineTo(sx(o.xL, yB), sy(yB - hgt)); close() }, p)
            p.color = front
            c.drawPath(Path().apply { moveTo(sx(o.xL, yB), sy(yB - hgt)); lineTo(sx(o.xR, yB), sy(yB - hgt)); lineTo(sx(o.xR, yB), sy(yB)); lineTo(sx(o.xL, yB), sy(yB)); close() }, p)
        }

        private fun saw(c: Canvas, o: CrowdSim.Obj, yT: Float, yB: Float, t: Long) {
            val cx = sx(o.cx, yB); val cy = sy(yB - o.h / 2f); val r = (sx(o.xR, yB) - sx(o.xL, yB)) / 2f
            val path = Path(); val teeth = 10; val rot = (t % 1000) / 1000f * 6.2832f
            for (k in 0 until teeth * 2) {
                val a = rot + k * Math.PI.toFloat() / teeth; val rr = if (k % 2 == 0) r else r * 0.78f
                val x = cx + Math.cos(a.toDouble()).toFloat() * rr; val y = cy + Math.sin(a.toDouble()).toFloat() * rr * 0.45f
                if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            p.color = Color.rgb(70, 160, 240); c.drawPath(path, p)
            p.color = Color.rgb(225, 50, 50); c.drawOval(RectF(cx - r * 0.35f, cy - r * 0.18f, cx + r * 0.35f, cy + r * 0.18f), p)
        }

        private fun ramp(c: Canvas, o: CrowdSim.Obj, yT: Float, yB: Float) {
            p.color = Color.rgb(250, 200, 40)
            c.drawPath(Path().apply { moveTo(sx(o.xL, yB), sy(yB)); lineTo(sx(o.xR, yB), sy(yB)); lineTo(sx(o.xR, yT), sy(yT)); lineTo(sx(o.xL, yT), sy(yT)); close() }, p)
            p.color = Color.rgb(120, 80, 20); p.strokeWidth = 5f * scale(yB)
            for (k in 0..1) { val y = yB - (k + 1) * (o.h / 3); c.drawLine(sx(o.xL + 0.03f, y + 0.01f), sy(y + 0.01f), sx(o.cx, y - 0.01f), sy(y - 0.01f), p); c.drawLine(sx(o.cx, y - 0.01f), sy(y - 0.01f), sx(o.xR - 0.03f, y + 0.01f), sy(y + 0.01f), p) }
        }

        /** O mulțime de omuleți (cel mult ~150 desenați), într-o elipsă care crește cu numărul. */
        private fun crowd(c: Canvas, cx: Float, halfW: Float, yBottom: Float, n: Int, body: Int, dark: Int) {
            val shown = n.coerceIn(0, 150)
            val depth = 0.02f + halfW * 0.45f
            for (i in 0 until shown) {
                val a = jitter[(i * 2) % jitter.size] * 6.2832f; val rr = Math.sqrt(jitter[(i * 2 + 1) % jitter.size].toDouble()).toFloat()
                val x = cx + Math.cos(a.toDouble()).toFloat() * halfW * rr * 0.95f
                val y = yBottom - depth + Math.sin(a.toDouble()).toFloat() * depth * rr
                val s = scale(y)
                val px = sx(x, y); val py = sy(y)
                val bh = H * 0.028f * s; val bw2 = W * 0.009f * s
                p.color = dark; c.drawRect(px - bw2, py - bh, px + bw2, py, p)
                p.color = body; c.drawCircle(px, py - bh - bw2 * 0.9f, bw2 * 1.15f, p)
            }
        }

        private fun bubble(c: Canvas, s: String, x: Float, y: Float, col: Int, k: Float) {
            txt.textSize = H * 0.032f * k.coerceAtLeast(0.5f)
            val tw = txt.measureText(s) + txt.textSize * 0.8f
            p.color = col
            c.drawRoundRect(RectF(x - tw / 2, y - txt.textSize * 1.05f, x + tw / 2, y + txt.textSize * 0.25f), 14f, 14f, p)
            c.drawText(s, x, y - txt.textSize * 0.05f, txt)
        }
    }
}
