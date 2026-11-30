package ro.aigaming.agent.marix

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

/** Un lucru văzut pe ecran (coordonate 0..1). [type] = culoare + formă, ex. „c9i” (mov, înalt). */
data class SeenThing(val type: String, val xL: Float, val xR: Float, val yT: Float, val yB: Float, val num: Int? = null) {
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

    /**
     * Ce înseamnă un semn. MARIX compară mai multe IPOTEZE și o alege pe cea care explică cel mai bine ce a văzut,
     * preferând-o pe cea mai SIMPLĂ (briciul lui Occam): „adună n”, „scade n”, „înmulțește cu n”, „împarte la n”,
     * „nu face nimic” — sau, dacă niciuna nu se potrivește, o formulă cu parametru liber (penalizată ușor).
     */
    class OpModel {
        /** exemple curate: (înainte, n, după) */
        val samples = ArrayList<Triple<Int, Int, Int>>()
        /** situațiile în care semnul mi-a luat TOT (înainte, n): rezultatul real e „tăiat” la 0, nu-l folosim la potrivire */
        val zeroed = ArrayList<Pair<Int, Int>>()
        var hyp = -1          // ipoteza aleasă
            private set
        var a = 0.0           // parametrul ipotezei aditive libere
            private set
        var b = 0.0           // parametrul ipotezei multiplicative libere
            private set
        val n get() = samples.size
        /** ce spune cartea despre semnul ăsta (-1 = nimic) — punct de pornire, experiența îl poate contrazice */
        var bookHyp = -1
        val multiplicative get() = hyp in listOf(H_MUL, H_DIV, H_MUL_FREE)

        companion object {
            const val H_NONE = 0; const val H_ADD = 1; const val H_SUB = 2; const val H_MUL = 3; const val H_DIV = 4
            const val H_ADD_FREE = 5; const val H_MUL_FREE = 6
            val NAMES = mapOf(H_NONE to "nu schimbă nimic", H_ADD to "ADUNĂ numărul (c+n)", H_SUB to "SCADE numărul (c−n)",
                H_MUL to "ÎNMULȚEȘTE cu numărul (c×n)", H_DIV to "ÎMPARTE la număr (c÷n)")
        }

        private fun predH(h: Int, c: Double, nn: Int): Double {
            val ln1 = { v: Double -> ln(max(1.0, v) / c) }
            return when (h) {
                H_NONE -> 0.0
                H_ADD -> ln1(c + nn)
                H_SUB -> ln1(c - nn)
                H_MUL -> ln1(c * nn)
                H_DIV -> ln1(c / max(1, nn))
                H_ADD_FREE -> ln1(c + a * nn)
                else -> b * ln(max(1.0, nn.toDouble()))
            }
        }

        /** predicția unei ipoteze anume (de ex. cea din carte) */
        fun predictWith(h: Int, c: Double, nn: Int): Double = predH(h, c, nn)

        /** știu sigur că semnul ăsta CREȘTE numărul (adună / înmulțește, din destule treceri) */
        fun surelyIncreases(): Boolean = samples.size >= 5 &&
            (hyp == H_ADD || hyp == H_MUL || (hyp == H_ADD_FREE && a > 0.2) || (hyp == H_MUL_FREE && b > 0.2))

        fun predictLog(c: Double, nn: Int): Double {
            // a mai murit toată armata într-o situație cel puțin la fel de bună => pericol de moarte
            // (dar nu un semn despre care știu sigur că mă CREȘTE: moartea de atunci a avut altă cauză)
            if (!surelyIncreases() && zeroed.any { (b0, n0) -> nn.toDouble() / max(1.0, c) >= n0.toDouble() / max(1, b0) }) return -3.0
            return if (hyp < 0) 0.0 else predH(hyp, c, nn)
        }

        fun add(before: Int, nn: Int, after: Int) {
            samples += Triple(before, nn, after)
            if (samples.size > 40) samples.removeAt(0)
            refit()
        }

        fun refit() {
            if (samples.isEmpty()) { hyp = bookHyp; return }
            var sDn = 0.0; var sNn = 0.0; var sLl = 0.0; var sLL = 0.0
            for ((c, nn, af) in samples) {
                sDn += (af - c).toDouble() * nn; sNn += nn.toDouble() * nn
                val L = ln(max(1, af).toDouble() / c); val lnN = ln(max(1.0, nn.toDouble()))
                sLl += L * lnN; sLL += lnN * lnN
            }
            a = if (sNn > 0) sDn / sNn else 0.0
            b = if (sLL > 0) sLl / sLL else 0.0
            var best = H_NONE; var bestScore = Double.MAX_VALUE
            for (h in H_NONE..H_MUL_FREE) {
                var sse = 0.0
                for ((c, nn, af) in samples) {
                    val e = predH(h, c.toDouble(), nn) - ln(max(1, af).toDouble() / c)
                    sse += min(e * e, 1.0)   // o trecere citită/atribuită greșit nu poate răsturna singură o explicație
                }
                val score = sse + (if (h >= H_ADD_FREE) 0.15 else 0.0) -   // formulele libere „costă” (Occam)
                    (if (h == bookHyp) 0.3 + 2.0 / (samples.size + 1) else 0.0)  // cartea: avantaj mare la început (o singură
                                                                                  // trecere citită greșit n-o poate răsturna), mic după multe dovezi
                if (score < bestScore) { bestScore = score; best = h }
            }
            hyp = best
        }

        fun meaning(): String = when {
            hyp < 0 -> "necunoscut"
            samples.isEmpty() && hyp == bookHyp -> NAMES[hyp]!! + " (din carte, încă neverificat)"
            hyp == H_ADD_FREE -> "${if (a >= 0) "adună" else "scade"} aproximativ ${"%.2f".format(abs(a))}·n"
            hyp == H_MUL_FREE -> "${if (b >= 0) "înmulțește" else "împarte"} aproximativ (c×n^${"%.2f".format(b)})"
            else -> NAMES[hyp]!!
        }
    }

    /** Pentru fiecare tip de lucru (culoare): efectul învățat, în ln(număr) pe SECUNDĂ de contact. */
    val things = HashMap<String, ThingStat>()   // n = secunde de contact văzute (×10), mean = efect/secundă

    // regresie (ridge) pe contacte: schimbarea numărului într-un interval de 0,3 s =
    //   Σ_tip Σ_întârziere (w_atingere · atingeri + w_durată · secunde de contact)  — desparte cauzele amestecate
    //   și nu contează cât întârzie citirea numărului (0 – 0,6 s)
    companion object { const val NUM_SIGN = '•'; const val MAXT = 24; const val LAGS = 5; const val NF = MAXT * 2 * LAGS; const val SLOT_MS = 300L }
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

    // ---- EPISOADE DE CONTACT: câți oameni aveam ÎNAINTE să ating ceva și câți am DUPĂ ce am trecut de el.
    // E efectul total al trecerii (un singur număr pe tip de lucru) — mult mai sigur decât regresia pe intervale
    // de 0,3 s, unde o singură pierdere se „împrăștie” pe zeci de parametri și se pierde în zgomot.
    private class ContactEvent(val start: Long, val before: Int, val types: MutableSet<Int>, var lastContact: Long, var tainted: Boolean = false,
                               var num: Int? = null)
    private val openEvents = ArrayList<ContactEvent>()
    /** când am identificat ultima dată trecerea printr-o poartă */
    private var lastGateAt = 0L
    /** ultima poartă prin care am trecut: (semnul, când, câți aveam) — dacă imediat după s-a terminat nivelul, ea m-a omorât */
    private var lastCrossed: Triple<SignToken, Long, Int>? = null
    /** ultimul număr văzut pe un lucru atins (și când) */
    private var lastTouchedNum: Pair<Int, Long>? = null
    private var lastNumLesson: Pair<Int, Int>? = null
    private val evA = Array(MAXT) { DoubleArray(MAXT) }
    private val evB = DoubleArray(MAXT)
    private val evN = DoubleArray(MAXT)
    private var evW = DoubleArray(MAXT)
    var contactEvents = 0
        private set
    private fun fOn(t: Int, lag: Int) = (lag * MAXT + t) * 2
    private fun fDur(t: Int, lag: Int) = (lag * MAXT + t) * 2 + 1
    /** efectul unei atingeri (ln) și efectul pe secundă de contact, însumate peste întârzieri */
    private fun onsetW(t: Int) = (0 until LAGS).sumOf { wts[fOn(t, it)] }
    private fun durW(t: Int) = (0 until LAGS).sumOf { wts[fDur(t, it)] }
    private var slotStart = 0L
    private var curSign = false
    val ops = HashMap<Char, OpModel>()
    /** cartea din Biblioteca MARIX pentru jocul ăsta (dacă există) */
    var book: MarixBook? = null
        private set

    fun applyBook(b: MarixBook?) {
        book = b
        for ((sym, m) in ops) { m.bookHyp = b?.signs?.get(sym) ?: -1; m.refit() }
    }

    private fun op(sym: Char): OpModel = ops.getOrPut(sym) { OpModel().apply { bookHyp = book?.signs?.get(sym) ?: -1; refit() } }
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
    private var lastReadAt = 0L
    /** unde am văzut prima dată fiecare semn (timp, y) — o poartă vine spre mine de departe; un text „+40” care apare lângă mine nu */
    private val signSeen = HashMap<String, Pair<Long, Float>>()
    /** semnele văzute recent, cu ultima poziție — ca să aflu prin ce poartă am trecut ÎN MOMENTUL în care se schimbă numărul */
    private class SeenSign(val sign: SignToken, val firstT: Long, val firstY: Float, var lastT: Long, var lastY: Float, var lastX: Float, var used: Boolean = false)
    private val seenSigns = HashMap<String, SeenSign>()
    private var selfXNow = 0.5f
    /** de câte ori a refuzat să învețe din observații care nu se potrivesc (îndoială) */
    var doubts = 0
        private set
    private var residVar = 0.05   // variația obișnuită a erorilor de predicție pentru lucruri
    private var selfTopNow = 0.7f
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
    /** jurnal de depanare (pe telefon merge în logcat) */
    var log: ((String) -> Unit)? = null

    private fun key(t: SeenThing) = t.type

    // ------------------------------------------------------------------ pasul principal
    fun step(raw: RunnerObs): RunnerPlan {
        // semnele citite acum câteva sute de ms au coborât între timp: le mutăm unde sunt probabil acum
        val o = if (raw.signs.none { it.ageMs > 0 }) raw else
            raw.copy(signs = raw.signs.map { it.copy(y = it.y + (descent * it.ageMs / 1000.0).toFloat(), ageMs = 0) })
        selfXNow = o.selfX; selfTopNow = o.selfTop
        seenSigns.entries.removeAll { o.time - it.value.lastT > 2500 }
        for (s in o.signs) {
            val k = "${s.sym}${s.n}@${(s.x * 3).toInt()}"
            val e = seenSigns[k]
            if (e == null) seenSigns[k] = SeenSign(s, o.time, s.y, o.time, s.y, s.x)
            else { e.lastT = o.time; e.lastY = s.y; e.lastX = s.x }
        }
        // numărul meu: îl credem doar dacă e citit la fel de două ori la rând
        if (o.count != null) lastReadAt = o.time
        if (o.count != null) {
            // un salt uriaș (×8) e probabil o citire greșită: îl credem doar după 3 citiri la fel
            val sc = stableCount
            val jump = sc != null && sc > 0 && (o.count > sc * 8 || o.count * 8 < sc)
            sameReads = if (o.count == lastRawCount) sameReads + 1 else 1
            if (o.count == lastRawCount && o.count >= 0 && (!jump || sameReads >= 3)) {
                if (stableCount != o.count) {
                    log?.invoke("NUMĂR $stableCount → ${o.count}")
                    val c0 = stableCount
                    stableCount = o.count; stableAt = o.time
                    if (c0 != null) onCountChange(c0, o.count, o.time)
                }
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
        signSeen.entries.removeAll { o.time - it.value.first > 4000 }
        for (s in o.signs) signSeen.putIfAbsent("${s.sym}${s.n}", o.time to s.y)
        for (s in o.signs) {
            val first = signSeen["${s.sym}${s.n}"]!!
            if (o.time - first.first < 300 || s.y - first.second < 0.08f) continue   // n-a venit spre mine: nu e o poartă
            val sy = carrierOf(o, s)?.yB ?: (s.y + 0.03f)
            if (sy !in zoneTop..zoneBot) continue
            val span = signSpan(o, s)
            val ov = min(span.second, r) - max(span.first, l)
            if (ov > bestOv) { bestOv = ov; bestSign = s }
        }
        if (bestSign != null) { curSign = true; lastGateAt = o.time; lastCrossed = Triple(bestSign, o.time, stableCount ?: 0) }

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
        val freshTouch = now - inContact
        inContact = now
        // un lucru CU NUMĂR atins acum (mulțime dușmană, turn): ce număr avea?
        val l2 = o.selfX - o.selfHalfW * 0.8f; val r2 = o.selfX + o.selfHalfW * 0.8f
        val touchedNum = o.things.filter { it.num != null && it.xR >= l2 && it.xL <= r2 && it.yB >= o.selfTop - 0.03f && it.yT <= o.selfBottom }
            .maxOfOrNull { it.num!! }
        if (touchedNum != null) lastTouchedNum = touchedNum to o.time
        trackEvent(o, now, freshTouch)

        // 3. la fiecare 0,3 s: un exemplu pentru regresie (cu 0,3 s întârziere pentru citirea numărului)
        var hit: String? = null
        if (slotStart == 0L) slotStart = o.time
        if (o.time - slotStart >= SLOT_MS) {
            // numărul contează doar dacă l-am citit PROASPĂT în intervalul ăsta (în lupte bula e acoperită: altfel aș folosi
            // un număr „înghețat” și aș crede că lupta nu mă costă nimic)
            val fresh = o.time - lastReadAt <= SLOT_MS + 50
            slots.addLast(Slot(o.time, curE, curOn, if (fresh) stableCount else null, curSign))
            if (slots.size > LAGS + 1) slots.removeFirst()
            curE = DoubleArray(MAXT); curOn = DoubleArray(MAXT); curSign = false; slotStart = o.time
            hit = learnFromSlots()
        }

        // 4. semnele: după 0,9 s vedem efectul
        val after = stableCount ?: return hit
        val due = pendingTouches.filter { o.time - it.time >= 900 }
        pendingTouches.removeAll(due)
        for (t in due) {
            val m = op(t.sign.sym)
            // scădem ce au făcut lucrurile atinse între timp (dacă știm)
            var adj = 0.0
            for (i in 0 until MAXT) adj += onsetW(i) * t.on[i] + durW(i) * t.exp[i]
            val L = ln(max(1, after).toDouble() / max(1, t.before)) - adj
            // învățăm doar din treceri curate: număr stabil înainte, schimbare plauzibilă
            log?.invoke("REZULTAT „${t.sign.text}”: ${t.before} → $after (corecție lucruri ${"%.2f".format(adj)}, stabil ${t.stableFor} ms)")
            if (t.before > 0 && t.stableFor >= 350 && abs(L) < ln(40.0)) learnOp(m, t.sign, t.before, if (after <= 0) 0 else max(1, (t.before * exp(L)).toInt()))
        }
        if (lessons.size > 30) lessons.removeAt(0)
        return hit
    }

    private fun learnFromSlots(): String? {
        if (slots.size < LAGS + 1) return null
        val k = slots.size
        val s1 = slots[k - 3]; val s2 = slots[k - 2]; val s3 = slots[k - 1]
        // schimbarea numărului în ultimul interval (s3) vine din contactele de acum până la 1,5 s în urmă
        // (întârzierea citirii, dar și cauze mai vechi: „am luat rampa, apoi țepii nu m-au mai rănit”)
        if (s1.sign || s2.sign || s3.sign) return null
        val c2 = s2.count ?: return null; val c3 = s3.count ?: return null
        if (c2 <= 0) return null
        val L = ln(max(1, c3).toDouble() / c2)
        if (abs(L) > ln(10.0)) return null // citire greșită
        val x = DoubleArray(NF)
        for ((lag, sl) in (0 until LAGS).map { slots[k - 1 - it] }.withIndex()) for (t in 0 until MAXT) {
            x[fOn(t, lag)] = sl.on[t]; x[fDur(t, lag)] = sl.e[t]
        }
        if (x.all { it == 0.0 } && L == 0.0) return null
        val nz = x.indices.filter { x[it] != 0.0 }
        // ÎNDOIALĂ: o observație mult în afara a ce prezic de obicei (citire greșită, cauză nevăzută) nu mă învață nimic
        val pred = nz.sumOf { wts[it] * x[it] }
        val resid = L - pred
        // ÎNDOIALĂ, dar fără „orbire”: o creștere neașteptată (fără poartă) e probabil o citire greșită => o ignor;
        // o PIERDERE mare cât ating ceva e plauzibilă (luptă, țepi) — n-o arunc (altfel n-aș afla niciodată că ceva
        // e periculos, dacă am apucat să cred că e inofensiv), ci o iau cu greutate limitată: dacă se repetă, mă convinge.
        val lim = max(3 * sqrt(residVar), 0.8)
        var Lu = L
        if (expTotal.sum() > 20 && abs(resid) > lim) {
            if (resid > 0 || nz.isEmpty()) { doubts++; return null }
            doubts++
            Lu = pred - lim
        }
        residVar += 0.02 * (min(resid * resid, 4 * lim * lim) - residVar)
        for (i in 0 until NF) { B[i] *= 0.998; for (j in 0 until NF) A[i][j] *= 0.998 }
        for (i in nz) { B[i] += x[i] * Lu; for (j in nz) A[i][j] += x[i] * x[j] }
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

    private fun trackEvent(o: RunnerObs, now: Set<String>, fresh: Set<String>) {
        // un episod începe la fiecare atingere NOUĂ (dacă știu proaspăt câți sunt) și se încheie după ~1,6 s,
        // când citesc din nou numărul: ce am atins în prima secundă e „vinovat” de diferență
        val ids = now.mapNotNull { idx(it) }
        val newIds = fresh.mapNotNull { idx(it) }
        val sc0 = stableCount
        if (newIds.isNotEmpty() && sc0 != null && sc0 > 0 && o.time - lastReadAt < 600) {
            val recent = openEvents.lastOrNull()?.takeIf { o.time - it.start < 400 }
            val num = lastTouchedNum?.takeIf { o.time - it.second < 500 }?.first
            if (recent != null) { recent.types += newIds; if (num != null) recent.num = max(recent.num ?: 0, num) }
            else if (openEvents.size < 6) openEvents += ContactEvent(o.time, sc0, newIds.toMutableSet(), o.time, num = num)
        }
        val iter = openEvents.iterator()
        while (iter.hasNext()) {
            val ev = iter.next()
            if (o.time - ev.start < 1000) {
                ev.types += ids
                lastTouchedNum?.takeIf { o.time - it.second < 300 }?.let { ev.num = max(ev.num ?: 0, it.first) }
            }
            if (o.time - lastGateAt < 1200 && lastGateAt >= ev.start - 300) ev.tainted = true   // a trecut și printr-o poartă
            if (o.time - ev.start > 3500) { iter.remove(); continue }                          // n-am mai citit numărul
            val sc = stableCount ?: continue
            if (o.time - ev.start < 1600 || o.time - lastReadAt > 300 || o.time - stableAt < 300) continue
            iter.remove()
            if (!ev.tainted) learnEvent(ev, sc)
        }
    }

    private fun learnEvent(ev: ContactEvent, after: Int) {
        val L = ln(max(1, after).toDouble() / ev.before).coerceIn(-ln(20.0), ln(3.0))
        val x = DoubleArray(MAXT); for (t in ev.types) x[t] = 1.0
        for (i in 0 until MAXT) { evB[i] *= 0.995; evN[i] *= 0.995; for (j in 0 until MAXT) evA[i][j] *= 0.995 }
        for (i in ev.types) { evB[i] += L; evN[i] += 1.0; for (j in ev.types) evA[i][j] += 1.0 }
        contactEvents++
        // un lucru cu număr: ce legătură e între numărul LUI și câți am pierdut eu? (învăț ca pe un semn: „•”)
        ev.num?.let { n ->
            // o singură lecție pe luptă (mai multe episoade suprapuse văd aceeași luptă)
            if (n > 0 && lastNumLesson != ev.before to n) {
                lastNumLesson = ev.before to n
                learnOp(op(NUM_SIGN), SignToken(NUM_SIGN, n, 0f, 0f, "•$n"), ev.before, max(0, after))
            }
        }
        evW = solveSmall(evA, evB, 0.5)
        refreshStats()
        log?.invoke("EPISOD: ${ev.types.joinToString { tn -> typeIndex.entries.firstOrNull { it.value == tn }?.let { thingName(it.key) } ?: "?" }}: ${ev.before} → $after (${"%+.2f".format(L)})")
    }

    private fun solveSmall(a: Array<DoubleArray>, b: DoubleArray, lambda: Double): DoubleArray {
        val act = (0 until MAXT).filter { a[it][it] > 1e-9 }
        val n = act.size; val out = DoubleArray(MAXT)
        if (n == 0) return out
        val m = Array(n) { i -> DoubleArray(n + 1) { j -> if (j == n) b[act[i]] else a[act[i]][act[j]] + if (i == j) lambda else 0.0 } }
        for (c in 0 until n) {
            var p = c; for (r in c + 1 until n) if (abs(m[r][c]) > abs(m[p][c])) p = r
            val tmp = m[c]; m[c] = m[p]; m[p] = tmp
            val d = m[c][c]; if (abs(d) < 1e-12) continue
            for (r in 0 until n) if (r != c) { val f = m[r][c] / d; if (f != 0.0) for (k in c..n) m[r][k] -= f * m[c][k] }
        }
        for (i in 0 until n) if (abs(m[i][i]) > 1e-12) out[act[i]] = m[i][n] / m[i][i]
        return out
    }

    /** Efectul unei treceri: din episoade (dacă am destule), altfel din regresia fină pe intervale. */
    private fun perPass(t: Int, passSec: Double): Double {
        val fine = onsetW(t) + durW(t) * passSec
        val w = evN[t] / (evN[t] + 3.0)
        return w * evW[t] + (1 - w) * fine
    }

    private fun refreshStats() {
        for ((t, i) in typeIndex) things.getOrPut(t) { ThingStat() }.apply { n = (expTotal[i] * 10).toInt(); mean = perPass(i, 0.6) }
    }

    /** (A + λI) w = B, eliminare Gauss. */
    private fun solve(): DoubleArray {
        val act = (0 until NF).filter { A[it][it] > 1e-9 }   // doar trăsăturile întâlnite
        val n = act.size
        if (n == 0) return DoubleArray(NF)
        val m = Array(n) { i -> DoubleArray(n + 1) { j -> if (j == n) B[act[i]] else A[act[i]][act[j]] + if (i == j) 0.3 else 0.0 } }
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

    /**
     * Numărul s-a schimbat. Dacă un rând de porți tocmai a ajuns lângă mine (venind de departe), am trecut prin
     * poarta din dreptul meu (pe orizontală — poziția orizontală a textului e precisă, cea verticală nu).
     */
    private fun onCountChange(c0: Int, c1: Int, t: Long) {
        if (c0 <= 0) return
        val cands = seenSigns.values.filter {
            // doar porțile ajunse chiar la mine (nu rândul următor, care încă vine)
            !it.used && t - it.lastT <= 900 && it.lastY >= selfTopNow - 0.08f && it.lastY - it.firstY >= 0.05f
        }
        if (cands.isEmpty()) return
        val newest = cands.maxOf { it.lastT }
        val row = cands.filter { it.lastT >= newest - 500 }
        var chosen = row.minByOrNull { abs(it.lastX - selfXNow) } ?: return
        row.forEach { it.used = true }
        // ÎNDOIALĂ: dacă știu deja bine ce face poarta aleasă și NU explică ce s-a întâmplat, verific celelalte
        val L = ln(max(1, c1).toDouble() / c0)
        // ce știu despre semn: din experiență (≥5 exemple) sau, până atunci, din carte
        fun err(sg: SeenSign): Double? {
            val m = op(sg.sign.sym)
            val p = when {
                m.n >= 5 -> m.predictLog(c0.toDouble(), sg.sign.n)
                m.bookHyp >= 0 -> m.predictWith(m.bookHyp, c0.toDouble(), sg.sign.n)
                else -> return null
            }
            // o poartă care știu că ADAUGĂ nu poate explica o SCĂDERE (și invers), oricât de mică e diferența
            if ((p > 0.05 && L < -0.05) || (p < -0.05 && L > 0.05)) return 9.0
            return abs(p - L)
        }
        val e0 = err(chosen)
        if (e0 != null && e0 > 0.4) {
            val alt = row.filter { it !== chosen }.mapNotNull { a -> err(a)?.let { a to it } }.minByOrNull { it.second }
            if (alt != null && alt.second < 0.25) {
                log?.invoke("ÎNDOIALĂ: „${chosen.sign.text}” nu explică $c0 → $c1; „${alt.first.sign.text}” da — corectez")
                chosen = alt.first
            } else {
                doubts++
                log?.invoke("ÎNDOIALĂ: nimic din rând nu explică $c0 → $c1 — nu e de la poartă (poate un obstacol)")
                return
            }
        }
        curSign = true
        lastGateAt = t
        val m = op(chosen.sign.sym)
        log?.invoke("POARTĂ „${chosen.sign.text}” (din ${row.joinToString { it.sign.text }}) la x=${"%.2f".format(selfXNow)}: $c0 → $c1")
        if (abs(ln(max(1, c1).toDouble() / c0)) < ln(40.0)) learnOp(m, chosen.sign, c0, c1)
    }

    private fun learnOp(m: OpModel, s: SignToken, before: Int, after: Int) {
        if (after <= 0) {
            m.zeroed += before to s.n
            if (m.zeroed.size > 20) m.zeroed.removeAt(0)
            lessons += "Semnul „${s.sym}${s.n}” mi-a luat TOATĂ armata (aveam $before) — țin minte."
            return
        }
        val old = m.meaning()
        m.add(before, s.n, after)
        if (m.meaning() != old && m.n >= 2) lessons += "Semnul „${s.sym}”: cred acum că ${m.meaning()} (din ${m.n} treceri)."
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
        val m = op(s.sym)
        val curiosity = if (m.bookHyp >= 0) 0.0 else 0.25 / (1 + m.n)
        return m.predictLog(c, s.n) + curiosity
    }

    private fun effectOfThing(type: String, passSec: Double): Double {
        // cartea spune direct ce face lucrul ăsta: nu mai ghicesc
        book?.thingEffect(type)?.let { return it }
        val i = typeIndex[type]
        val seen = if (i == null) 0.0 else expTotal[i]
        // un fel nou al unui lucru cunoscut („roșu cu număr”, „roșu lat”) pornește de la ce știu despre „roșu”:
        // seamănă până dovedește altceva (cum ar face un om: „tot roșu e, probabil tot periculos”)
        val base = baseType(type)
        val bi = if (base != type) typeIndex[base] else null
        if (bi != null && expTotal[bi] > 2.0) {
            val w = seen / (seen + 3.0)
            val own = if (i == null) 0.0 else perPass(i, passSec)
            return w * own + (1 - w) * min(perPass(bi, passSec), -0.15)
        }
        val b = book
        if (b != null && b.prudent) {
            // cartea: lucrurile necunoscute din drum sunt probabil obstacole — prudență până aflu sigur
            val w = seen / (seen + 2.0)
            return w * (if (i == null) 0.0 else perPass(i, passSec)) + (1 - w) * -0.15
        }
        val curiosity = 0.08 / (1 + seen * 3)
        return (if (i == null) 0.0 else perPass(i, passSec)) + curiosity
    }

    /** „c0ln” → „c0”, „g0n” → „g0”: culoarea fără formă / număr */
    private fun baseType(type: String): String = type.take(1) + type.drop(1).takeWhile { it.isDigit() }

    /** Efectul învățat al trecerii printr-un lucru (ln al schimbării numărului), pentru teste/explicații. */
    fun thingEffect(type: String, passSec: Double = 0.6): Double = typeIndex[type]?.let { perPass(it, passSec) } ?: 0.0

    /** ce crede MARIX ACUM despre un lucru (carte + experiență) — pentru „ochii lui MARIX” */
    fun believedEffect(type: String, num: Int?): Double {
        val c = (stableCount ?: 10).toDouble().coerceAtLeast(1.0)
        val base = effectOfThing(type, 0.6)
        if (num == null) return base
        if (book?.thingEffect(type)?.let { it >= 0 } == true) return base
        return op(NUM_SIGN).predictLog(c, num)
    }
    fun believedSign(s: SignToken): Double = effectOfSign(s, (stableCount ?: 10).toDouble().coerceAtLeast(1.0))

    /** Viteza laterală a unui lucru (ecrane/s), din cadrul anterior: același tip, aproape, puțin mai jos. */
    private fun lateralSpeed(o: RunnerObs, t: SeenThing): Double {
        val p = prev ?: return 0.0
        val dt = (o.time - p.time) / 1000.0
        if (dt <= 0.01 || dt > 0.4) return 0.0
        val m = p.things.filter { it.type == t.type && abs(it.cx - t.cx) < 0.08f && t.yB - it.yB in -0.01f..0.1f && abs((it.xR - it.xL) - (t.xR - t.xL)) < 0.06f }
            .minByOrNull { abs(it.cx - t.cx) } ?: return 0.0
        val v = (t.cx - m.cx) / dt
        return if (abs(v) < 0.05) 0.0 else v.coerceIn(-1.0, 1.0)
    }

    /** ultimul plan, pe larg (pentru depanare) */
    var debugPlan = ""
    private fun choose(o: RunnerObs): RunnerPlan {
        val c = (stableCount ?: 10).toDouble().coerceAtLeast(1.0)
        val tau = horizons[hCur]
        val carriers = o.signs.mapNotNull { carrierOf(o, it) }.toSet()
        val margin = o.selfHalfW * 1.05f + 0.015f   // toată mulțimea trebuie să treacă pe lângă (nu doar centrul)
        // un lucru de pe drum: un semn (efectul depinde de câți am ATUNCI), un lucru cu număr, sau un lucru oarecare
        class Item(val xL: Float, val xR: Float, val dist: Float, val label: String, val sign: SignToken? = null,
                   val num: Int? = null, val fixed: Double = 0.0, val label0: String = "") {
            fun eff(cc: Double): Double = when {
                sign != null -> effectOfSign(sign, cc)
                // un lucru cu număr: lupta mă costă cât are el (cartea / experiența), nu „un pericol oarecare”
                num != null && book?.thingEffect(label0) != null -> if (fixed >= 0) fixed else op(NUM_SIGN).predictLog(cc, num)
                num != null && op(NUM_SIGN).let { it.n >= 3 || it.bookHyp >= 0 || it.zeroed.isNotEmpty() } ->
                    min(fixed, op(NUM_SIGN).predictLog(cc, num))   // ce știu despre numărul de pe el
                else -> fixed
            }
        }
        val items = ArrayList<Item>()
        for (s in o.signs) {
            val d = o.selfTop - (carrierOf(o, s)?.yB ?: s.y)
            if (d < -0.01f || d > 0.9f) continue
            val (a, b) = signSpan(o, s)
            items += Item(a, b, max(0f, d), s.text, sign = s)
        }
        for (t in o.things) {
            if (t in carriers) continue
            val d = o.selfTop - t.yB
            // ce mă atinge ACUM (a trecut de vârful meu, dar încă e în dreptul meu) contează și el: altfel mă mut în el
            if (d > 0.9f || t.yT > o.selfBottom) continue
            val pass = ((t.yB - t.yT) + (o.selfBottom - o.selfTop)) / descent
            val eff = effectOfThing(t.type, pass.coerceIn(0.1, 3.0))
            // lucrurile care se MIȘCĂ stânga-dreapta: unde vor fi când ajung la ele?
            val vx = lateralSpeed(o, t)
            val shift = (vx * (max(0f, d) / descent)).toFloat().coerceIn(-0.3f, 0.3f)
            val name = thingName(t.type) + (t.num?.let { " $it" } ?: "") + if (abs(shift) > 0.03f) " (se mișcă)" else ""
            // un lucru cu număr (mulțime, turn) lovește și în jurul lui (turnurile trag într-un cerc): îl socotesc mai lat
            val reach = if (t.num != null && eff < 0) 0.08f else 0f
            if (eff < 0 || t.num != null) // pericol: îl evit și unde e acum, și unde va fi
                items += Item(min(t.xL, t.xL + shift) - reach, max(t.xR, t.xR + shift) + reach, max(0f, d), name, num = t.num, fixed = eff, label0 = t.type)
            else items += Item(t.xL + shift, t.xR + shift, max(0f, d), name, fixed = eff, label0 = t.type)
        }

        // ---------------- PLANUL: tot drumul văzut, rând cu rând (nu doar ce e în fața mea)
        // stare = culoar; valoare = câți oameni prezic că am (ln) după rândul ăsta, mergând pe cel mai bun drum până acolo.
        // Mai mulți oameni sunt mereu mai buni pentru ce urmează (porți, lupte), deci „cel mai bun” pe culoar e exact.
        val lanes = (0..12).map { 0.08f + it * (0.84f / 12f) }
        val nL = lanes.size
        fun edgePen(x: Float): Double {
            if (book?.edgesDangerous != true) return 0.0
            val edge = abs(x - 0.5f) + o.selfHalfW
            var p = 0.0
            val soft = edge - 0.36f; if (soft > 0) p += 2.0 * soft
            val hard = edge - 0.44f; if (hard > 0) p += 12.0 * hard
            return p
        }
        fun hits(it: Item, x: Float): Boolean =
            if (it.sign != null || it.fixed >= 0 && it.num == null) x >= it.xL + o.selfHalfW * 0.25f && x <= it.xR - o.selfHalfW * 0.25f
            else x >= it.xL - margin && x <= it.xR + margin
        // rânduri: lucruri la aproape aceeași distanță
        val sorted = items.sortedBy { it.dist }
        val rows = ArrayList<MutableList<Item>>()
        for (it in sorted) if (rows.isEmpty() || it.dist - rows.last()[0].dist > 0.05f) rows += mutableListOf(it) else rows.last() += it
        val la = (book?.lossAversion ?: 1.0)
        var v = DoubleArray(nL) { i -> -0.03 * abs(lanes[i] - o.selfX) }    // valoarea drumului (mișcarea costă puțin)
        var lc = DoubleArray(nL)                                            // ln(câți prezic că am) pe drumul ăla
        val first = IntArray(nL) { it }
        val back = ArrayList<IntArray>()
        var tPrev = 0.0
        // de unde pot ajunge la primul rând: din poziția mea, cât timp am până ajunge rândul la mine
        for ((ri, row) in rows.withIndex()) {
            val t = row[0].dist / descent
            val reach = max((lateral * (t - tPrev)).toFloat() + 0.04f, if (ri == 0) 0.075f else 0f)
            val nv = DoubleArray(nL) { Double.NEGATIVE_INFINITY }
            val nlc = DoubleArray(nL)
            val nb = IntArray(nL)
            val nf = IntArray(nL)
            for (j in 0 until nL) {
                for (i in 0 until nL) {
                    val fromX = if (ri == 0) o.selfX else lanes[i]
                    if (ri == 0 && i != j) continue
                    if (abs(lanes[j] - fromX) > reach) continue
                    if (v[i] > nv[j]) { nv[j] = v[i]; nlc[j] = lc[i]; nb[j] = i; nf[j] = if (ri == 0) j else first[i] }
                }
                if (nv[j] == Double.NEGATIVE_INFINITY) continue
                // efectul rândului pe culoarul j, cu câți oameni prezic că am atunci
                val cc = c * exp(nlc[j].coerceIn(-10.0, 10.0))      // câți voi avea când ajung aici
                val w = exp(-row[0].dist / (2.5 * tau))          // ce e departe e mai nesigur (poziții, mișcare)
                var e = 0.0; var ev = 0.0
                // printr-un rând de porți treci prin cea din dreptul tău (nu te strecori printre ele);
                // aproape de granița dintre două porți nu știi sigur prin care treci => socotesc cea mai rea
                val gates = row.filter { it.sign != null }
                if (gates.isNotEmpty()) {
                    val x = lanes[j]; val m = o.selfHalfW * 0.3f
                    val near = gates.filter { x in it.xL - m..it.xR + m }
                    val gate = if (near.isNotEmpty()) near.minByOrNull { it.eff(cc) }
                        else if (x >= gates.minOf { it.xL } - 0.05f && x <= gates.maxOf { it.xR } + 0.05f) gates.minByOrNull { abs((it.xL + it.xR) / 2f - x) }
                        else null
                    if (gate != null) { val f = gate.eff(cc); e += f; ev += f }
                }
                // rampa (cartea: „RAMPĂ”): dacă am urcat pe ea puțin mai devreme pe culoarul ăsta, sar peste ce urmează
                val jumping = book?.rampTypes?.isNotEmpty() == true && rows.take(ri + 1).any { r2 ->
                    row[0].dist - r2[0].dist in 0f..0.3f && r2.any { r -> book!!.rampTypes.any { rt -> rt.matches(r.label0) } && lanes[j] in r.xL..r.xR }
                }
                for (it in row) if (it.sign == null && hits(it, lanes[j])) {
                    val f = it.eff(cc)
                    if (f < 0 && jumping && it.num == null) continue
                    e += f; ev += if (f < 0) f * la else f
                }
                nlc[j] += e
                nv[j] += ev * w - edgePen(lanes[j]) * 0.5
            }
            // primul rând: culoarul j e ales direct; dacă nu-l pot atinge, rămân unde pot
            back += nb; v = nv; lc = nlc; for (j in 0 until nL) first[j] = nf[j]; tPrev = t
        }
        val score = DoubleArray(nL) { j -> if (v[j] == Double.NEGATIVE_INFINITY) Double.NEGATIVE_INFINITY else v[j] - edgePen(lanes[j]) }
        if (rows.isEmpty()) for (j in 0 until nL) score[j] = -0.03 * abs(lanes[j] - o.selfX) - edgePen(lanes[j])
        // cel mai bun drum: țintesc culoarul lui de la primul rând (acolo trebuie să fiu primul)
        val bestEnd = score.indices.maxByOrNull { score[it] }!!
        val goalLane = if (rows.isEmpty()) bestEnd else first[bestEnd]
        val pathScore = score[bestEnd]
        // drumul ales, pentru explicație
        val path = IntArray(rows.size)
        if (rows.isNotEmpty()) { var j = bestEnd; for (ri in rows.indices.reversed()) { path[ri] = j; j = back[ri][j] } }
        val planText = rows.indices.take(4).mapNotNull { ri ->
            val x = lanes[path[ri]]
            val hit = rows[ri].filter { hits(it, x) }
            val avoided = rows[ri].filter { !hits(it, x) && (it.fixed < -0.1 || it.num != null) }
            when {
                hit.isNotEmpty() -> hit.joinToString("+") { it.label }
                avoided.isNotEmpty() -> "ocolesc " + avoided.first().label
                else -> null
            }
        }
        debugPlan = "rânduri=${rows.size} [" + rows.joinToString("; ") { r -> r.joinToString(",") { "${it.label}@${"%.2f".format(it.dist)}" } } +
            "] scor=" + lanes.indices.joinToString(" ") { "${(lanes[it] * 100).toInt()}:${"%.2f".format(score[it])}/${(lanes[first[it]] * 100).toInt()}" }
        val best = lanes[goalLane] to pathScore
        val scored = lanes.indices.map { lanes[it] to score[it] }
        val curScore = scored.minByOrNull { abs(it.first - target) }!!.second

        // explorare: la început, uneori încearcă altă poziție (ca să afle ce fac lucrurile)
        val eps = if (book?.thingRules?.isNotEmpty() == true) 0.0 else 0.2 / (1.0 + levels / 3.0)   // cu reguli date direct: fără experimente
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
        lastReason = buildString {
            append("Număr ${stableCount ?: "?"}. ")
            if (planText.isNotEmpty()) append("Plan: ").append(planText.joinToString(" → ")).append(". ")
            append("Merg la ${(target * 100).toInt()}% (privesc ${"%.2f".format(tau)}).")
        }
        return RunnerPlan(target, lastReason)
    }

    // ------------------------------------------------------------------ nivel terminat
    fun endLevel(won: Boolean) {
        // nivel pierdut cât eram în contact: lucrul (lucrurile) atins(e) chiar atunci m-a(u) costat tot
        if (!won) openEvents.lastOrNull()?.let { ev -> if (!ev.tainted) learnEvent(ev, 0) }
        // nivel pierdut chiar după o poartă: poarta mi-a luat tot („-30” când aveam 10) — țin minte
        val lc = lastCrossed
        if (!won && lc != null && lc.third > 0 && (prev?.time ?: 0L) - lc.second < 600 && !op(lc.first.sym).surelyIncreases())
            learnOp(op(lc.first.sym), lc.first, lc.third, 0)
        lastCrossed = null
        openEvents.clear()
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
        exploreUntil = 0L; targetSince = 0L; prev = null; recentKeys.clear(); target = 0.5f; signSeen.clear(); seenSigns.clear()
        slots.clear(); curE = DoubleArray(MAXT); curOn = DoubleArray(MAXT); slotStart = 0L; curSign = false; inContact = emptySet()
        openEvents.clear()
    }

    // ------------------------------------------------------------------ explicații (limbajul MARIX)
    fun thingName(type: String): String {
        if (type.startsWith("g")) return "gri (mai închis decât drumul)" + (if ('l' in type) " lat" else "") + (if ('n' in type) " cu număr" else "")
        val h = type.drop(1).takeWhile { it.isDigit() }.toIntOrNull() ?: return type
        val rest = type.drop(1).dropWhile { it.isDigit() }
        // „+N” = a doua culoare din interior (miezul): „turcoaz cu miez roșu” = ferăstrău, nu poartă
        val inner = Regex("\\+(g|\\d+)").find(rest)?.groupValues?.get(1)
        val core = when (inner) { null -> ""; "g" -> " cu miez gri"; else -> " cu miez " + hueName(inner.toInt() * 30 + 8) }
        val rest2 = rest.replace(Regex("\\+(g|\\d+)"), "")
        val shape = (if ('i' in rest2) " înalt" else "") + (if ('l' in rest2) " lat" else "") + (if ('n' in rest2) " cu număr" else "")
        return hueName(h * 30 + 8) + core + shape
    }

    private fun verdict(m: Double) = when {
        m < -0.15 -> "PERICOL (pierd ${((1 - exp(m)) * 100).toInt()}% la o trecere)"
        m > 0.15 -> "bun (+${((exp(m) - 1) * 100).toInt()}% la o trecere)"
        else -> "inofensiv"
    }

    fun opMeaning(sym: Char, m: OpModel): String = m.meaning()

    fun rules(): List<String> {
        val out = ArrayList<String>()
        for ((s, m) in ops.entries.sortedByDescending { it.value.n }) if (m.n > 0)
            out += "SEMN „$s N” → ${opMeaning(s, m)}   [${m.n} treceri]"
        for ((t, st) in things.entries.sortedBy { it.value.mean }) if (st.n >= 5)
            out += "LUCRU „${thingName(t)}” → ${verdict(st.mean)}   [${"%.1f".format(st.n / 10.0)} s de contact]" +
                (if (st.n < 30) " (puține date — încă prudent)" else "")
        val tried = horizons.indices.filter { hN[it] > 0 }
        if (tried.isNotEmpty()) out += "PRIVESC ÎNAINTE ${"%.2f".format(horizons[hCur])} " +
            "(încercate: " + tried.joinToString { "${"%.2f".format(horizons[it])}→${"%.1f".format(hSum[it] / hN[it])}" } + ")"
        out += "VITEZE învățate: lucrurile vin cu ${"%.2f".format(descent)}/s, mă mut cu ${"%.2f".format(lateral)}/s"
        return out
    }

    fun summary(): String = "Îndoieli (observații respinse): $doubts · Corp: ${ops.size} semne înțelese · ${things.count { it.value.n >= 5 }} tipuri de lucruri cunoscute · $levels niveluri"

    // ------------------------------------------------------------------ memorie
    fun export(): String = buildString {
        append("RUN12\n")
        append("V\t$descent\t$lateral\t$levels\t$hCur\n")
        append("H\t${hN.joinToString(",")}\t${hSum.joinToString(",")}\n")
        for ((t, i) in typeIndex) append("Y\t$t\t$i\t${expTotal[i]}\n")
        for (f in 0 until NF) if (A[f][f] > 1e-9) append("F\t$f\t${B[f]}\t${A[f].joinToString(",")}\n")
        for (t in 0 until MAXT) if (evA[t][t] > 1e-9) append("E\t$t\t${evB[t]}\t${evN[t]}\t${evA[t].joinToString(",")}\n")
        for ((c, m) in ops) append("O\t${c.code}\t" + m.samples.joinToString(";") { "${it.first}:${it.second}:${it.third}" } + "\t" +
            m.zeroed.joinToString(";") { "${it.first}:${it.second}" } + "\n")
    }

    fun import(text: String) {
        val lines = text.lines()
        val ver = lines.firstOrNull()
        if (ver != "RUN10" && ver != "RUN11" && ver != "RUN12") return
        // RUN10 avea loc pentru 14 tipuri de lucruri, RUN11 pentru 24: mut ce știu în noua așezare (nu pierd nimic).
        // Tipurile vechi (doar culoare) rămân; cele noi (culoare + „lat” / „cu număr”) se învață de acum.
        val oldT = if (ver == "RUN10") 14 else MAXT
        fun mapF(f: Int): Int { val k = f % 2; val q = f / 2; return ((q / oldT) * MAXT + q % oldT) * 2 + k }
        for (l in lines.drop(1)) {
            val p = l.split('\t')
            // „•” (numărul de pe dușmani) învățat înainte de RUN12 a fost citit în timpul luptei (bula scădea) — îl reînvăț
            if (p[0] == "O" && ver != "RUN12" && p.size > 1 && p[1].toIntOrNull()?.toChar() == NUM_SIGN) continue
            when (p[0]) {
                "V" -> { descent = p[1].toDouble(); lateral = p[2].toDouble(); levels = p[3].toInt(); hCur = p[4].toInt().coerceIn(0, horizons.size - 1) }
                "H" -> {
                    p[1].split(',').forEachIndexed { i, v -> if (i < hN.size) hN[i] = v.toInt() }
                    p[2].split(',').forEachIndexed { i, v -> if (i < hSum.size) hSum[i] = v.toDouble() }
                }
                "Y" -> { val i = p[2].toInt(); if (i in 0 until MAXT) { typeIndex[p[1]] = i; expTotal[i] = p[3].toDouble() } }
                "F" -> {
                    val f0 = p[1].toInt()
                    if (f0 in 0 until oldT * 2 * LAGS) {
                        val f = mapF(f0)
                        B[f] = p[2].toDouble()
                        p[3].split(',').forEachIndexed { j, v -> if (j < oldT * 2 * LAGS) A[f][mapF(j)] = v.toDouble() }
                    }
                }
                "E" -> {
                    val t = p[1].toInt()
                    if (t in 0 until MAXT) { evB[t] = p[2].toDouble(); evN[t] = p[3].toDouble(); p[4].split(',').forEachIndexed { j, v -> if (j < MAXT) evA[t][j] = v.toDouble() } }
                }
                "O" -> ops[p[1].toInt().toChar()] = OpModel().apply {
                    if (p.size > 2 && p[2].isNotEmpty()) for (z in p[2].split(';')) {
                        val q = z.split(':'); if (q.size == 3) samples += Triple(q[0].toInt(), q[1].toInt(), q[2].toInt())
                    }
                    if (p.size > 3 && p[3].isNotEmpty()) for (z in p[3].split(';')) {
                        val q = z.split(':'); if (q.size == 2) zeroed += q[0].toInt() to q[1].toInt()
                    }
                    refit()
                }
            }
        }
        wts = solve()
        evW = solveSmall(evA, evB, 0.5)
        refreshStats()
        applyBook(book)
    }
}
