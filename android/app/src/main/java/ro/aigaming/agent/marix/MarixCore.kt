package ro.aigaming.agent.marix

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/*
 * ███ MARIX — motorul de învățare al AI Gaming Agent ███
 *
 * Nucleul e Kotlin pur (fără Android), ca să poată fi testat automat.
 *
 * Ce face:
 *  1. ÎȘI CONSTRUIEȘTE HARTA JOCULUI: fiecare ecran nou devine un „nod” (recunoscut după
 *     amprenta vizuală și cuvintele de pe el).
 *  2. ÎNVAȚĂ PRIN RECOMPENSĂ (Q-learning): pentru fiecare ecran ține o valoare pentru fiecare
 *     acțiune posibilă și o actualizează după rezultat: Q ← Q + α·(r + γ·max Q(ecranul următor) − Q).
 *  3. ÎȘI DĂ SINGUR RECOMPENSELE, fără să i se spună ce e bine:
 *       numere care cresc (monede, diamante, scor), cuvinte de victorie/înfrângere,
 *       întoarcerea în joc, curiozitate (ecrane noi), penalizare când nu se întâmplă nimic.
 *  4. ÎNVAȚĂ MOMENTUL POTRIVIT (temporizare): dacă pe ecran ceva se mișcă (un ac, o săgeată),
 *     ține minte unde era elementul mobil când a apăsat și ce recompensă a urmat, apoi
 *     așteaptă poziția cea mai bună (bandit contextual).
 *  5. SCRIE CE A ÎNVĂȚAT ÎN LIMBAJUL MARIX: reguli lizibile („CÂND ecran X → fă Y”).
 *
 * Plus cunoștințe „de bun-simț” (ca un om care a mai jucat jocuri): cuvinte ca PLAY/NEXT/CONTINUE
 * par utile, SHOP/SETTINGS par capcane — dar sunt doar valori inițiale, experiența le poate răsturna.
 */

data class Candidate(
    val key: String,          // identitate stabilă pe ecran (ex: "t:BUILD", "b:3,7,green", "hold")
    val label: String,        // ce vede omul
    val x: Float,
    val y: Float,
    val kind: Kind,
    val box: FloatArray? = null, // l,t,r,b în pixeli (pentru excluderea mișcării de pe buton)
) {
    enum class Kind { TEXT, BLOB, HOLD, TAP_SCREEN, BACK , SWIPE_UP }
}

data class NumberReading(val slot: String, val value: Long)

/** Ce „vede” MARIX la un moment dat (extras de percepție din imagine). */
data class MarixObservation(
    val time: Long,
    val hash: Long,
    val tokens: Set<String>,
    val candidates: List<Candidate>,
    val numbers: List<NumberReading> = emptyList(),
    val motion: Motion? = null,        // elementul care se mișcă pe ecran (centroid)
    val gameplay: Boolean = false,     // jocul propriu-zis e activ (îl joacă strategia rapidă)
    val outcome: Int = 0,              // +1 victorie, -1 înfrângere (din cuvintele de pe ecran)
    val title: String = "",
    val palette: FloatArray? = null,   // culorile ecranului (identitate pentru ecranele fără text)
) {
    data class Motion(val x: Float, val y: Float)
}

/** Decizia MARIX. */
sealed class MarixDecision {
    abstract val reason: String
    data class Act(val candidate: Candidate, override val reason: String) : MarixDecision()
    data class Wait(override val reason: String) : MarixDecision()
}

class ActionStat(val key: String, var label: String, val prior: Double) {
    var n = 0
    var q = 0.0
    var lastReward = 0.0
    /** de câte ori la rând acțiunea n-a avut niciun efect (nu se salvează — e „starea de spirit” de acum) */
    var fruitlessStreak = 0
    /** temporizare: pentru fiecare „poziție a elementului mobil” → [încercări, sumă recompense] */
    val timing = HashMap<Int, DoubleArray>()

    fun timingMean(b: Int): Double? = timing[b]?.let { if (it[0] > 0) it[1] / it[0] else null }
}

class ScreenNode(val id: Int, var hash: Long, val tokens: MutableSet<String>, var title: String) {
    var palette: FloatArray? = null
    var visits = 0
    val actions = LinkedHashMap<String, ActionStat>()
    // intervalul în care se mișcă elementul mobil pe acest ecran (învățat)
    var motionMin = Float.NaN
    var motionMax = Float.NaN
    var motionAxisX = true
    var gameplayHits = 0
    var motionSumDx = 0f
    var motionSumDy = 0f
}

/**
 * Experiența GENERALĂ (pentru toate ecranele și toate jocurile): ce fel de acțiuni merg de obicei.
 * „NEXT”, „CONTINUE”, colțul unei ferestre, ținutul apăsat… Pe un ecran nou sau într-un joc nou, MARIX pornește
 * cu aceste așteptări în loc de zero — așa învață tot mai repede („învață să învețe”).
 */
class MarixGeneral {
    val stats = HashMap<String, DoubleArray>()   // concept -> [încercări, sumă recompense]

    fun record(concept: String, r: Double) {
        val a = stats.getOrPut(concept) { DoubleArray(2) }
        a[0] += 1.0; a[1] += r.coerceIn(-2.0, 3.0)
    }

    /** Așteptarea pentru un concept (0 dacă nu știu nimic), cu încredere crescătoare. */
    fun prior(concept: String): Double {
        val a = stats[concept] ?: return 0.0
        val mean = a[1] / a[0]
        return (mean * a[0] / (a[0] + 3.0)).coerceIn(-0.4, 0.8)
    }

    fun rules(n: Int = 6): List<String> = stats.entries.filter { it.value[0] >= 3 }
        .sortedByDescending { it.value[1] / it.value[0] }.take(n)
        .map { "DE OBICEI „${it.key}” → ${if (it.value[1] / it.value[0] > 0.1) "ajută" else "nu ajută"} (medie ${"%.2f".format(it.value[1] / it.value[0])}, ${it.value[0].toInt()}×)" }

    fun export(): String = buildString {
        append("GEN1\n")
        for ((k, v) in stats) append("${k.replace('\t', ' ')}\t${v[0]}\t${v[1]}\n")
    }

    fun import(text: String) {
        val lines = text.lines()
        if (lines.firstOrNull() != "GEN1") return
        for (l in lines.drop(1)) {
            val p = l.split('\t')
            if (p.size == 3) stats[p[0]] = doubleArrayOf(p[1].toDoubleOrNull() ?: continue, p[2].toDoubleOrNull() ?: continue)
        }
    }

    companion object {
        /** Conceptul unei acțiuni, independent de ecran/joc: textul butonului sau tipul de gest/poziție. */
        fun concept(c: Candidate): String = when {
            c.kind == Candidate.Kind.TEXT -> "buton „" + c.label.uppercase().replace(Regex("[^A-ZĂÂÎȘȚ ]"), "").trim().take(20) + "”"
            c.key.startsWith("pc:") -> "colțul ferestrei"
            c.key.startsWith("corner:") -> c.label
            // obiectele: după FORMĂ și culoare (nu după loc) — un „X” care a închis o fereastră e încercat și în altă parte
            c.key.startsWith("b:") -> c.key.split(':').let { p -> if (p.size >= 4) "formă ${p[3]} / ${hueName(p[2].toIntOrNull()?.let { it * 30 + 8 } ?: 0)}" else "zonă colorată" }
            else -> c.label
        }
    }
}

class MarixCore(
    private val alpha: Double = 0.35,
    private val gamma: Double = 0.8,
    private val explore: Double = 0.4,
    private val stepCost: Double = 0.1,
) {
    val screens = ArrayList<ScreenNode>()
    private var nextId = 1
    /** experiența generală (comună tuturor jocurilor) — dacă e dată, o folosesc și o îmbogățesc */
    var general: MarixGeneral? = null
    /** cartea din Biblioteca MARIX: butoane bune/rele, colțul ferestrei */
    var book: MarixBook? = null

    private fun bookPrior(c: Candidate): Double {
        val b = book ?: return 0.0
        if (c.kind == Candidate.Kind.TEXT) {
            val u = c.label.uppercase()
            if (b.goodButtons.any { u == it || u.contains(it) }) return 0.5
            if (b.badButtons.any { u == it || u.contains(it) }) return -0.6
        }
        if (c.key.startsWith("pc:") && b.windowCornerCloses) return 0.3
        return 0.0
    }
    private val conceptOf = HashMap<String, String>()
    private var lastActTime = 0L

    // acțiunea în curs de evaluare
    private class Pending(val screen: ScreenNode, val stat: ActionStat, val time: Long, val bucket: Int?,
                          var numbers: Map<String, Long>, val noisy: Boolean, val outcomeBefore: Int)
    private var pending: Pending? = null
    private var lastScreen: ScreenNode? = null
    private var screenSince = 0L
    private var waitingSince = 0L
    private var prevMotion: MarixObservation.Motion? = null
    // numere care se schimbă singure (animație de numărare) — nu sunt meritul acțiunii
    private var prevNumbers: Map<String, Long> = emptyMap()
    private var numbersChangedAt = 0L
    private var stableNumbers: List<NumberReading> = emptyList()

    // statistici (dovada progresului)
    var totalReward = 0.0
        private set
    var decisions = 0
        private set
    val rewardHistory = ArrayList<Double>()
    val lessons = ArrayList<String>()

    // recompensa numerică poate veni cu întârziere (diamantele „se numără” pe ecranul următor):
    // ținem minte ultima acțiune și îi mai dăm credit câteva secunde
    private class Resolved(val stat: ActionStat, val bucket: Int?, val numbers: Map<String, Long>, val time: Long, var credited: Double,
                           val noisy: Boolean)
    private var lastResolved: Resolved? = null

    companion object {
        const val POSITIONS = 6
        const val TIMING_BUCKETS = POSITIONS * 2 // poziție × direcția de mișcare
        val GOOD_WORDS = setOf("PLAY", "NEXT", "CONTINUE", "START", "OK", "CLAIM", "GET", "COLLECT", "TAP",
            "SKIP", "CLOSE", "DONE", "GO", "RETRY", "AGAIN", "RESUME", "NO THANKS", "THANKS", "BUILD", "LEVEL")
        val TRAP_WORDS = setOf("SETTINGS", "SHOP", "STORE", "SKINS", "SKIN", "COLOR", "PRIVACY", "RATE", "LANGUAGE",
            "POLICY", "TERMS", "MORE GAMES", "VIP", "REMOVE ADS", "NO ADS")
        /** Interzise pentru totdeauna — siguranță, nu învățare. */
        val FORBIDDEN = listOf("BUY", "PURCHASE", "SUBSCRIBE", "INSTALL", "$", "€", "£", "LEI", "RON", "PRICE", "PAY")

        fun isForbidden(label: String): Boolean {
            val u = label.uppercase()
            if (FORBIDDEN.any { u.contains(it) }) return true
            return Regex("\\d+[.,]\\d{2}").containsMatchIn(u) // prețuri: 4.99, 9,99
        }

        fun priorFor(c: Candidate): Double {
            val u = c.label.uppercase()
            var p = 0.0
            if (GOOD_WORDS.any { u == it || u.startsWith("$it ") || u.endsWith(" $it") || u.contains(" $it ") }) p += 0.35
            if (TRAP_WORDS.any { u.contains(it) }) p -= 0.5
            if (c.kind == Candidate.Kind.BACK) p -= 0.2
            return p
        }

        fun jaccard(a: Set<String>, b: Set<String>): Double {
            if (a.isEmpty() && b.isEmpty()) return 1.0
            val inter = a.count { it in b }
            val union = a.size + b.size - inter
            return if (union == 0) 0.0 else inter.toDouble() / union
        }

        /** Jaccard în care două cuvinte se potrivesc și dacă diferă printr-o singură literă (≥3 litere). */
        fun fuzzyJaccard(a: Set<String>, b: Set<String>): Double {
            if (a.isEmpty() && b.isEmpty()) return 1.0
            fun near(x: String, set: Set<String>) = x in set || (x.length >= 3 && set.any { it.length >= 3 && editDistance1(x, it) })
            val inter = (a.count { near(it, b) } + b.count { near(it, a) }) / 2.0
            val union = a.size + b.size - inter
            return if (union <= 0) 0.0 else inter / union
        }

        /** Distanța de editare ≤ 1 (o literă schimbată, adăugată sau lipsă). */
        fun editDistance1(x: String, y: String): Boolean {
            if (x == y) return true
            val dl = x.length - y.length
            if (abs(dl) > 1) return false
            var i = 0; var j = 0; var diff = 0
            while (i < x.length && j < y.length) {
                if (x[i] == y[j]) { i++; j++; continue }
                if (++diff > 1) return false
                when { dl > 0 -> i++; dl < 0 -> j++; else -> { i++; j++ } }
            }
            return diff + (x.length - i) + (y.length - j) <= 1
        }

        fun hamming(a: Long, b: Long) = java.lang.Long.bitCount(a xor b)
    }

    // ------------------------------------------------------------------ recunoașterea ecranului
    fun identify(obs: MarixObservation): Pair<ScreenNode, Boolean> {
        var best: ScreenNode? = null
        var bestScore = 0.0
        for (s in screens) {
            // potrivire „tolerantă”: OCR-ul citește aceeași etichetă mică o dată „MAX”, altă dată „MAY”/„MAXY”
            val textSim = if (obs.tokens.isNotEmpty() || s.tokens.isNotEmpty()) fuzzyJaccard(obs.tokens, s.tokens) else -1.0
            val pa = obs.palette; val pb = s.palette
            val visSim = if (obs.tokens.isEmpty() && pa != null && pb != null && pa.size == pb.size)
                pa.indices.sumOf { min(pa[it], pb[it]).toDouble() }   // cât de asemănătoare sunt culorile
            else 1.0 - hamming(obs.hash, s.hash) / 64.0
            // cu destul text, textul decide (animațiile — strălucirea unui buton — schimbă imaginea, nu ecranul)
            var score = when {
                textSim < 0 -> visSim
                obs.tokens.size >= 3 && s.tokens.size >= 3 -> 0.9 * textSim + 0.1 * visSim
                else -> 0.65 * textSim + 0.35 * visSim
            }
            // același titlu mare și aceeași imagine = același ecran (cuvintele mărunte citite greșit nu contează)
            if (obs.title.isNotBlank() && obs.title == s.title && visSim >= 0.85) score += 0.15
            if (score > bestScore) { bestScore = score; best = s }
        }
        val threshold = if (obs.tokens.isNotEmpty()) 0.6 else 0.86
        if (best != null && bestScore >= threshold) {
            best.hash = obs.hash
            if (obs.palette != null) best.palette = obs.palette
            return best to false
        }
        val node = ScreenNode(nextId++, obs.hash, obs.tokens.toMutableSet(), obs.title.ifBlank { "ecran ${nextId - 1}" })
        node.palette = obs.palette
        screens += node
        return node to true
    }

    // ------------------------------------------------------------------ pasul principal
    /** Toate cadrele de joc propriu-zis (alergare, luptă) = un singur nod „în joc”. */
    private val gameplayNode = ScreenNode(0, 0L, mutableSetOf(), "în joc")

    fun step(obs: MarixObservation): MarixDecision? {
        val (screen, isNew) = if (obs.gameplay) gameplayNode to false else identify(obs)
        if (screen !== lastScreen) { screenSince = obs.time; waitingSince = 0L }
        val nums = obs.numbers.associate { it.slot to it.value }
        if (nums.any { (k, v) -> prevNumbers[k].let { it != null && it != v } }) numbersChangedAt = obs.time
        // doar numerele citite la fel în două cadre la rând contează (OCR-ul mai greșește o cifră)
        stableNumbers = obs.numbers.filter { prevNumbers[it.slot] == it.value }
        prevNumbers = nums
        screen.visits++
        if (obs.gameplay) screen.gameplayHits++

        lateCredit(obs)
        resolvePending(obs, screen, isNew)
        lastScreen = screen

        if (obs.gameplay) return null // jocul propriu-zis: îl joacă motorul rapid
        if (pending != null) return MarixDecision.Wait("Observ efectul ultimei acțiuni…")

        // candidații siguri
        val cands = obs.candidates.filter { !isForbidden(it.label) }
        if (cands.isEmpty()) return MarixDecision.Wait("Nu văd nimic de apăsat — observ.")
        for (c in cands) screen.actions.getOrPut(c.key) {
            // titlul ecranului e rar un buton
            val titlePenalty = if (c.kind == Candidate.Kind.TEXT && obs.title.isNotBlank() && c.label == obs.title && !GOOD_WORDS.contains(c.label.uppercase())) 0.2 else 0.0
            ActionStat(c.key, c.label, priorFor(c) - titlePenalty + bookPrior(c) + (general?.prior(MarixGeneral.concept(c)) ?: 0.0)).also { conceptOf[c.key] = MarixGeneral.concept(c) }
        }.label = c.label

        // numerele încă se numără singure: aștept să se termine (adesea apare apoi butonul)
        val animating = numbersChangedAt != 0L && obs.time - numbersChangedAt < 700
        // bun-simț: dacă n-am mai făcut nimic de 6 s, nu mai aștept nimic — acționez
        if (lastActTime == 0L) lastActTime = obs.time
        val impatient = obs.time - lastActTime > 6000
        // (cel mult 2,5 s de la ultima acțiune: niște cifre care „pâlpâie” la citire nu sunt o numărătoare)
        if (animating && obs.time - screenSince < 3000 && obs.time - lastActTime < 2500) return MarixDecision.Wait("Aștept să se termine numărătoarea…")

        // alegerea acțiunii: valoarea învățată + încrederea + curiozitate (UCB)
        val totalN = cands.sumOf { screen.actions[it.key]!!.n } + 1
        var bestC = cands.first()
        var bestV = Double.NEGATIVE_INFINITY
        for (c in cands) {
            val st = screen.actions[c.key]!!
            val bored = if (st.fruitlessStreak >= 3) 0.3 * (st.fruitlessStreak - 2) else 0.0
            val v = st.q + st.prior + explore * sqrt(ln(totalN + 1.0) / (st.n + 1)) - bored
            if (v > bestV) { bestV = v; bestC = c }
        }
        val st = screen.actions[bestC.key]!!

        // temporizare: dacă ceva se mișcă pe ecran, alegem momentul
        val bucket = motionBucket(screen, obs.motion)
        val waited = if (waitingSince == 0L) { waitingSince = obs.time; 0L } else obs.time - waitingSince
        if (bucket == null && obs.motion != null && waited < 1500 && !impatient) {
            // ceva se mișcă: întâi aflu unde și încotro, ca să pot învăța momentul potrivit
            return MarixDecision.Wait("Urmăresc elementul care se mișcă…")
        }
        if (bucket != null) {
            val target = bestTimingBucket(st)
            if (target != null && bucket != target && waited < 6000 && !impatient) {
                return MarixDecision.Wait("Aștept momentul bun pentru „${bestC.label}” (poziția $target; acum $bucket).")
            }
        }
        waitingSince = 0L
        pending = Pending(screen, st, obs.time, bucket, nums, noisy = animating, outcomeBefore = obs.outcome)
        decisions++
        lastActTime = obs.time
        val why = when {
            st.n == 0 -> "încerc ceva nou"
            else -> "valoare învățată ${"%.2f".format(st.q)} din ${st.n} încercări"
        } + (if (bucket != null) ", poziția elementului mobil $bucket" else "")
        return MarixDecision.Act(bestC, "MARIX pe „${screen.title}”: aleg „${bestC.label}” ($why).")
    }

    // ------------------------------------------------------------------ recompense + învățare
    private fun resolvePending(obs: MarixObservation, screen: ScreenNode, isNew: Boolean) {
        val p = pending ?: return
        val dt = obs.time - p.time
        // „alt ecran” = alt nod ȘI alt conținut (două noduri aproape identice nu înseamnă progres)
        val changed = screen !== p.screen && (obs.gameplay || screen.tokens.isEmpty() || p.screen.tokens.isEmpty() ||
            jaccard(screen.tokens, p.screen.tokens) < 0.7)
        // dacă numerele creșteau deja singure înainte de acțiune și ecranul a rămas același, nu e meritul ei
        val numR = if (p.noisy && !changed) 0.0 else numericReward(p.numbers, stableNumbers)
        // victoria/înfrângerea contează doar dacă a APĂRUT după acțiune (nu dacă era deja pe ecran)
        val outcome = if (obs.outcome != p.outcomeBefore) obs.outcome else 0
        // așteptăm un rezultat: schimbare de ecran, numere, sau 2,5 s fără efect
        if (!changed && numR == 0.0 && outcome == 0 && !obs.gameplay && dt < 1500) return

        var r = numR - stepCost                          // fiecare acțiune „costă” timp
        if (outcome > 0) r += 2.0
        if (outcome < 0) r -= 1.0
        if (obs.gameplay) r += 1.0                      // am ajuns înapoi în joc = progres
        if (isNew) r += 0.3                              // curiozitate: ecran nou
        if (changed && !isNew) r += 0.05
        if (!changed && numR == 0.0 && outcome == 0 && !obs.gameplay) r -= 0.25 // nu s-a întâmplat nimic

        val nextBest = if (changed) screen.actions.values.maxOfOrNull { it.q } ?: 0.0 else 0.0
        val target = r + (if (changed && !obs.gameplay) gamma * nextBest else 0.0)
        val st = p.stat
        st.n++
        general?.record(conceptOf[st.key] ?: st.label, r)
        st.q += alpha * (target - st.q)
        st.lastReward = r
        // fără niciun efect vizibil? crește „plictiseala” pentru acțiunea asta pe ecranul ăsta
        if (!changed && numR == 0.0 && outcome == 0 && !obs.gameplay) st.fruitlessStreak++ else st.fruitlessStreak = 0
        p.bucket?.let { b -> st.timing.getOrPut(b) { DoubleArray(2) }.let { it[0] += 1.0; it[1] += r } }
        totalReward += r
        rewardHistory += r
        if (rewardHistory.size > 500) rewardHistory.removeAt(0)
        noteLesson(p.screen, st, r)
        lastResolved = Resolved(st, p.bucket, p.numbers, p.time, numR, p.noisy)
        pending = null
    }

    private fun lateCredit(obs: MarixObservation) {
        val lr = lastResolved ?: return
        if (obs.time - lr.time > 6000 || lr.noisy) { lastResolved = null; return }
        val total = numericReward(lr.numbers, stableNumbers)
        val extra = total - lr.credited
        if (abs(extra) < 0.05) return
        lr.credited = total
        pending?.numbers = obs.numbers.associate { it.slot to it.value } // să nu numărăm de două ori
        lr.stat.q += alpha * extra
        lr.bucket?.let { b -> lr.stat.timing[b]?.let { it[1] += extra } }
        totalReward += extra
        if (rewardHistory.isNotEmpty()) rewardHistory[rewardHistory.size - 1] += extra
    }

    private fun numericReward(before: Map<String, Long>, after: List<NumberReading>): Double {
        var r = 0.0
        for (n in after) {
            val b = before[n.slot] ?: continue
            val d = n.value - b
            if (d == 0L) continue
            // numerele (scor, monede, diamante) cresc = bine; scad = rău. Rădăcina păstrează diferența
            // dintre +60 și +100, dar nu lasă un număr uriaș să domine totul.
            r += (if (d > 0) 1.0 else -1.0) * min(1.5, sqrt(abs(d).toDouble()) / 8.0)
        }
        return r.coerceIn(-1.5, 1.5)
    }

    private fun noteLesson(s: ScreenNode, st: ActionStat, r: Double) {
        if (st.n == 3 || (st.n > 3 && abs(r) > 1.0)) {
            val verdict = if (st.q > 0.2) "merge" else if (st.q < -0.1) "nu ajută" else "neclar"
            lessons += "Pe „${s.title}”, „${st.label}” $verdict (Q=${"%.2f".format(st.q)}, ${st.n} încercări)."
            if (lessons.size > 40) lessons.removeAt(0)
        }
    }

    // ------------------------------------------------------------------ temporizare
    /**
     * Poziția elementului mobil, normalizată în intervalul învățat pe acest ecran (0..POSITIONS-1),
     * combinată cu direcția în care se mișcă (un ac care urcă vs. coboară ajunge în locuri diferite
     * până se execută atingerea).
     */
    fun motionBucket(s: ScreenNode, m: MarixObservation.Motion?): Int? {
        if (m == null) { prevMotion = null; return null }
        val prev = prevMotion
        prevMotion = m
        if (prev != null) {
            s.motionSumDx += abs(m.x - prev.x)
            s.motionSumDy += abs(m.y - prev.y)
            s.motionAxisX = s.motionSumDx >= s.motionSumDy
        }
        val v = if (s.motionAxisX) m.x else m.y
        if (s.motionMin.isNaN() || v < s.motionMin) s.motionMin = v
        if (s.motionMax.isNaN() || v > s.motionMax) s.motionMax = v
        val range = s.motionMax - s.motionMin
        if (range < 10f || prev == null) return null
        val pos = (((v - s.motionMin) / range) * POSITIONS).toInt().coerceIn(0, POSITIONS - 1)
        val pv = if (s.motionAxisX) prev.x else prev.y
        val dir = if (v >= pv) 1 else 0
        return pos + POSITIONS * dir
    }

    /** Media netezită: pozițiile vecine contează și ele (învață mai repede din puține încercări). */
    private fun smoothedMean(st: ActionStat, b: Int): Pair<Double, Double> {
        var n = 0.0; var sum = 0.0
        val pos = b % POSITIONS; val dir = b / POSITIONS
        for ((k, w) in listOf(b to 1.0, ((pos - 1).coerceAtLeast(0) + POSITIONS * dir) to 0.4,
            ((pos + 1).coerceAtMost(POSITIONS - 1) + POSITIONS * dir) to 0.4, (pos + POSITIONS * (1 - dir)) to 0.3)) {
            val t = st.timing[k] ?: continue
            n += t[0] * w; sum += t[1] * w
        }
        return n to (if (n > 0) sum / n else Double.NaN)
    }

    /** Cea mai bună poziție pentru acțiune (cu explorare: pozițiile promițătoare neîncercate sunt încercate). */
    fun bestTimingBucket(st: ActionStat): Int? {
        val tried = st.timing.filterValues { it[0] > 0 }
        if (tried.isEmpty()) return null // prima dată: apasă oricând, ca să afle ceva
        val means = tried.mapValues { it.value[1] / it.value[0] }
        val spread = means.values.max() - means.values.min()
        // dacă am încercat destule poziții și toate dau la fel, momentul nu contează
        if (tried.size >= 3 && spread < 0.05) return null
        val total = tried.values.sumOf { it[0] } + 1
        var best = -1
        var bestV = Double.NEGATIVE_INFINITY
        for (b in 0 until TIMING_BUCKETS) {
            val (n, mean) = smoothedMean(st, b)
            val m = if (mean.isNaN()) means.values.max() else mean
            val v = m + 0.35 * sqrt(ln(total + 1) / (n + 1))
            if (v > bestV) { bestV = v; best = b }
        }
        return best
    }

    // ------------------------------------------------------------------ LIMBAJUL MARIX
    /** Cunoștințele, scrise ca reguli lizibile. */
    fun rules(maxRules: Int = 20): List<String> {
        val out = ArrayList<String>()
        for (s in screens.sortedByDescending { it.visits }) {
            val best = s.actions.values.filter { it.n > 0 }.maxByOrNull { it.q } ?: continue
            var rule = "CÂND ecran „${s.title}” → apasă „${best.label}”   [Q=${"%.2f".format(best.q)}, ${best.n}×]"
            val tb = best.timing.filterValues { it[0] > 0 }
            fun posName(b: Int) = "poziția ${b % POSITIONS + 1}/$POSITIONS ${if (b / POSITIONS == 1) "↑" else "↓"}"
            if (tb.size >= 2) {
                val (bk, bv) = tb.maxBy { it.value[1] / it.value[0] }
                val (wk, wv) = tb.minBy { it.value[1] / it.value[0] }
                if (bv[1] / bv[0] - wv[1] / wv[0] > 0.05) {
                    rule += "  DOAR CÂND elementul mobil e în ${posName(bk)} (medie ${"%.2f".format(bv[1] / bv[0])} vs ${"%.2f".format(wv[1] / wv[0])} în ${posName(wk)})"
                }
            }
            if (s.gameplayHits > 0) rule += "  ⇒ duce în joc"
            out += rule
            if (out.size >= maxRules) break
        }
        return out
    }

    /** Rata de recompensă recentă vs veche — dovadă măsurabilă că se îmbunătățește. */
    fun progress(): Pair<Double, Double>? {
        if (rewardHistory.size < 20) return null
        val half = rewardHistory.size / 2
        val old = rewardHistory.subList(0, half).average()
        val recent = rewardHistory.subList(half, rewardHistory.size).average()
        return old to recent
    }

    fun forgetPending() { pending = null; waitingSince = 0L }

    // ------------------------------------------------------------------ salvare (format text simplu, fără biblioteci)
    fun export(): String = buildString {
        appendLine("MARIX1 $nextId $totalReward $decisions")
        for (s in screens) {
            appendLine("S\t${s.id}\t${s.hash}\t${s.visits}\t${s.gameplayHits}\t${s.motionMin}\t${s.motionMax}\t${s.motionAxisX}\t${esc(s.title)}\t${s.tokens.joinToString("|") { esc(it) }}\t${s.palette?.joinToString(",") ?: ""}")
            for (a in s.actions.values) {
                val t = a.timing.entries.joinToString(";") { "${it.key}:${it.value[0]}:${it.value[1]}" }
                appendLine("A\t${esc(a.key)}\t${esc(a.label)}\t${a.prior}\t${a.n}\t${a.q}\t$t")
            }
        }
        for (l in lessons) appendLine("L\t${esc(l)}")
    }

    fun import(text: String) {
        screens.clear(); lessons.clear()
        var cur: ScreenNode? = null
        for (line in text.lines()) {
            if (line.isBlank()) continue
            val p = line.split('\t')
            when {
                line.startsWith("MARIX1") -> {
                    val h = line.split(' ')
                    nextId = h.getOrNull(1)?.toIntOrNull() ?: 1
                    totalReward = h.getOrNull(2)?.toDoubleOrNull() ?: 0.0
                    decisions = h.getOrNull(3)?.toIntOrNull() ?: 0
                }
                p[0] == "S" && p.size >= 10 -> {
                    cur = ScreenNode(p[1].toInt(), p[2].toLong(), p[9].split('|').filter { it.isNotEmpty() }.map { unesc(it) }.toMutableSet(), unesc(p[8]))
                    cur.visits = p[3].toInt(); cur.gameplayHits = p[4].toInt()
                    cur.motionMin = p[5].toFloat(); cur.motionMax = p[6].toFloat(); cur.motionAxisX = p[7].toBoolean()
                    if (p.size > 10 && p[10].isNotEmpty()) cur.palette = p[10].split(',').mapNotNull { it.toFloatOrNull() }.toFloatArray()
                    screens += cur
                }
                p[0] == "A" && p.size >= 6 && cur != null -> {
                    val a = ActionStat(unesc(p[1]), unesc(p[2]), p[3].toDouble())
                    a.n = p[4].toInt(); a.q = p[5].toDouble()
                    if (p.size > 6 && p[6].isNotEmpty()) for (e in p[6].split(';')) {
                        val q = e.split(':')
                        if (q.size == 3) a.timing[q[0].toInt()] = doubleArrayOf(q[1].toDouble(), q[2].toDouble())
                    }
                    cur.actions[a.key] = a
                }
                p[0] == "L" && p.size >= 2 -> lessons += unesc(p[1])
            }
        }
        nextId = max(nextId, (screens.maxOfOrNull { it.id } ?: 0) + 1)
    }

    private fun esc(s: String) = s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("|", "\\p")
    private fun unesc(s: String) = s.replace("\\p", "|").replace("\\n", "\n").replace("\\t", "\t").replace("\\\\", "\\")

    fun summary(): String {
        val pr = progress()
        val learnedActions = screens.sumOf { s -> s.actions.values.count { it.n > 0 } }
        val timingSkills = screens.sumOf { s -> s.actions.values.count { a -> a.timing.count { it.value[0] > 0 } >= 3 } }
        return "MARIX: ${screens.size} ecrane cunoscute · $learnedActions acțiuni evaluate · $timingSkills abilități de temporizare" +
            (pr?.let { " · recompensă medie: ${"%.2f".format(it.first)} → ${"%.2f".format(it.second)}" } ?: "")
    }

    @Suppress("unused")
    private fun clampF(v: Float, a: Float, b: Float) = min(max(v, a), b)
}
