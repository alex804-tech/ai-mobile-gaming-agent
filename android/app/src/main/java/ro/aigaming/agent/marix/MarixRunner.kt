package ro.aigaming.agent.marix

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

/** Un lucru văzut pe ecran (coordonate 0..1). [type] = culoare + formă, ex. „c9i” (mov, înalt). */
data class SeenThing(val type: String, val xL: Float, val xR: Float, val yT: Float, val yB: Float) {
    val cx: Float get() = (xL + xR) / 2f
}

/** Un semn scris pe ecran: un simbol urmat de un număr („+20”, „x3”, „÷2”). MARIX nu știe ce înseamnă simbolul. */
data class SignToken(val sym: Char, val n: Int, val x: Float, val y: Float, val text: String, val ageMs: Long = 0)

/** Ce vede MARIX cât timp controlează ceva. */
data class RunnerObs(
    val time: Long,
    val selfX: Float, val selfHalfW: Float, val selfTop: Float, val selfBottom: Float,
    val count: Int?,                         // numărul care „merge” cu mine (mărimea armatei, viața…)
    val things: List<SeenThing>,
    val signs: List<SignToken>,
)

data class RunnerPlan(val targetX: Float, val reason: String, val hit: Boolean = false, val hitText: String = "")

/**
 * Creierul de „control continuu” al MARIX — fără nicio regulă de joc scrisă de mână.
 *
 * Învață din experiență:
 *  1. ce face fiecare tip de lucru când îl ating (după cum se schimbă numărul meu): pericole, bonusuri, nimic;
 *  2. ce înseamnă fiecare simbol scris („+”, „x”, „-”, „÷”…): îl testează ca ADUNARE (n → c+a·n)
 *     și ca ÎNMULȚIRE (n → c·n^b) și păstrează explicația care prezice mai bine;
 *  3. cât de repede vin lucrurile spre mine și cât de repede mă pot muta;
 *  4. cât de departe să privească înainte (alege singur, după rezultatele nivelurilor).
 * Apoi alege poziția cu cel mai bun viitor prezis.
 */
class MarixRunner(private val rnd: Random = Random(7)) {

    // ------------------------------------------------------------------ cunoștințe învățate
    class ThingStat(var n: Int = 0, var mean: Double = 0.0)

    class OpModel {
        var n = 0
        var sDn = 0.0; var sNn = 0.0          // adunare: Δ ≈ a·n
        var sLl = 0.0; var sLL = 0.0          // înmulțire: ln(c'/c) ≈ b·ln n
        var errAdd = 0.0; var errMul = 0.0    // erori de predicție (în spațiul logaritmic), înainte de fiecare actualizare
        /** situațiile în care semnul mi-a luat TOT (înainte, n): rezultatul real e „tăiat” la 0, nu-l folosim la potrivire */
        val zeroed = ArrayList<Pair<Int, Int>>()
        val a get() = if (sNn > 0) sDn / sNn else 0.0
        val b get() = if (sLL > 0) sLl / sLL else 0.0
        val multiplicative get() = n >= 2 && errMul < errAdd
        fun predictLog(c: Double, nn: Int): Double {
            // a mai murit toată armata într-o situație cel puțin la fel de bună => pericol de moarte
            if (zeroed.any { (b0, n0) -> nn.toDouble() / max(1.0, c) >= n0.toDouble() / max(1, b0) }) return -3.0
            val add = ln(max(1.0, c + a * nn) / c)
            val mul = b * ln(max(1.0, nn.toDouble()))
            return if (n == 0) 0.0 else if (multiplicative) mul else add
        }
    }

    /** Pentru fiecare tip de lucru (culoare): efectul învățat, în ln(număr) pe SECUNDĂ de contact. */
    val things = HashMap<String, ThingStat>()   // n = secunde de contact văzute (×10), mean = efect/secundă

    // regresie (ridge) pe contacte: schimbarea numărului într-un interval de 0,3 s =
    //   Σ_tip Σ_întârziere (w_atingere · atingeri + w_durată · secunde de contact)  — desparte cauzele amestecate
    //   și nu contează cât întârzie citirea numărului (0 – 0,6 s)
    companion object { const val MAXT = 12; const val LAGS = 3; const val NF = MAXT * 2 * LAGS; const val SLOT_MS = 300L }
    private val typeIndex = LinkedHashMap<String, Int>()
    private val A = Array(NF) { DoubleArray(NF) }
    private val B = DoubleArray(NF)
    private val expTotal = DoubleArray(MAXT)
    private var wts = DoubleArray(NF)
    private class Slot(val end: Long, val e: DoubleArray, val on: DoubleArray, val count: Int?, val sign: Boolean)
    private val slots = ArrayDeque<Slot>()
    private var curE = DoubleArray(MAXT)
    private var curOn = DoubleArray(MAXT)
    private var inContact: Set<String> = emptySet()
    private fun fOn(t: Int, lag: Int) = (lag * MAXT + t) * 2
    private fun fDur(t: Int, lag: Int) = (lag * MAXT + t) * 2 + 1
    /** efectul unei atingeri (ln) și efectul pe secundă de contact, însumate peste întârzieri */
    private fun onsetW(t: Int) = (0 until LAGS).sumOf { wts[fOn(t, it)] }
    private fun durW(t: Int) = (0 until LAGS).sumOf { wts[fDur(t, it)] }
    private var slotStart = 0L
    private var curSign = false
    val ops = HashMap<Char, OpModel>()
    var descent = 0.30          // cât de repede coboară lucrurile spre mine (ecrane/s)
    var lateral = 0.50          // cât de repede mă pot muta stânga-dreapta (ecrane/s)
    var levels = 0
        private set

    // orizontul (cât de departe privesc) — ales de un „bandit” după rezultatele nivelurilor
    val horizons = doubleArrayOf(0.20, 0.30, 0.45)
    private val hN = IntArray(horizons.size)
    private val hSum = DoubleArray(horizons.size)
    private var hCur = 1

    // ------------------------------------------------------------------ memoria de scurtă durată
    private class Touch(val time: Long, val sign: SignToken, val before: Int, val stableFor: Long) {
        val exp = DoubleArray(MAXT)   // contactele din timpul așteptării (le scădem efectul)
        val on = DoubleArray(MAXT)
    }
    private val pendingTouches = ArrayList<Touch>()
    private val recentKeys = HashMap<String, Long>()
    private var lastRawCount: Int? = null
    private var sameReads = 0
    private var stableCount: Int? = null
    private var stableAt = 0L
    private var levelBest = 0
    private var prev: RunnerObs? = null
    private var target = 0.5f
    private var targetScore = 0.0
    private var targetSince = 0L
    private var exploreUntil = 0L
    private var lastReason = ""
    val lessons = ArrayList<String>()

    private fun key(t: SeenThing) = t.type

    // ------------------------------------------------------------------ pasul principal
    fun step(raw: RunnerObs): RunnerPlan {
        // semnele citite acum câteva sute de ms au coborât între timp: le mutăm unde sunt probabil acum
        val o = if (raw.signs.none { it.ageMs > 0 }) raw else
            raw.copy(signs = raw.signs.map { it.copy(y = it.y + (descent * it.ageMs / 1000.0).toFloat(), ageMs = 0) })
        // numărul meu: îl credem doar dacă e citit la fel de două ori la rând
        if (o.count != null) {
            // un salt uriaș (×8) e probabil o citire greșită: îl credem doar după 3 citiri la fel
            val sc = stableCount
            val jump = sc != null && sc > 0 && (o.count > sc * 8 || o.count * 8 < sc)
            sameReads = if (o.count == lastRawCount) sameReads + 1 else 1
            if (o.count == lastRawCount && o.count >= 0 && (!jump || sameReads >= 3)) {
                if (stableCount != o.count) { stableCount = o.count; stableAt = o.time }
                levelBest = max(levelBest, o.count)
            }
            lastRawCount = o.count
        }
        learnSpeeds(o)
        val hit = detectAndResolveTouches(o)
        val plan = choose(o)
        prev = o
        return if (hit != null) plan.copy(hit = true, hitText = hit) else plan
    }

    /** Lucrurile care poartă un semn („+20” scris pe o poartă) = semne, nu obiecte. */
    private fun carrierOf(o: RunnerObs, s: SignToken): SeenThing? =
        o.things.filter { s.x in it.xL - 0.02f..it.xR + 0.02f && s.y in it.yT - 0.04f..it.yB + 0.04f }
            .minByOrNull { it.xR - it.xL }

    private fun signSpan(o: RunnerObs, s: SignToken): Pair<Float, Float> {
        val c = carrierOf(o, s)
        return if (c != null) c.xL to c.xR else (s.x - 0.12f) to (s.x + 0.12f)
    }

    // ------------------------------------------------------------------ învățare
    private fun idx(type: String): Int? = typeIndex[type] ?: if (typeIndex.size < MAXT) typeIndex.size.also { typeIndex[type] = it } else null

    /** Lucrurile cu care sunt în contact acum (se suprapun cu mine). */
    private fun contacts(o: RunnerObs, carriers: Set<SeenThing>): Set<String> {
        val l = o.selfX - o.selfHalfW * 0.8f; val r = o.selfX + o.selfHalfW * 0.8f
        return o.things.filter { it !in carriers && it.xR >= l && it.xL <= r && it.yB >= o.selfTop && it.yT <= o.selfBottom }
            .map { it.type }.toSet()
    }

    private fun detectAndResolveTouches(o: RunnerObs): String? {
        val before = stableCount
        val carriers = o.signs.mapNotNull { carrierOf(o, it) }.toSet()
        val dt = prev?.let { ((o.time - it.time) / 1000.0).coerceIn(0.0, 0.2) } ?: 0.0

        // 1. semne: trec printr-o singură poartă odată — cea în care intru cel mai mult, în momentul trecerii
        val zoneTop = o.selfTop - 0.005f; val zoneBot = o.selfTop + 0.05f
        val l = o.selfX - o.selfHalfW * 0.8f; val r = o.selfX + o.selfHalfW * 0.8f
        var bestSign: SignToken? = null
        var bestOv = 0f
        for (s in o.signs) {
            val sy = carrierOf(o, s)?.yB ?: (s.y + 0.03f)
            if (sy !in zoneTop..zoneBot) continue
            val span = signSpan(o, s)
            val ov = min(span.second, r) - max(span.first, l)
            if (ov > bestOv) { bestOv = ov; bestSign = s }
        }
        if (bestSign != null && (recentKeys["sign"] ?: 0L) <= o.time - 700) {
            recentKeys["sign"] = o.time
            curSign = true
            if (before != null) pendingTouches += Touch(o.time, bestSign, before, o.time - stableAt)
        }

        // un semn aproape de mine (chiar dacă nu l-am văzut trecând) => schimbarea numărului poate veni de la el
        if (o.signs.any { it.y in o.selfTop - 0.2f..o.selfBottom }) curSign = true
        // 2. contactul cu lucrurile: atingeri noi + secunde de contact
        val now = contacts(o, carriers)
        for (t in now) {
            val i = idx(t) ?: continue
            curE[i] += dt
            if (t !in inContact) { curOn[i] += 1.0; for (pt in pendingTouches) pt.on[i] += 1.0 }
            for (pt in pendingTouches) pt.exp[i] += dt
        }
        inContact = now

        // 3. la fiecare 0,3 s: un exemplu pentru regresie (cu 0,3 s întârziere pentru citirea numărului)
        var hit: String? = null
        if (slotStart == 0L) slotStart = o.time
        if (o.time - slotStart >= SLOT_MS) {
            slots.addLast(Slot(o.time, curE, curOn, stableCount, curSign))
            if (slots.size > 4) slots.removeFirst()
            curE = DoubleArray(MAXT); curOn = DoubleArray(MAXT); curSign = false; slotStart = o.time
            hit = learnFromSlots()
        }

        // 4. semnele: după 0,9 s vedem efectul
        val after = stableCount ?: return hit
        val due = pendingTouches.filter { o.time - it.time >= 900 }
        pendingTouches.removeAll(due)
        for (t in due) {
            val m = ops.getOrPut(t.sign.sym) { OpModel() }
            // scădem ce au făcut lucrurile atinse între timp (dacă știm)
            var adj = 0.0
            for (i in 0 until MAXT) adj += onsetW(i) * t.on[i] + durW(i) * t.exp[i]
            val L = ln(max(1, after).toDouble() / max(1, t.before)) - adj
            // învățăm doar din treceri curate: număr stabil înainte, schimbare plauzibilă
            if (t.before > 0 && t.stableFor >= 350 && abs(L) < ln(40.0)) learnOp(m, t.sign, t.before, if (after <= 0) 0 else max(1, (t.before * exp(L)).toInt()))
        }
        if (lessons.size > 30) lessons.removeAt(0)
        return hit
    }

    private fun learnFromSlots(): String? {
        if (slots.size < 4) return null
        val s1 = slots[1]; val s2 = slots[2]; val s3 = slots[3]
        // schimbarea numărului în ultimul interval (s3) vine din contactele din s3, s2 sau s1 (întârziere 0 / 0,3 / 0,6 s)
        if (s1.sign || s2.sign || s3.sign) return null
        val c2 = s2.count ?: return null; val c3 = s3.count ?: return null
        if (c2 <= 0) return null
        val L = ln(max(1, c3).toDouble() / c2)
        if (abs(L) > ln(10.0)) return null // citire greșită
        val x = DoubleArray(NF)
        for ((lag, sl) in listOf(s3, s2, s1).withIndex()) for (t in 0 until MAXT) {
            x[fOn(t, lag)] = sl.on[t]; x[fDur(t, lag)] = sl.e[t]
        }
        if (x.all { it == 0.0 } && L == 0.0) return null
        val nz = x.indices.filter { x[it] != 0.0 }
        for (i in 0 until NF) { B[i] *= 0.998; for (j in 0 until NF) A[i][j] *= 0.998 }
        for (i in nz) { B[i] += x[i] * L; for (j in nz) A[i][j] += x[i] * x[j] }
        for (t in 0 until MAXT) expTotal[t] += s3.e[t]
        wts = solve()
        refreshStats()
        if (L < -0.2) {
            val worst = typeIndex.entries.filter { (s3.e[it.value] + s2.e[it.value] + s1.e[it.value]) > 0 }
                .minByOrNull { perPass(it.value, 0.6) }
            if (worst != null && perPass(worst.value, 0.6) < -0.1) {
                val tn = thingName(worst.key)
                val st = things[worst.key]!!
                if (st.n in 30..34) lessons += "„$tn”: ${verdict(st.mean)} (după ${st.n / 10} s de contact)."
                return "am pierdut ${((1 - exp(L)) * 100).toInt()}% (contact cu „$tn”)"
            }
        }
        return null
    }

    private fun perPass(t: Int, passSec: Double) = onsetW(t) + durW(t) * passSec

    private fun refreshStats() {
        for ((t, i) in typeIndex) things.getOrPut(t) { ThingStat() }.apply { n = (expTotal[i] * 10).toInt(); mean = perPass(i, 0.6) }
    }

    /** (A + λI) w = B, eliminare Gauss. */
    private fun solve(): DoubleArray {
        val act = (0 until NF).filter { A[it][it] > 1e-9 }   // doar trăsăturile întâlnite
        val n = act.size
        if (n == 0) return DoubleArray(NF)
        val m = Array(n) { i -> DoubleArray(n + 1) { j -> if (j == n) B[act[i]] else A[act[i]][act[j]] + if (i == j) 0.05 else 0.0 } }
        for (c in 0 until n) {
            var p = c
            for (r in c + 1 until n) if (abs(m[r][c]) > abs(m[p][c])) p = r
            val tmp = m[c]; m[c] = m[p]; m[p] = tmp
            val d = m[c][c]
            if (abs(d) < 1e-12) continue
            for (r in 0 until n) if (r != c) {
                val f = m[r][c] / d
                if (f != 0.0) for (k in c..n) m[r][k] -= f * m[c][k]
            }
        }
        val out = DoubleArray(NF)
        for (i in 0 until n) if (abs(m[i][i]) > 1e-12) out[act[i]] = m[i][n] / m[i][i]
        return out
    }

    private fun learnOp(m: OpModel, s: SignToken, before: Int, after: Int) {
        val c = before.toDouble()
        val L = ln(max(1, after).toDouble() / c)
        if (after <= 0) {
            m.zeroed += before to s.n
            if (m.zeroed.size > 20) m.zeroed.removeAt(0)
            lessons += "Semnul „${s.sym}${s.n}” mi-a luat TOATĂ armata (aveam $before) — țin minte."
            return
        }
        if (m.n > 0) { // eroarea fiecărei explicații ÎNAINTE să învețe din exemplul ăsta (test cinstit)
            val pa = ln(max(1.0, c + m.a * s.n) / c)
            val pm = m.b * ln(max(1.0, s.n.toDouble()))
            m.errAdd += (pa - L) * (pa - L)
            m.errMul += (pm - L) * (pm - L)
        }
        val d = (after - before).toDouble()
        m.sDn += d * s.n; m.sNn += s.n.toDouble() * s.n
        val lnN = ln(max(1.0, s.n.toDouble()))
        if (lnN > 0) { m.sLl += L * lnN; m.sLL += lnN * lnN }
        m.n++
        if (m.n == 3) lessons += "Semnul „${s.sym}”: ${opMeaning(s.sym, m)}"
    }

    private fun learnSpeeds(o: RunnerObs) {
        val p = prev ?: return
        val dt = (o.time - p.time) / 1000.0
        if (dt <= 0.005 || dt > 0.5) return
        // lucrurile: căutăm același tip, puțin mai jos, aproape pe orizontală
        for (t in o.things) {
            val m = p.things.filter { it.type == t.type && abs(it.cx - t.cx) < 0.05f && t.yB - it.yB in 0.002f..0.1f }
                .minByOrNull { abs(it.cx - t.cx) } ?: continue
            val v = (t.yB - m.yB) / dt
            if (v in 0.02..3.0) descent += 0.05 * (v - descent)
        }
        val vx = abs(o.selfX - p.selfX) / dt
        if (abs(target - p.selfX) > 0.12f && vx in 0.01..5.0) lateral += 0.08 * (vx - lateral)
        lateral = lateral.coerceIn(0.1, 3.0)
        descent = descent.coerceIn(0.03, 2.0)
    }

    // ------------------------------------------------------------------ decizia: unde să fiu
    private fun effectOfSign(s: SignToken, c: Double): Double {
        val m = ops[s.sym]
        val curiosity = 0.25 / (1 + (m?.n ?: 0))
        return (m?.predictLog(c, s.n) ?: 0.0) + curiosity
    }

    private fun effectOfThing(type: String, passSec: Double): Double {
        val i = typeIndex[type]
        val seen = if (i == null) 0.0 else expTotal[i]
        val curiosity = 0.08 / (1 + seen * 3)
        return (if (i == null) 0.0 else perPass(i, passSec)) + curiosity
    }

    /** Efectul învățat al trecerii printr-un lucru (ln al schimbării numărului), pentru teste/explicații. */
    fun thingEffect(type: String, passSec: Double = 0.6): Double = typeIndex[type]?.let { perPass(it, passSec) } ?: 0.0

    private fun choose(o: RunnerObs): RunnerPlan {
        val c = (stableCount ?: 10).toDouble().coerceAtLeast(1.0)
        val tau = horizons[hCur]
        val carriers = o.signs.mapNotNull { carrierOf(o, it) }.toSet()
        val margin = o.selfHalfW * 0.7f
        data class Item(val xL: Float, val xR: Float, val dist: Float, val eff: Double, val label: String)
        val items = ArrayList<Item>()
        for (s in o.signs) {
            val d = o.selfTop - (carrierOf(o, s)?.yB ?: s.y)
            if (d < -0.01f || d > 0.6f) continue
            val (a, b) = signSpan(o, s)
            items += Item(a, b, max(0f, d), effectOfSign(s, c), s.text)
        }
        for (t in o.things) {
            if (t in carriers) continue
            val d = o.selfTop - t.yB
            if (d < -0.01f || d > 0.6f) continue
            val pass = ((t.yB - t.yT) + (o.selfBottom - o.selfTop)) / descent
            items += Item(t.xL, t.xR, max(0f, d), effectOfThing(t.type, pass.coerceIn(0.1, 3.0)), thingName(t.type))
        }

        fun score(x: Float): Double {
            var s = -0.03 * abs(x - o.selfX)
            val travel = abs(x - o.selfX) / lateral
            for (it in items) {
                val ttc = it.dist / descent
                val p = if (travel < 1e-3) x else o.selfX + (x - o.selfX) * min(1.0, ttc / travel).toFloat()
                // un bonus contează doar dacă intru bine în el; un pericol contează și dacă doar îl ating
                val inside = if (it.eff >= 0) p >= it.xL + o.selfHalfW * 0.25f && p <= it.xR - o.selfHalfW * 0.25f
                else p >= it.xL - margin && p <= it.xR + margin
                if (inside) s += it.eff * exp(-it.dist / tau)
            }
            return s
        }

        val lanes = (0..12).map { 0.08f + it * (0.84f / 12f) }
        val scored = lanes.map { it to score(it) }
        val best = scored.maxByOrNull { it.second }!!
        val curScore = score(target)

        // explorare: la început, uneori încearcă altă poziție (ca să afle ce fac lucrurile)
        val eps = 0.2 / (1.0 + levels / 3.0)
        if (o.time >= exploreUntil && items.isNotEmpty() && rnd.nextDouble() < eps * 0.05) {
            val safe = scored.filter { it.second >= best.second - 0.3 }.map { it.first }   // explorez doar printre variantele sigure
            target = safe[rnd.nextInt(safe.size)]
            exploreUntil = o.time + 700
            lastReason = "Explorez: încerc poziția ${(target * 100).toInt()}% ca să aflu ce se întâmplă."
            return RunnerPlan(target, lastReason)
        }
        if (o.time < exploreUntil) return RunnerPlan(target, lastReason)

        if (best.second > curScore + 0.02 || o.time - targetSince > 600) {
            if (abs(best.first - target) > 0.01f) targetSince = o.time
            target = best.first
            targetScore = best.second
        }
        val seen = items.filter { it.dist < 0.45f }.sortedBy { it.dist }.take(4)
        lastReason = buildString {
            append("Număr ${stableCount ?: "?"}. ")
            if (seen.isNotEmpty()) append(seen.joinToString(" · ") { "${it.label} ${signed(it.eff)}" }).append(". ")
            append("Merg la ${(target * 100).toInt()}% (privesc ${"%.2f".format(tau)}).")
        }
        return RunnerPlan(target, lastReason)
    }

    // ------------------------------------------------------------------ nivel terminat
    fun endLevel(won: Boolean) {
        val final = max(levelBest, stableCount ?: 0)
        val reward = if (won) ln(1.0 + final) else 0.0
        hN[hCur]++; hSum[hCur] += reward
        levels++
        levelBest = 0
        pendingTouches.clear()
        slots.clear(); curE = DoubleArray(MAXT); curOn = DoubleArray(MAXT); slotStart = 0L; inContact = emptySet()
        // următorul orizont: UCB
        val total = hN.sum().coerceAtLeast(1)
        var bi = 0; var bv = Double.NEGATIVE_INFINITY
        for (i in horizons.indices) {
            val v = if (hN[i] == 0) 1e9 else hSum[i] / hN[i] + 1.0 * sqrt(ln(total + 1.0) / hN[i])
            if (v > bv) { bv = v; bi = i }
        }
        hCur = bi
    }

    /** Recunoaște că a început alt nivel (numărul a revenit mic). */
    fun resetLevel() {
        levelBest = 0; stableCount = null; lastRawCount = null; pendingTouches.clear()
        exploreUntil = 0L; targetSince = 0L; prev = null; recentKeys.clear(); target = 0.5f
        slots.clear(); curE = DoubleArray(MAXT); curOn = DoubleArray(MAXT); slotStart = 0L; curSign = false; inContact = emptySet()
    }

    // ------------------------------------------------------------------ explicații (limbajul MARIX)
    fun thingName(type: String): String {
        val h = type.drop(1).takeWhile { it.isDigit() }.toIntOrNull() ?: return type
        val shape = when (type.lastOrNull()) { 'i' -> " înalt"; 'l' -> " lat"; else -> "" }
        return hueName(h * 30 + 8) + shape
    }

    private fun verdict(m: Double) = when {
        m < -0.15 -> "PERICOL (pierd ${((1 - exp(m)) * 100).toInt()}% la o trecere)"
        m > 0.15 -> "bun (+${((exp(m) - 1) * 100).toInt()}% la o trecere)"
        else -> "inofensiv"
    }

    fun opMeaning(sym: Char, m: OpModel): String = when {
        m.n == 0 -> "necunoscut"
        m.multiplicative && m.b > 0.3 -> "ÎNMULȚEȘTE cu numărul (c×n^${"%.2f".format(m.b)})"
        m.multiplicative && m.b < -0.3 -> "ÎMPARTE la număr (c×n^${"%.2f".format(m.b)})"
        !m.multiplicative && m.a > 0.3 -> "ADUNĂ numărul (c+${"%.2f".format(m.a)}·n)"
        !m.multiplicative && m.a < -0.3 -> "SCADE numărul (c${"%.2f".format(m.a)}·n)"
        else -> "nu schimbă mare lucru"
    }

    fun rules(): List<String> {
        val out = ArrayList<String>()
        for ((s, m) in ops.entries.sortedByDescending { it.value.n }) if (m.n > 0)
            out += "SEMN „$s N” → ${opMeaning(s, m)}   [${m.n} treceri]"
        for ((t, st) in things.entries.sortedBy { it.value.mean }) if (st.n >= 5)
            out += "LUCRU „${thingName(t)}” → ${verdict(st.mean)}   [${"%.1f".format(st.n / 10.0)} s de contact]"
        val tried = horizons.indices.filter { hN[it] > 0 }
        if (tried.isNotEmpty()) out += "PRIVESC ÎNAINTE ${"%.2f".format(horizons[hCur])} " +
            "(încercate: " + tried.joinToString { "${"%.2f".format(horizons[it])}→${"%.1f".format(hSum[it] / hN[it])}" } + ")"
        out += "VITEZE învățate: lucrurile vin cu ${"%.2f".format(descent)}/s, mă mut cu ${"%.2f".format(lateral)}/s"
        return out
    }

    fun summary(): String = "Corp: ${ops.size} semne înțelese · ${things.count { it.value.n >= 5 }} tipuri de lucruri cunoscute · $levels niveluri"

    // ------------------------------------------------------------------ memorie
    fun export(): String = buildString {
        append("RUN4\n")
        append("V\t$descent\t$lateral\t$levels\t$hCur\n")
        append("H\t${hN.joinToString(",")}\t${hSum.joinToString(",")}\n")
        for ((t, i) in typeIndex) append("Y\t$t\t$i\t${expTotal[i]}\n")
        for (f in 0 until NF) if (A[f][f] > 1e-9) append("F\t$f\t${B[f]}\t${A[f].joinToString(",")}\n")
        for ((c, m) in ops) append("O\t${c.code}\t${m.n}\t${m.sDn}\t${m.sNn}\t${m.sLl}\t${m.sLL}\t${m.errAdd}\t${m.errMul}\t" +
            m.zeroed.joinToString(";") { "${it.first}:${it.second}" } + "\n")
    }

    fun import(text: String) {
        val lines = text.lines()
        if (lines.firstOrNull() != "RUN4") return
        for (l in lines.drop(1)) {
            val p = l.split('\t')
            when (p[0]) {
                "V" -> { descent = p[1].toDouble(); lateral = p[2].toDouble(); levels = p[3].toInt(); hCur = p[4].toInt().coerceIn(0, horizons.size - 1) }
                "H" -> {
                    p[1].split(',').forEachIndexed { i, v -> if (i < hN.size) hN[i] = v.toInt() }
                    p[2].split(',').forEachIndexed { i, v -> if (i < hSum.size) hSum[i] = v.toDouble() }
                }
                "Y" -> { val i = p[2].toInt(); if (i in 0 until MAXT) { typeIndex[p[1]] = i; expTotal[i] = p[3].toDouble() } }
                "F" -> {
                    val f = p[1].toInt()
                    if (f in 0 until NF) { B[f] = p[2].toDouble(); p[3].split(',').forEachIndexed { j, v -> if (j < NF) A[f][j] = v.toDouble() } }
                }
                "O" -> ops[p[1].toInt().toChar()] = OpModel().apply {
                    n = p[2].toInt(); sDn = p[3].toDouble(); sNn = p[4].toDouble(); sLl = p[5].toDouble()
                    sLL = p[6].toDouble(); errAdd = p[7].toDouble(); errMul = p[8].toDouble()
                    if (p.size > 9 && p[9].isNotEmpty()) for (z in p[9].split(';')) {
                        val q = z.split(':'); if (q.size == 2) zeroed += q[0].toInt() to q[1].toInt()
                    }
                }
            }
        }
        wts = solve()
        refreshStats()
    }
}
