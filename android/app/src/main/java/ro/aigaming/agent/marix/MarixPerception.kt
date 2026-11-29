package ro.aigaming.agent.marix

import android.graphics.Rect
import ro.aigaming.agent.vision.Frame
import ro.aigaming.agent.vision.OcrWord
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * „Ochii” MARIX — percepție UNIVERSALĂ, fără nimic specific unui joc:
 *  - textul de pe ecran (cuvinte → identitatea ecranului, rânduri → butoane posibile),
 *  - zone colorate care arată a butoane/icoane,
 *  - numerele (monede, diamante, scor) cu poziția lor — din ele vine recompensa,
 *  - elementul care se mișcă (ac, săgeată, cursor) — pentru temporizare,
 *  - cuvinte de victorie / înfrângere.
 */
class MarixPerception {
    private var prevGray: IntArray? = null

    companion object {
        private val SUCCESS = setOf("COMPLETED", "COMPLETE", "VICTORY", "WIN", "WON", "DEFEATED", "CLEAR", "CLEARED",
            "SUCCESS", "PERFECT", "EXCELLENT", "AWESOME", "AMAZING")
        private val FAILURE = setOf("FAILED", "FAIL", "LOSE", "LOST", "OVER", "RETRY", "TRY")
        private val NUMBER = Regex("^[0-9][0-9.,]{0,9}$")
    }

    fun observe(
        f: Frame, now: Long, lines: List<OcrWord>, hH: FloatArray, hS: FloatArray, hV: FloatArray,
        hash: Long, gameplay: Boolean, overlay: Rect?,
    ): MarixObservation {
        val w = f.screenWidth.toFloat()
        val h = f.screenHeight.toFloat()
        val usable = lines.filter { l ->
            val b = l.box
            b.centerY() > h * 0.035f && (overlay == null || !Rect.intersects(overlay, b)) &&
                l.text.trim().uppercase().let { it != "AI" && !it.startsWith("🎮") }
        }

        // ---- cuvinte (identitatea ecranului) + titlu
        val tokens = HashSet<String>()
        for (l in usable) if (l.isLine) for (t in l.text.uppercase().split(Regex("[^A-ZĂÂÎȘȚ]+"))) if (t.length >= 3) tokens += t
        val titleLine = usable.filter { it.isLine && it.text.count { c -> c.isLetter() } >= 3 }.maxByOrNull { it.box.height() }
        val title = titleLine?.text?.trim()?.take(32) ?: ""

        // ---- butoane posibile: rânduri de text
        val cands = ArrayList<Candidate>()
        val textBoxes = ArrayList<Rect>()
        for (l in usable) {
            if (!l.isLine) continue
            val t = l.text.trim()
            if (t.count { it.isLetter() } < 2 || t.length > 26) continue
            val key = "t:" + t.uppercase().replace(Regex("[^A-Z0-9ĂÂÎȘȚ&]+"), " ").trim()
            if (cands.any { it.key == key }) continue
            cands += Candidate(key, t, l.box.exactCenterX(), l.box.exactCenterY(), Candidate.Kind.TEXT,
                floatArrayOf(l.box.left.toFloat(), l.box.top.toFloat(), l.box.right.toFloat(), l.box.bottom.toFloat()))
            textBoxes += l.box
        }

        // ---- butoane/icoane colorate fără text
        val fw = f.width
        val mask = BooleanArray(fw * f.height)
        val y0 = (f.height * 0.05f).toInt()
        for (y in y0 until f.height) for (x in 0 until fw) {
            val i = y * fw + x
            mask[i] = hS[i] > 0.45f && hV[i] > 0.5f
        }
        val area = fw * f.height
        val blobs = components(mask, fw, f.height, (area * 0.003f).toInt())
            .filter { b ->
                val bw = b[2] - b[0] + 1; val bh = b[3] - b[1] + 1
                val a = bw * bh
                a <= area * 0.15f && bw.toFloat() / bh in 0.25f..8f
            }
            .sortedByDescending { (it[2] - it[0]) * (it[3] - it[1]) }
        var added = 0
        var panels = 0
        for (b in blobs) {
            val cx = f.toScreenX((b[0] + b[2]) / 2f)
            val cy = f.toScreenY((b[1] + b[3]) / 2f)
            val r = Rect(f.toScreenX(b[0].toFloat()).toInt(), f.toScreenY(b[1].toFloat()).toInt(),
                f.toScreenX(b[2] + 1f).toInt(), f.toScreenY(b[3] + 1f).toInt())
            if (textBoxes.any { Rect.intersects(it, r) }) {
                // un PANOU mare (fereastră) cu text: butonul de închidere stă de obicei în colțul lui de sus
                if (r.width() > w * 0.4f && panels < 2) {
                    panels++
                    cands += Candidate("pc:${(r.right / w * 6).toInt()},${(r.top / h * 12).toInt()}", "colțul ferestrei (dreapta-sus)",
                        r.right - w * 0.045f, r.top + h * 0.02f, Candidate.Kind.TAP_SCREEN)
                }
                continue        // e deja un buton cu text
            }
            if (overlay != null && Rect.intersects(overlay, r)) continue
            val (shape, hueB) = shapePrint(mask, hH, fw, b)
            val gx = (cx / w * 6).toInt(); val gy = (cy / h * 12).toInt()
            cands += Candidate("b:$gx,$gy:$hueB:$shape", "obiect ${hueNameShort(hueB)} formă $shape ($gx,$gy)", cx, cy, Candidate.Kind.BLOB,
                floatArrayOf(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat()))
            if (++added >= 6) break
        }

        // ---- gesturi generale
        cands += Candidate("hold", "ține apăsat (mijloc)", w * 0.5f, h * 0.6f, Candidate.Kind.HOLD)
        cands += Candidate("tap", "atinge ecranul (jos)", w * 0.5f, h * 0.82f, Candidate.Kind.TAP_SCREEN)
        cands += Candidate("back", "înapoi (tasta BACK)", w * 0.5f, h * 0.5f, Candidate.Kind.BACK)
        cands += Candidate("swipe_up", "glisează în sus", w * 0.5f, h * 0.6f, Candidate.Kind.SWIPE_UP)
        // colțurile: acolo stau de obicei săgețile „înapoi”, „închide”, setările (adesea albe, fără culoare)
        cands += Candidate("corner:tl", "colțul stânga-sus", w * 0.09f, h * 0.065f, Candidate.Kind.TAP_SCREEN)
        cands += Candidate("corner:tr", "colțul dreapta-sus", w * 0.91f, h * 0.065f, Candidate.Kind.TAP_SCREEN)

        // ---- numere (pentru recompense)
        val numbers = ArrayList<NumberReading>()
        for (l in usable) {
            if (l.isLine) continue
            val t = l.text.trim().replace(" ", "")
            if (!NUMBER.matches(t)) continue
            val v = t.replace(".", "").replace(",", "").toLongOrNull() ?: continue
            val slot = "${(l.box.exactCenterX() / w * 10).toInt()},${(l.box.exactCenterY() / h * 20).toInt()}"
            numbers += NumberReading(slot, v)
        }

        // ---- victorie / înfrângere
        val outcome = when {
            tokens.any { it in SUCCESS } -> 1
            tokens.any { it in FAILURE } -> -1
            else -> 0
        }

        return MarixObservation(now, hash, tokens, cands, numbers, motion(f, cands, overlay), gameplay, outcome, title,
            MarixVision.palette(f.width, f.height, hH, hS, hV))
    }

    /** Elementul care se mișcă (cea mai mare zonă de schimbare, în afara butoanelor). */
    private fun motion(f: Frame, cands: List<Candidate>, overlay: Rect?): MarixObservation.Motion? {
        val n = f.pixels.size
        val gray = IntArray(n) { f.gray(it) }
        val prev = prevGray
        prevGray = gray
        if (prev == null || prev.size != n) return null
        val w = f.width
        val mask = BooleanArray(n)
        val boxes = cands.mapNotNull { it.box }
        for (i in 0 until n) {
            if (abs(gray[i] - prev[i]) <= 30) continue
            val sx = f.toScreenX((i % w).toFloat()); val sy = f.toScreenY((i / w).toFloat())
            if (boxes.any { sx in it[0]..it[2] && sy in it[1]..it[3] }) continue
            if (overlay != null && overlay.contains(sx.toInt(), sy.toInt())) continue
            mask[i] = true
        }
        val comps = components(mask, w, f.height, 8)
        val big = comps.maxByOrNull { (it[2] - it[0] + 1) * (it[3] - it[1] + 1) } ?: return null
        if ((big[2] - big[0] + 1) * (big[3] - big[1] + 1) > n * 0.15f) return null // tot ecranul se mișcă: nu e „un element”
        return MarixObservation.Motion(f.toScreenX((big[0] + big[2]) / 2f), f.toScreenY((big[1] + big[3]) / 2f))
    }

    fun reset() { prevGray = null }

    /**
     * „Amprenta formei”: obiectul pe o grilă 4×4 (1 = plin, 0 = gol — de ex. un „X” alb tăiat într-un cerc colorat),
     * ca număr hex de 4 cifre, + nuanța dominantă (30°). Aceeași formă arată la fel pe orice ecran și în orice joc.
     */
    private fun shapePrint(mask: BooleanArray, hH: FloatArray, w: Int, b: IntArray): Pair<String, Int> {
        var bits = 0
        val bw = b[2] - b[0] + 1; val bh = b[3] - b[1] + 1
        val hist = IntArray(12)
        for (gy in 0 until 4) for (gx in 0 until 4) {
            var on = 0; var all = 0
            for (y in b[1] + gy * bh / 4 until b[1] + (gy + 1) * bh / 4) for (x in b[0] + gx * bw / 4 until b[0] + (gx + 1) * bw / 4) {
                all++
                val i = y * w + x
                if (mask[i]) { on++; hist[(hH[i] / 30f).toInt().coerceIn(0, 11)]++ }
            }
            if (all > 0 && on * 2 >= all) bits = bits or (1 shl (gy * 4 + gx))
        }
        return String.format("%04x", bits) to hist.indices.maxByOrNull { hist[it] }!!
    }

    private fun hueNameShort(h30: Int) = hueName(h30 * 30 + 8)

    private fun components(mask: BooleanArray, w: Int, h: Int, minArea: Int): List<IntArray> {
        val seen = BooleanArray(mask.size)
        val stack = IntArray(mask.size)
        val out = ArrayList<IntArray>()
        for (s in mask.indices) {
            if (!mask[s] || seen[s]) continue
            var sp = 0; stack[sp++] = s; seen[s] = true
            var a = 0; var minX = w; var minY = h; var maxX = 0; var maxY = 0
            while (sp > 0) {
                val i = stack[--sp]; val x = i % w; val y = i / w
                a++
                minX = min(minX, x); maxX = max(maxX, x); minY = min(minY, y); maxY = max(maxY, y)
                if (x > 0 && mask[i - 1] && !seen[i - 1]) { seen[i - 1] = true; stack[sp++] = i - 1 }
                if (x < w - 1 && mask[i + 1] && !seen[i + 1]) { seen[i + 1] = true; stack[sp++] = i + 1 }
                if (y > 0 && mask[i - w] && !seen[i - w]) { seen[i - w] = true; stack[sp++] = i - w }
                if (y < h - 1 && mask[i + w] && !seen[i + w]) { seen[i + w] = true; stack[sp++] = i + w }
            }
            if (a >= minArea) out += intArrayOf(minX, minY, maxX, maxY)
        }
        return out
    }
}
