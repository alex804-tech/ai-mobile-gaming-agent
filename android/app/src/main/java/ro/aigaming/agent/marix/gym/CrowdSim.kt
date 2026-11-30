package ro.aigaming.agent.marix.gym

import ro.aigaming.agent.marix.RunnerObs
import ro.aigaming.agent.marix.SeenThing
import ro.aigaming.agent.marix.SignToken
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Sala de antrenament: un Count Masters „de casă”, cu regulile jocului real, care îi arată lui MARIX EXACT ce îi
 * arată și jocul real (lucruri colorate cu tip „culoare + formă + număr”, semne „+20”/„x3”, numărul lui) —
 * deci MARIX învață aici cu același creier și aceeași memorie ca în joc, doar de zeci de ori mai repede.
 *
 * Același [seed] => exact același nivel (aceleași porți, aceleași obstacole, în aceleași locuri).
 * [tier] = greutatea: 0 porți · 1 + obstacole fixe · 2 + obstacole care se mișcă · 3 + mulțimi dușmane · 4 tot, mai des.
 *
 * Simulatorul NU e folosit de MARIX ca să „știe” regulile: MARIX vede doar culori, forme și numere și află singur
 * ce fac — regulile de aici sunt doar „lumea” în care exersează.
 */
class CrowdSim(val seed: Int, val tier: Int, startCount: Int = 10) {
    enum class Kind { GATE, SPIKES, WALL, BAR, HAMMER, ENEMY, RAMP, SAW }

    class Obj(val kind: Kind, var xL: Float, var xR: Float, val wy: Float, val h: Float, val type: String,
              var num: Int? = null, val sym: Char? = null, var vx: Float = 0f, var done: Boolean = false) {
        val cx get() = (xL + xR) / 2f
    }

    // ------------------------------------------------------------------ lumea
    val objs = ArrayList<Obj>()
    var count = startCount; private set
    var x = 0.5f; private set
    var pos = 0f; private set              // cât am alergat (în „înălțimi de ecran”)
    var time = 0L; private set
    val length: Float
    var finished = false; private set
    var won = false; private set
    var lostToObstacles = 0; private set   // câți oameni am pierdut în obstacole/lupte/margini
    var gainedFromGates = 0; private set
    val events = ArrayList<String>()       // ce s-a întâmplat (pentru ecran)
    private var airUntil = -1f             // după o rampă: în aer (sar peste ce urmează)

    val speed = 0.32f                      // cât de repede vine drumul (ecrane/s)
    val lateral = 0.75f                    // cât de repede mă pot muta stânga-dreapta (ecrane/s)
    val selfTop = 0.72f
    val selfH = 0.08f
    val halfW: Float get() = min(0.18f, 0.035f + 0.008f * sqrt(count.toFloat()))

    private val rnd = Random(seed * 7919 + tier * 104729)

    init {
        var wy = 1.2f
        val rows = 9 + tier * 2
        var lastEnemyNeed = 0.0
        var est = startCount.toDouble()      // cât ar avea un jucător bun aici (ca dușmanii să fie învingibili)
        for (r in 0 until rows) {
            val options = ArrayList<Kind>()
            options += Kind.GATE; options += Kind.GATE
            if (tier >= 1) { options += Kind.SPIKES; options += Kind.WALL; options += Kind.SAW }
            if (tier >= 2) { options += Kind.BAR; options += Kind.HAMMER }
            if (tier >= 3 && r >= 2) { options += Kind.ENEMY; options += Kind.ENEMY }
            if (tier >= 1) options += Kind.RAMP
            val k = options[rnd.nextInt(options.size)]
            when (k) {
                Kind.GATE -> {
                    val n = if (rnd.nextFloat() < 0.25f) 3 else 2
                    val w = 0.88f / n
                    var bestAfter = 0.0
                    val goodAt = rnd.nextInt(n)        // măcar o poartă din rând nu strică (ca în jocul real)
                    for (i in 0 until n) {
                        var (sym, v) = randomGate()
                        if (i == goodAt && (sym == '-' || sym == '÷')) { sym = '+'; v = 10 + rnd.nextInt(8) * 5 }
                        val xL = 0.06f + i * w + 0.01f; val xR = 0.06f + (i + 1) * w - 0.01f
                        objs += Obj(Kind.GATE, xL, xR, wy, 0.06f, "c6", num = v, sym = sym)
                        bestAfter = max(bestAfter, apply(sym, v, est.toInt()).toDouble())
                    }
                    est = max(est, bestAfter)
                }
                Kind.SPIKES -> {
                    val w = 0.18f + rnd.nextFloat() * 0.2f; val xL = 0.06f + rnd.nextFloat() * (0.88f - w)
                    objs += Obj(Kind.SPIKES, xL, xL + w, wy, 0.07f, "c0")
                }
                Kind.WALL -> {
                    val w = 0.3f + rnd.nextFloat() * 0.25f; val xL = if (rnd.nextBoolean()) 0.06f else 0.94f - w
                    objs += Obj(Kind.WALL, xL, xL + w, wy, 0.05f, "c8l")
                }
                Kind.BAR -> {
                    val w = 0.28f; val xL = 0.06f + rnd.nextFloat() * (0.88f - w)
                    objs += Obj(Kind.BAR, xL, xL + w, wy, 0.04f, "c10l", vx = (if (rnd.nextBoolean()) 1 else -1) * (0.15f + rnd.nextFloat() * 0.2f))
                }
                Kind.HAMMER -> {
                    val w = 0.14f; val xL = 0.06f + rnd.nextFloat() * (0.88f - w)
                    objs += Obj(Kind.HAMMER, xL, xL + w, wy, 0.06f, "g0", vx = (if (rnd.nextBoolean()) 1 else -1) * (0.4f + rnd.nextFloat() * 0.3f))
                }
                Kind.ENEMY -> {
                    // un dușman pe care îl poți învinge doar dacă ai luat porțile bune înainte
                    val n = max(3, (est * (0.35 + rnd.nextDouble() * 0.45)).toInt())
                    val w = min(0.5f, 0.12f + 0.012f * sqrt(n.toFloat()) * 3f)
                    val xL = 0.06f + rnd.nextFloat() * (0.88f - w)
                    objs += Obj(Kind.ENEMY, xL, xL + w, wy, 0.07f, "c0n", num = n)
                    est = max(1.0, est - n); lastEnemyNeed = n.toDouble()
                }
                Kind.SAW -> {
                    // ferăstrău rotitor: ALBASTRU ca porțile, dar cu miez roșu (ca în jocul real) — MARIX trebuie să le deosebească
                    for (k in 0 until 1 + rnd.nextInt(2)) {
                        val w = 0.16f; val xL = 0.06f + rnd.nextFloat() * (0.88f - w)
                        objs += Obj(Kind.SAW, xL, xL + w, wy + k * 0.12f, 0.06f, "c6+0")
                    }
                }
                Kind.RAMP -> {
                    val w = 0.2f; val xL = 0.06f + rnd.nextFloat() * (0.88f - w)
                    objs += Obj(Kind.RAMP, xL, xL + w, wy, 0.06f, "c2")
                }
            }
            wy += 0.55f + rnd.nextFloat() * 0.35f - tier * 0.04f
        }
        length = wy + 0.6f
    }

    private fun randomGate(): Pair<Char, Int> {
        val r = rnd.nextFloat()
        return when {
            r < 0.45f -> '+' to (5 + rnd.nextInt(12) * 5)
            r < 0.75f -> 'X' to (2 + rnd.nextInt(4))
            r < 0.9f -> '-' to (5 + rnd.nextInt(6) * 5)
            else -> '÷' to (2 + rnd.nextInt(2))
        }
    }

    private fun apply(sym: Char, v: Int, c: Int): Int = when (sym) {
        '+' -> c + v; 'X' -> c * v; '-' -> max(0, c - v); '÷' -> c / v; else -> c
    }

    // ------------------------------------------------------------------ ce vede MARIX
    private fun screenYB(o: Obj) = selfTop - (o.wy - pos)

    /** Observația, în formatul jocului real (ce ar citi ochii MARIX). */
    fun observe(): RunnerObs {
        val things = ArrayList<SeenThing>()
        val signs = ArrayList<SignToken>()
        for (o in objs) {
            val yB = screenYB(o); val yT = yB - o.h
            if (yB < 0.08f || yT > 1f) continue
            things += SeenThing(o.type, o.xL, o.xR, yT, yB, num = o.num.takeIf { o.kind == Kind.ENEMY })
            // OCR-ul nu citește mereu numărul de pe poartă: atunci poarta e doar o pată albastră (ca în jocul real)
            if (o.kind == Kind.GATE && o.sym != null && rnd.nextFloat() < 0.85f) {
                val txt = (if (o.sym == 'X') "x" else o.sym.toString()) + o.num
                signs += SignToken(o.sym, o.num!!, o.cx, yB - o.h * 0.5f, txt)
            }
        }
        // numărul meu: OCR-ul îl citește aproape mereu (nu chiar mereu)
        val c = if (rnd.nextFloat() < 0.9f) count else null
        return RunnerObs(time, x, halfW, selfTop, selfTop + selfH, c, things, signs)
    }

    // ------------------------------------------------------------------ un pas de 50 ms
    fun step(targetX: Float, dtMs: Long = 50) {
        if (finished) return
        val dt = dtMs / 1000f
        time += dtMs
        val dx = (targetX - x).coerceIn(-lateral * dt, lateral * dt)
        x = (x + dx).coerceIn(0.0f, 1.0f)
        val before = pos
        pos += speed * dt
        val l = x - halfW; val r = x + halfW
        for (o in objs) {
            if (o.vx != 0f) {
                o.xL += o.vx * dt; o.xR += o.vx * dt
                if (o.xL < 0.05f || o.xR > 0.95f) o.vx = -o.vx
            }
            if (o.done) continue
            // porțile: contează unde sunt în clipa în care rândul ajunge la mine; restul: orice atingere cât trece pe lângă mine
            val now = if (o.kind == Kind.GATE) before < o.wy && pos >= o.wy else pos >= o.wy && pos <= o.wy + o.h + selfH
            if (!now) continue
            val ov = min(r, o.xR) - max(l, o.xL)
            val frac = (ov / (2 * halfW)).coerceIn(0f, 1f)
            when (o.kind) {
                Kind.GATE -> if (objs.filter { it.kind == Kind.GATE && abs(it.wy - o.wy) < 0.01f }.minByOrNull { abs(it.cx - x) } === o) {
                    // ca în jocul real: treci prin poarta din dreptul tău (nu te poți strecura printre ele)
                    o.done = true; objs.filter { it.kind == Kind.GATE && abs(it.wy - o.wy) < 0.01f }.forEach { it.done = true }
                    val nc = apply(o.sym!!, o.num!!, count)
                    if (nc > count) gainedFromGates += nc - count
                    events += "${o.sym}${o.num}: $count → $nc"
                    count = nc
                }
                Kind.SPIKES, Kind.WALL, Kind.BAR, Kind.HAMMER, Kind.SAW -> if (frac > 0f && pos > airUntil) {
                    o.done = true
                    val k = when (o.kind) { Kind.SPIKES -> 0.55f; Kind.WALL -> 0.7f; Kind.BAR -> 0.6f; Kind.SAW -> 0.6f; else -> 0.5f }
                    val lost = max(1, (count * k * frac).toInt())
                    lose(lost, "${name(o)} −$lost")
                }
                Kind.ENEMY -> if (frac > 0f) {
                    o.done = true
                    val n = o.num!!
                    lose(min(count, n), "luptă cu ${o.num}: −${min(count, n)}")
                }
                Kind.RAMP -> if (frac > 0.3f) { o.done = true; airUntil = pos + 0.3f; events += "rampă: sar!" }
            }
            if (count <= 0) break
        }
        // marginea drumului: cine iese, cade
        val out = max(0f, (x + halfW) - 0.97f) + max(0f, 0.03f - (x - halfW))
        if (out > 0f && count > 0) {
            val lost = max(1, (count * min(1f, out / (2 * halfW)) * 0.25f).toInt())
            lose(lost, "cad de pe margine −$lost")
        }
        if (count <= 0) { finished = true; won = false; events += "AM PIERDUT"; return }
        if (pos >= length) { finished = true; won = true; events += "FINAL cu $count" }
    }

    private fun lose(n: Int, what: String) {
        val k = min(n, count)
        count -= k; lostToObstacles += k
        events += what
    }

    fun name(o: Obj) = when (o.kind) {
        Kind.SPIKES -> "țepi"; Kind.WALL -> "zid"; Kind.BAR -> "bară"; Kind.HAMMER -> "ciocan"
        Kind.ENEMY -> "dușmani ${o.num}"; Kind.RAMP -> "rampă"; Kind.GATE -> "poartă"; Kind.SAW -> "ferăstrău"
    }

    /** Cel mai bun rezultat posibil, aproximativ (porțile cele mai bune, fără pierderi) — pentru „cât de bine a jucat”. */
    fun idealCount(start: Int = 10): Int {
        var c = start
        val rows = objs.groupBy { (it.wy * 100).toInt() }.toSortedMap()
        for ((_, row) in rows) {
            val gates = row.filter { it.kind == Kind.GATE }
            if (gates.isNotEmpty()) c = gates.maxOf { apply(it.sym!!, it.num!!, c) }
            row.firstOrNull { it.kind == Kind.ENEMY }?.let { e ->
                // un dușman pe care îl pot ocoli (drumul e destul de lat) nu mă costă
                val free = max(e.xL - 0.06f, 0.94f - e.xR)
                if (free < 0.2f) c = max(0, c - e.num!!)
            }
        }
        return c
    }
}
