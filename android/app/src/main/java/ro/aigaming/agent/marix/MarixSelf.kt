package ro.aigaming.agent.marix

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * „Cine sunt eu?” — MARIX descoperă SINGUR ce controlează pe ecran, ca un bebeluș care își mișcă mâna
 * și vede ce se mișcă odată cu ea.
 *
 * Nu știe dinainte nicio culoare. Mișcă degetul stânga–dreapta („bâlbâială motorie”) și urmărește,
 * pentru fiecare nuanță de culoare din partea de jos a ecranului, unde e centrul ei. Nuanța a cărei poziție
 * urmează degetul (corelație mare) = „eu”. Panta relației = cât de mult mă mișc când mișc degetul (câștigul).
 */
class MarixSelf {
    companion object {
        const val BUCKETS = 24              // nuanțe de câte 15°
        const val BANDS = 3                 // benzi orizontale (sus / mijloc / jos) — ca porțile de sus să nu se amestece cu mine
        const val FEATURES = BUCKETS * BANDS
        val BAND_Y = floatArrayOf(0.28f, 0.52f, 0.76f, 0.97f)
        private const val DECAY = 0.985     // memoria statisticilor (se adaptează dacă jocul se schimbă)
        private const val MIN_SAMPLES = 15
        private const val MIN_CORR = 0.55
    }

    /** Ce vede: pentru fiecare (nuanță, bandă) — index nuanță*BANDS+bandă — câți pixeli și centrul pe orizontală (0..1). */
    class HueStats(val count: IntArray, val cx: FloatArray, val total: Int)

    // statistici pe nuanță: medii mobile + covarianțe (deget, poziție)
    private val n = DoubleArray(FEATURES)
    private val mf = DoubleArray(FEATURES)
    private val mc = DoubleArray(FEATURES)
    private val sff = DoubleArray(FEATURES)
    private val scc = DoubleArray(FEATURES)
    private val sfc = DoubleArray(FEATURES)

    var buckets: Set<Int> = emptySet()
        private set
    /** Banda în care stau de obicei (0 sus, 1 mijloc, 2 jos). */
    var band = 1
        private set
    var gain = 1.0
        private set
    var confidence = 0.0
        private set
    val known: Boolean get() = buckets.isNotEmpty()

    /** Un pas: unde e degetul (0..1, null dacă nu ține apăsat) și ce culori sunt jos. */
    fun observe(fingerX: Float?, s: HueStats) {
        if (fingerX == null || s.total <= 0) return
        val minPx = maxOf(6, (s.total * 0.003f).toInt())
        for (b in 0 until FEATURES) {
            if (s.count[b] < minPx) continue
            val f = fingerX.toDouble()
            val c = s.cx[b].toDouble()
            n[b] = n[b] * DECAY + 1.0
            val a = 1.0 / n[b].coerceAtLeast(1.0)
            // medii mobile, apoi abaterile față de ele (scoate „poziția medie”, rămâne mișcarea)
            mf[b] += a * (f - mf[b]); mc[b] += a * (c - mc[b])
            val df = f - mf[b]; val dc = c - mc[b]
            sff[b] = sff[b] * DECAY + df * df
            scc[b] = scc[b] * DECAY + dc * dc
            sfc[b] = sfc[b] * DECAY + df * dc
        }
        lastCounts = s.count.copyOf(); lastTotal = s.total
        if (known) {
            val mine = buckets.sumOf { s.count[it * BANDS + band] }
            absentFrames = if (mine < minPx) absentFrames + 1 else 0
        }
        recompute()
    }

    private var lastCounts = IntArray(FEATURES)
    /** de câte cadre la rând nu mai văd culoarea mea (dacă jocul îmi schimbă culoarea, caut din nou cine sunt) */
    private var absentFrames = 0
    private var lastTotal = 0

    /** Dacă aproape tot ecranul se mișcă odată cu degetul, mut CAMERA (hartă, insulă) — nu un „eu”. */
    private fun cameraPan(): Boolean {
        if (lastTotal <= 0) return false
        var moving = 0
        for (f in 0 until FEATURES) if (correlation(f) >= 0.5) moving += lastCounts[f]
        return moving > lastTotal * 0.35f
    }

    fun correlation(b: Int): Double {
        if (n[b] < MIN_SAMPLES || sff[b] < 1e-4 || scc[b] < 1e-5) return 0.0
        return sfc[b] / sqrt(sff[b] * scc[b])
    }

    private fun recompute() {
        var best = -1
        var bestC = 0.0
        for (f in 0 until FEATURES) { val c = correlation(f); if (c > bestC) { bestC = c; best = f } }
        // nu uit cine sunt când mulțimea se oprește (luptă, final): doar o descoperire mai bună mă poate înlocui
        if (best < 0 || bestC < MIN_CORR) return
        if (cameraPan()) return
        // odată ce știu cine sunt, mă „mut” în altă culoare/bandă DOAR dacă culoarea mea a dispărut de pe ecran
        // (altfel un dușman care apare și dispare ar putea părea că „mă urmează” din întâmplare)
        if (known && (best / BANDS !in buckets || best % BANDS != band) && (absentFrames < 150 || bestC < 0.75)) return
        val hue = best / BANDS
        band = best % BANDS
        // vecinii cu corelație apropiată (aceeași bandă) fac parte tot din „eu” (o culoare se întinde pe 2 nuanțe)
        val set = HashSet<Int>()
        set += hue
        for (d in listOf(-1, 1)) {
            val nb = (hue + d + BUCKETS) % BUCKETS
            if (correlation(nb * BANDS + band) >= bestC * 0.75) set += nb
        }
        buckets = set
        confidence = bestC
        gain = (sfc[best] / sff[best]).coerceIn(0.2, 4.0)
    }

    /** Știu cine sunt dintr-o dovadă directă (cartea: „eu am numărul meu deasupra”). */
    fun adopt(b: Set<Int>, bandIdx: Int, conf: Double) {
        buckets = b; band = bandIdx.coerceIn(0, BANDS - 1); confidence = conf; absentFrames = 0
    }

    /** Uit cine sunt (de ex. nu-mi mai văd numărul): o iau de la capăt, cu statistici curate. */
    fun forget() {
        buckets = emptySet(); confidence = 0.0; gain = 1.0; absentFrames = 0
        for (f in 0 until FEATURES) { n[f] = 0.0; mf[f] = 0.0; mc[f] = 0.0; sff[f] = 0.0; scc[f] = 0.0; sfc[f] = 0.0 }
    }

    /** Pentru depanare: cele mai bune 3 (culoare, bandă) după corelație. */
    fun debugTop(): String = (0 until FEATURES).filter { n[it] > 3 }.sortedByDescending { correlation(it) }.take(3)
        .joinToString(" ") { "${hueName(it / BANDS * 15 + 7)}/b${it % BANDS}:r=${"%.2f".format(correlation(it))},n=${n[it].toInt()}" }

    fun describe(): String = if (!known) "încă nu știu ce controlez" else
        "controlez culoarea ${buckets.sorted().joinToString("+") { hueName(it * 15 + 7) }} (banda ${listOf("de sus", "din mijloc", "de jos")[band]}) " +
            "(corelație ${"%.2f".format(confidence)}, mă mișc ×${"%.2f".format(gain)} față de deget)"

    fun export(): String = buildString {
        append("SELF7\n")
        append(buckets.joinToString(",")).append('\t').append(gain).append('\t').append(confidence).append('\t').append(band).append('\n')
        for (b in 0 until FEATURES) append("$b\t${n[b]}\t${mf[b]}\t${mc[b]}\t${sff[b]}\t${scc[b]}\t${sfc[b]}\n")
    }

    fun import(text: String) {
        val lines = text.lines()
        if (lines.firstOrNull() != "SELF7") return
        val head = lines[1].split('\t')
        buckets = head[0].split(',').mapNotNull { it.toIntOrNull() }.toSet()
        gain = head.getOrNull(1)?.toDoubleOrNull() ?: 1.0
        confidence = head.getOrNull(2)?.toDoubleOrNull() ?: 0.0
        band = head.getOrNull(3)?.toIntOrNull()?.coerceIn(0, BANDS - 1) ?: 1
        for (l in lines.drop(2)) {
            val p = l.split('\t')
            if (p.size < 7) continue
            val b = p[0].toIntOrNull() ?: continue
            if (b !in 0 until FEATURES) continue
            n[b] = p[1].toDouble(); mf[b] = p[2].toDouble(); mc[b] = p[3].toDouble()
            sff[b] = p[4].toDouble(); scc[b] = p[5].toDouble(); sfc[b] = p[6].toDouble()
        }
    }
}

/** Nume de culoare în română pentru o nuanță (doar pentru explicații). */
fun hueName(h: Int): String {
    val x = ((h % 360) + 360) % 360
    return when {
        x < 15 || x >= 345 -> "roșu"
        x < 45 -> "portocaliu"
        x < 70 -> "galben"
        x < 100 -> "lime"
        x < 150 -> "verde"
        x < 180 -> "verde-albastru"
        x < 205 -> "turcoaz"
        x < 245 -> "albastru"
        x < 275 -> "mov"
        x < 315 -> "violet"
        else -> "roz"
    }
}

/** Mică utilitate pentru explicații: semnul unei valori ca text. */
internal fun signed(v: Double) = (if (v >= 0) "+" else "") + "%.2f".format(v)

internal fun absf(v: Float) = abs(v)
