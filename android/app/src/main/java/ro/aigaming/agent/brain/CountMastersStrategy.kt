package ro.aigaming.agent.brain

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import org.json.JSONObject
import ro.aigaming.agent.control.GameAccessibilityService
import ro.aigaming.agent.marix.Candidate
import ro.aigaming.agent.marix.MarixCore
import ro.aigaming.agent.marix.MarixDecision
import ro.aigaming.agent.marix.MarixPerception
import ro.aigaming.agent.memory.GameMemory
import ro.aigaming.agent.vision.Vision
import ro.aigaming.agent.vision.Frame
import ro.aigaming.agent.vision.Ocr
import ro.aigaming.agent.vision.OcrWord
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * „Creierul” dedicat pentru Count Masters (Crowd Runner 3D).
 *
 * Ce face:
 *  1. ține degetul apăsat ca mulțimea să alerge („HOLD & MOVE”) și îl mută stânga/dreapta;
 *  2. citește numerele de pe porți (+80, x3...) și mărimea mulțimii, apoi alege poarta
 *     care dă cea mai mare armată;
 *  3. ocolește cilindrii mov cu țepi și ferăstraiele;
 *  4. la final („TAP TO CHOOSE”) apasă când săgeata e pe segmentul verde-închis (+80);
 *  5. apasă „NEXT LEVEL” / „CONTINUE” / „NO THANKS” (niciodată butoane cu bani reali).
 *
 * Culorile au fost măsurate din capturi reale ale jocului (ecran 1080×2340).
 */
class CountMastersStrategy(ctx: GameContext, memory: GameMemory) : Strategy(ctx, memory) {
    override val id = "count_masters"
    override val title = "Count Masters (creier dedicat)"
    override val description = "Ține degetul apăsat și conduce mulțimea: citește porțile și alege cea mai mare armată, " +
        "ocolește țepii și ferăstraiele, nimerește +80 la final și trece la nivelul următor."
    override val stepDelayMs: Long = 10L
    override val allowAntiStuck = false

    // ------------------------------------------------------------------ date
    private data class Gate(val op: Char, val n: Int, val u: Float, val y: Float, val text: String)
    private class Snapshot(val time: Long, val lines: List<OcrWord>, val gates: List<Gate>, val count: Int?)
    private data class Crowd(val cx: Float, val cy: Float, val top: Float, val bottom: Float,
                             val left: Float, val right: Float, val rowY: Int)
    private data class Obstacle(val uL: Float, val uR: Float, val y: Float, val kind: String)

    private val ocr: Ocr? = try { Ocr() } catch (e: Throwable) { null }
    private val exec = Executors.newSingleThreadExecutor()
    @Volatile private var ocrBusy = false
    @Volatile private var lastRaw: Snapshot? = null
    @Volatile private var lastGates: Snapshot? = null
    @Volatile private var ocrCount: Int? = null
    private var lastOcrStart = 0L
    private var pass = 0

    private var holding = false
    private var fingerX = 0f
    private var fingerY = 0f
    private var targetU = 0.5f
    private var targetUntil = 0L
    private var targetInfo = ""
    private var lastCrowdU = 0.5f
    private var lastButtonTap = 0L

    private var prevArrowX = -1f
    private var prevArrowT = 0L
    private var meterSince = 0L

    private val st = memory.strategyState(id)
    private var levels = st.optInt("levels", 0)
    private var bestCrowd = st.optInt("best", 0)
    private var meterAdvanceMs = st.optLong("meterAdvance", 110L)

    // Parametri pe care AI-ul și-i reglează singur din greșeli (salvați între sesiuni)
    private var avoidMargin = st.optDouble("avoidMargin", 0.03).toFloat()   // distanța de siguranță față de obstacole
    private var lookahead = st.optDouble("lookahead", 0.38).toFloat()       // cât de departe în față se uită (fracție din ecran)
    private var hits = st.optInt("hits", 0)

    // pentru detectarea „loviturilor”: mărimea mulțimii în timp + când a fost un obstacol aproape
    private var lastCountSeen: Int? = null
    private var lastCountTime = 0L
    private var lastObstacleNear = 0L
    private var lastEnemySeen = 0L
    private var lastSubtractGate = 0L
    private var lastObstacleKinds = ""

    // ███ MARIX: meniurile, butoanele noi, recompensele și temporizarea le ÎNVAȚĂ singur.
    // (regulile vechi, scrise de mână, rămân doar ca rezervă dacă MARIX e oprit)
    private val useMarix = memory.strategyState(id).optBoolean("useMarix", true)
    private val marix = MarixCore().also { m ->
        memory.strategyState("marix").optString("data").takeIf { it.isNotBlank() }?.let { runCatching { m.import(it) } }
    }
    private val marixEyes = MarixPerception()
    private var lastMarixAct = 0L
    private var noCrowdSince = 0L
    private var marixHolding = false
    private var lastOutcomeTitle = ""
    private var lastSavedDecisions = -1

    // HSV calculat o dată pe cadru (pe imaginea mică de analiză)
    private var hH = FloatArray(0)
    private var hS = FloatArray(0)
    private var hV = FloatArray(0)

    // ------------------------------------------------------------------ decizie
    override fun decide(frame: Frame): Decision {
        val now = SystemClock.uptimeMillis()
        computeHsv(frame)
        maybeStartOcr(frame, now)
        val w = frame.screenWidth.toFloat()
        val h = frame.screenHeight.toFloat()
        if (fingerY == 0f) { fingerX = w * 0.5f; fingerY = h * 0.6f }
        val raw = lastRaw?.takeIf { now - it.time < 1500 }

        if (!useMarix) {
            // 1. butoane de meniu (NEXT LEVEL, CONTINUE...) — reguli scrise de mână (rezervă)
            if (raw != null && now - lastButtonTap > 1800) {
                buttonDecision(raw, now)?.let { holding = false; return it }
            }
            if (raw != null && now - lastButtonTap > 1500) {
                islandDecision(frame, raw, now)?.let { holding = false; return it }
            }
            gaugeDecision(frame, now)?.let { holding = false; return it }
        }

        // 2. „TAP TO CHOOSE” (bonusul de la final)
        meterDecision(frame, now, w, h)?.let { holding = false; return it }
        meterSince = 0L

        // 3. alergare
        val crowd = findCrowd(frame)
        if (useMarix) {
            if (crowd != null) {
                noCrowdSince = 0L
                marixHolding = false
                marixEyes.reset()
                lastOutcomeTitle = ""
                marix.step(ro.aigaming.agent.marix.MarixObservation(now, 0L, emptySet(), emptyList(), gameplay = true)) // „am ajuns în joc” => recompensă
            } else {
                if (noCrowdSince == 0L) noCrowdSince = now
                marixDecision(frame, raw, now, w, h)?.let { return it }
            }
        }
        if (crowd == null) {
            val startScreen = raw != null && raw.has("HOLD") && raw.has("MOVE")
            return keepHolding(w, h, if (startScreen) "Ecranul de start: țin degetul apăsat ca să pornesc nivelul."
            else "Nu văd mulțimea (animație / luptă) — țin degetul apăsat.", if (startScreen) "start" else "tranziție")
        }
        return runDecision(frame, crowd, now, w, h)
    }

    private fun keepHolding(w: Float, h: Float, why: String, state: String): Decision {
        if (!holding) {
            holding = true
            fingerX = w * 0.5f
            fingerY = h * 0.6f
            return Decision(listOf(Action.Hold(fingerX, fingerY)), why, id, 0.6f, state)
        }
        return Decision(listOf(Action.MoveHeld(fingerX, fingerY, 60)), why, id, 0.5f, state)
    }

    private fun runDecision(frame: Frame, crowd: Crowd, now: Long, w: Float, h: Float): Decision {
        val edges = roadEdgesNear(frame, crowd.rowY) ?: (0f to w)
        val roadW = max(1f, edges.second - edges.first)
        val crowdU = ((crowd.cx - edges.first) / roadW).coerceIn(0f, 1f)
        lastCrowdU = crowdU
        val half = ((crowd.right - crowd.left) / 2f / roadW).coerceIn(0.06f, 0.3f)

        // --- AUTO-ÎNVĂȚARE: a scăzut armata lângă un obstacol? => ne ferim mai larg data viitoare
        var hitNote = ""
        var hitEvent = ""
        if (enemyVisible(frame)) lastEnemySeen = now
        val c = ocrCount
        if (c != null && c != lastCountSeen) {
            val prev = lastCountSeen
            if (prev != null && now - lastCountTime < 2500 && c < prev * 0.85f && prev - c >= 5 &&
                now - lastObstacleNear < 1800 && now - lastEnemySeen > 2000 && now - lastSubtractGate > 2000) {
                hits++
                avoidMargin = min(0.16f, avoidMargin + 0.02f)
                lookahead = min(0.55f, lookahead + 0.03f)
                save()
                hitEvent = "hit"
                hitNote = "AU: am pierdut ${prev - c} oameni la $lastObstacleKinds! Învăț: ocolesc mai larg " +
                    "(marjă ${"%.2f".format(avoidMargin)}, privesc ${(lookahead * 100).toInt()}% înainte). "
            }
            lastCountSeen = c
            lastCountTime = now
        }

        // --- porți: alegem poarta cu cea mai mare armată rezultată
        val count = ocrCount ?: 10
        val gs = lastGates?.takeIf { now - it.time < 1100 }
        var gateText = ""
        if (gs != null) {
            val ahead = gs.gates.filter { it.y < crowd.top + h * 0.05f }
            if (ahead.isNotEmpty()) {
                val rowY = ahead.maxOf { it.y }
                val row = ahead.filter { abs(it.y - rowY) < h * 0.05f }
                val scored = row.map { it to apply(it.op, it.n, count) }
                val best = scored.maxWithOrNull(compareBy<Pair<Gate, Double>> { it.second }.thenBy { -abs(it.first.u - crowdU) })
                if (best != null) {
                    if (best.first.op == '-' || best.first.op == '/') lastSubtractGate = now
                    targetU = best.first.u.coerceIn(0.08f, 0.92f)
                    targetUntil = now + 1400
                    targetInfo = scored.joinToString(" | ") { "${it.first.text}→${it.second.toInt()}" } +
                        " ⇒ aleg ${best.first.text}"
                    gateText = targetInfo
                }
            }
        }
        var desired = if (now < targetUntil) targetU else 0.5f

        // --- obstacole: căutăm cea mai apropiată poziție liberă
        val obstacles = findObstacles(frame, crowd, h)
        fun blocked(u: Float) = obstacles.any { u >= it.uL - half - avoidMargin && u <= it.uR + half + avoidMargin }
        val near = obstacles.filter { it.y > crowd.top - h * 0.12f && crowdU >= it.uL - half && crowdU <= it.uR + half }
        if (near.isNotEmpty()) { lastObstacleNear = now; lastObstacleKinds = near.joinToString { it.kind } }
        var avoidNote = ""
        if (obstacles.isNotEmpty() && blocked(desired)) {
            var bestU = -1f
            var bestD = 9f
            var u = 0.1f
            while (u <= 0.9f) {
                if (!blocked(u)) {
                    val d = abs(u - desired) + 0.3f * abs(u - crowdU)
                    if (d < bestD) { bestD = d; bestU = u }
                }
                u += 0.025f
            }
            if (bestU >= 0f) {
                avoidNote = "Ocolesc ${obstacles.joinToString { it.kind }.take(60)}."
                desired = bestU
            }
        }

        // --- mutarea degetului (control proporțional)
        val errPx = (desired - crowdU) * roadW
        val dx = (errPx * 0.7f).coerceIn(-150f, 150f)
        val reason = buildString {
            append(hitNote)
            append("Mulțime ≈$count. ")
            if (gateText.isNotEmpty()) append("Porți: $gateText. ")
            if (avoidNote.isNotEmpty()) append(avoidNote).append(' ')
            append("Poziție ${(crowdU * 100).toInt()}% → țintă ${(desired * 100).toInt()}%.")
        }
        if (!holding) {
            holding = true
            fingerX = w * 0.5f; fingerY = h * 0.6f
            return Decision(listOf(Action.Hold(fingerX, fingerY)), reason, id, 0.7f, "alergare", event = hitEvent)
        }
        val nx = fingerX + dx
        if (nx < w * 0.1f || nx > w * 0.9f) {
            fingerX = w * 0.5f
            return Decision(listOf(Action.Release, Action.Hold(fingerX, fingerY)),
                "Degetul a ajuns la marginea ecranului — îl repun la mijloc. $reason", id, 0.6f, "alergare", event = hitEvent)
        }
        fingerX = nx
        return Decision(listOf(Action.MoveHeld(fingerX, fingerY, 50)), reason, id, 0.75f, "alergare", event = hitEvent)
    }

    private fun apply(op: Char, n: Int, c: Int): Double = when (op) {
        '+' -> (c + n).toDouble()
        '-' -> (c - n).toDouble()
        'x' -> (c.toDouble() * n)
        '/' -> if (n > 0) c.toDouble() / n else c.toDouble()
        else -> c.toDouble()
    }

    // ------------------------------------------------------------------ butoane
    private fun Snapshot.has(word: String) = lines.any { it.isLine && it.text.uppercase().contains(word) }

    private fun buttonDecision(raw: Snapshot, now: Long): Decision? {
        val forbidden = listOf("BUY", "$", "€", "PURCHASE", "PRICE", "SUBSCRIBE", "INSTALL", "LEI", "RON", "VIP")
        val wanted = listOf(
            "NEXT LEVEL" to "level_complete", "NO THANKS" to "", "NO, THANKS" to "", "TAP TO CONTINUE" to "",
            "CONTINUE" to "", "SKIP" to "", "TRY AGAIN" to "game_over", "RETRY" to "game_over",
            "RESTART" to "game_over", "CLOSE" to "",
        )
        for ((word, event) in wanted) {
            val line = raw.lines.firstOrNull { l ->
                val t = l.text.uppercase()
                l.isLine && t.contains(word) && forbidden.none { t.contains(it) } && t.length <= word.length + 12
            } ?: continue
            lastButtonTap = now
            lastRaw = null // nu mai apăsăm pe baza aceleiași citiri
            if (event == "level_complete") {
                levels++
                avoidMargin = max(0.02f, avoidMargin - 0.003f) // a mers bine: relaxăm puțin
                save()
            }
            return Decision(
                listOf(Action.Tap(line.box.exactCenterX(), line.box.exactCenterY())),
                "Văd butonul „${line.text}” — îl apăs.", id, 0.9f, "meniu", event = event,
            )
        }
        return null
    }

    // ------------------------------------------------------------------ MARIX (meniuri, ecrane noi)
    private fun marixDecision(frame: Frame, raw: Snapshot?, now: Long, w: Float, h: Float): Decision? {
        // o scurtă tranziție fără mulțime (animații, luptă) nu e un „meniu”: ținem degetul 2,5 s
        if (now - noCrowdSince < 2500 && (raw == null || raw.lines.none { it.isLine && it.text.count { c -> c.isLetter() } >= 3 })) return null
        // avem nevoie de o citire a ecranului făcută DUPĂ ultima noastră acțiune
        if (raw == null || raw.time < lastMarixAct + 250) {
            return Decision(listOf(Action.Wait(40)), "MARIX citește ecranul…", id, 0.5f, "meniu")
        }
        val overlay = GameAccessibilityService.instance?.overlay?.bounds
        val obs = marixEyes.observe(frame, now, raw.lines, hH, hS, hV, Vision.dhash(frame), false, overlay)
        val d = marix.step(obs) ?: return null
        if (marix.decisions != lastSavedDecisions && marix.decisions % 5 == 0) { lastSavedDecisions = marix.decisions; saveMarix() }
        return when (d) {
            is MarixDecision.Wait -> Decision(listOf(Action.Wait(30)), d.reason, id, 0.5f, "meniu: ${obs.title}")
            is MarixDecision.Act -> {
                lastMarixAct = now
                lastRaw = null
                holding = false
                val c = d.candidate
                val a: Action = when (c.kind) {
                    Candidate.Kind.HOLD -> { holding = true; fingerX = c.x; fingerY = c.y; Action.Hold(c.x, c.y) }
                    Candidate.Kind.BACK -> Action.Key("BACK")
                    else -> Action.Tap(c.x, c.y)
                }
                // victorie/înfrângere: o numărăm o singură dată pe ecranul respectiv
                val ev = if (obs.outcome != 0 && obs.title != lastOutcomeTitle) {
                    lastOutcomeTitle = obs.title
                    if (obs.outcome > 0) { levels++; save(); "level_complete" } else "game_over"
                } else ""
                Decision(listOf(a), d.reason, "marix", 0.7f, "meniu: ${obs.title}", event = ev)
            }
        }
    }

    private fun saveMarix() {
        memory.setStrategyState("marix", JSONObject().put("data", marix.export()))
    }

    override fun knowledgeRules(): List<String> = if (useMarix) marix.rules(12) + marix.lessons.takeLast(5) else emptyList()

    // ------------------------------------------------------------------ insula
    private val fractionRe = Regex("\\d+\\s*/\\s*\\d+")

    /**
     * Count Masters are și o „insulă” unde construiești clădiri cu diamantele câștigate (monedă din joc, nu bani reali).
     *  - „GO TO ISLAND” (tutorial) => apăs BUILD;
     *  - „TAP & BUILD” => apăs pe parcela verde-deschis evidențiată (construiește);
     *  - altfel, pe insulă => mă întorc la nivele cu săgeata din stânga-sus.
     */
    private fun islandDecision(f: Frame, raw: Snapshot, now: Long): Decision? {
        if (raw.has("GO TO ISLAND")) {
            val b = raw.lines.firstOrNull { it.isLine && it.text.trim().uppercase() == "BUILD" } ?: return null
            lastButtonTap = now; lastRaw = null
            return Decision(listOf(Action.Tap(b.box.exactCenterX(), b.box.exactCenterY() - b.box.height() * 2f)),
                "Tutorial „GO TO ISLAND”: apăs BUILD.", id, 0.8f, "insulă")
        }
        val onIsland = raw.lines.any { it.isLine && it.text.uppercase().contains("BUILD") } &&
            raw.lines.any { fractionRe.containsMatchIn(it.text) }
        if (!onIsland) return null
        lastButtonTap = now; lastRaw = null
        if (raw.has("TAP & BUILD") || raw.has("TAP &BUILD") || raw.has("TAP&BUILD")) {
            val w = f.width
            val mask = BooleanArray(w * f.height)
            for (i in mask.indices) mask[i] = hH[i] in 70f..95f && hS[i] > 0.45f && hV[i] > 0.85f
            val tile = blobs(mask, w, f.height, 150).maxByOrNull { (it[2] - it[0]) * (it[3] - it[1]) }
            if (tile != null) {
                return Decision(listOf(Action.Tap(f.toScreenX((tile[0] + tile[2]) / 2f), f.toScreenY((tile[1] + tile[3]) / 2f))),
                    "Insulă: „TAP & BUILD” — construiesc pe parcela evidențiată (cu diamante din joc).", id, 0.8f, "insulă")
            }
        }
        return Decision(listOf(Action.Tap(f.screenWidth * 0.092f, f.screenHeight * 0.062f)),
            "Sunt pe insulă — mă întorc la nivele (săgeata din stânga-sus).", id, 0.7f, "insulă")
    }

    // ------------------------------------------------------------------ indicatorul cu ac (×2 / ×5 / ×3)
    private var prevNeedle = Float.NaN
    private var prevNeedleT = 0L
    private var gaugeSince = 0L

    /**
     * Ecranul de după boss: un ac se mișcă stânga-dreapta peste segmentele ×2 (roșu), ×5 (verde), ×3 (galben).
     * Apăsăm GET când acul (prezis peste ~150 ms, ca să compensăm întârzierea) e pe verde = ×5.
     * Calibrat pe o înregistrare reală: acul baleiază ~27°…147°, segmentul verde ~58°…93°.
     */
    private fun gaugeDecision(f: Frame, now: Long): Decision? {
        val w = f.width
        val y0 = (f.height * 0.3f).toInt()
        val y1 = (f.height * 0.75f).toInt()
        var redYel = 0
        var arcBottom = -1
        for (y in y0 until y1) for (x in 0 until w) {
            val i = y * w + x
            val hh = hH[i]; val s = hS[i]; val v = hV[i]
            val red = (hh <= 28f || hh >= 350f) && s > 0.6f && v > 0.75f
            val yel = hh in 38f..58f && s > 0.55f && v > 0.8f
            if (red || yel) { redYel++; if (y > arcBottom) arcBottom = y }
        }
        if (redYel < 150 || arcBottom < 0) { gaugeSince = 0L; return null }
        // fundal închis (ecranul de recompensă), nu drumul alb din joc
        var dark = 0
        var k = 0
        while (k < hV.size) { if (hV[k] < 0.3f) dark++; k += 7 }
        if (dark < hV.size / 7 * 0.4f) { gaugeSince = 0L; return null }
        // butucul acului: pixeli albi chiar sub arc, pe centru
        var hx = 0f; var hy = 0f; var hn = 0
        for (y in max(0, arcBottom - 12) until min(f.height, arcBottom + 20)) for (x in 0 until w) {
            val i = y * w + x
            if (hS[i] < 0.18f && hV[i] > 0.85f && abs(x - w / 2f) < w * 0.15f) { hx += x; hy += y; hn++ }
        }
        if (hn < 40) return null
        hx /= hn; hy /= hn
        val hubR = kotlin.math.sqrt(hn / Math.PI.toFloat())
        // acul: pixeli albi la distanța 1.25–3 raze de butuc, deasupra lui
        var ax = 0f; var ay = 0f; var an = 0
        val gAngles = ArrayList<Float>()
        for (y in max(0, (hy - hubR * 9).toInt()) until min(f.height, (hy + hubR).toInt())) for (x in 0 until w) {
            val i = y * w + x
            val dx = x - hx; val dy = y - hy
            val d = kotlin.math.sqrt(dx * dx + dy * dy)
            if (hS[i] < 0.18f && hV[i] > 0.85f && d > hubR * 1.25f && d < hubR * 3f && dy < hubR * 0.5f) { ax += dx; ay += dy; an++ }
            if (hH[i] in 95f..140f && hS[i] > 0.5f && hV[i] > 0.55f && dy < 0 && d < hubR * 9f && d > hubR * 3f) {
                gAngles += Math.toDegrees(kotlin.math.atan2(-dy.toDouble(), dx.toDouble())).toFloat()
            }
        }
        if (an < 3 || gAngles.size < 10) return null
        gAngles.sort()
        val gMin = gAngles[(gAngles.size * 0.05f).toInt()]
        val gMax = gAngles[(gAngles.size * 0.95f).toInt().coerceAtMost(gAngles.size - 1)]
        if (gaugeSince == 0L) gaugeSince = now
        val angle = Math.toDegrees(kotlin.math.atan2(-ay.toDouble(), ax.toDouble())).toFloat()
        val haveVel = !prevNeedle.isNaN() && (now - prevNeedleT) in 1L..400L
        val vel = if (haveVel) (angle - prevNeedle) / (now - prevNeedleT) else 0f
        prevNeedle = angle; prevNeedleT = now
        // întârzierea totală (decizie + gest + reacția jocului) ≈ 220 ms => țintim unde VA FI acul
        val predicted = angle + vel * 220f
        val later = angle + vel * 340f
        // butonul GET: cea mai mare zonă verde de sub butuc
        val btn = greenButtonBelow(f, (hy + hubR * 2).toInt())
        val tapX = btn?.first ?: f.toScreenX(hx)
        val tapY = btn?.second ?: f.toScreenY(hy + hubR * 6)
        val margin = (gMax - gMin) * 0.2f
        val inZone = haveVel && predicted in (gMin + margin)..(gMax - margin) && later in gMin..gMax
        if (inZone || now - gaugeSince > 12000) {
            gaugeSince = 0L; prevNeedle = Float.NaN
            lastButtonTap = now
            return Decision(listOf(Action.Tap(tapX, tapY)),
                "Indicator ×2/×5/×3: acul ajunge pe ×5 (verde, ${angle.toInt()}°→${predicted.toInt()}°) — apăs GET!",
                id, 0.85f, "recompensă")
        }
        return Decision(listOf(Action.Wait(10)),
            "Indicator: acul la ${angle.toInt()}°, aștept zona verde ${gMin.toInt()}°–${gMax.toInt()}° (×5).", id, 0.6f, "recompensă")
    }

    private fun greenButtonBelow(f: Frame, yStart: Int): Pair<Float, Float>? {
        val w = f.width
        val mask = BooleanArray(w * f.height)
        for (y in yStart.coerceIn(0, f.height - 1) until f.height) for (x in 0 until w) {
            val i = y * w + x
            mask[i] = hH[i] in 95f..140f && hS[i] > 0.5f && hV[i] > 0.55f
        }
        val b = blobs(mask, w, f.height, 60).maxByOrNull { (it[2] - it[0]) * (it[3] - it[1]) } ?: return null
        return f.toScreenX((b[0] + b[2]) / 2f) to f.toScreenY((b[1] + b[3]) / 2f)
    }

    // ------------------------------------------------------------------ „TAP TO CHOOSE”
    private fun meterDecision(f: Frame, now: Long, w: Float, h: Float): Decision? {
        val y0 = (f.height * 0.33f).toInt()
        val y1 = (f.height * 0.66f).toInt()
        var yellow = 0; var light = 0; var dark = 0
        var dMin = Int.MAX_VALUE; var dMax = -1; var arcBottom = -1
        for (y in y0 until y1) for (x in 0 until f.width) {
            val i = y * f.width + x
            val hh = hH[i]; val s = hS[i]; val v = hV[i]
            if (s < 0.4f) continue
            when {
                hh in 38f..58f && v >= 0.85f -> { yellow++; if (y > arcBottom) arcBottom = y }
                hh in 65f..88f && v >= 0.7f -> { light++; if (y > arcBottom) arcBottom = y }
                hh in 95f..140f && v in 0.45f..0.8f -> {
                    dark++; if (x < dMin) dMin = x; if (x > dMax) dMax = x; if (y > arcBottom) arcBottom = y
                }
            }
        }
        if (yellow < 15 || light < 10 || dark < 8) return null
        if (meterSince == 0L) meterSince = now
        val darkL = f.toScreenX(dMin.toFloat())
        val darkR = f.toScreenX(dMax + 1f)
        val tapX = w * 0.5f
        val tapY = h * 0.82f
        if (now - meterSince > 6000) {
            meterSince = 0L
            return Decision(listOf(Action.Tap(tapX, tapY)), "Bonus: nu prind săgeata de 6 s — apăs oricum.", id, 0.4f, "bonus")
        }
        // săgeata (triunghi albastru sub arc), căutată pe imaginea mare pentru precizie
        val arrowX = findArrowX(f.bitmap, f.toScreenY(arcBottom.toFloat()), h, w)
        if (arrowX == null) {
            return Decision(listOf(Action.Wait(20)), "Bonus „TAP TO CHOOSE”: caut săgeata…", id, 0.5f, "bonus")
        }
        val vel = if (prevArrowX >= 0 && (now - prevArrowT) in 1L..400L) (arrowX - prevArrowX) / (now - prevArrowT) else 0f
        prevArrowX = arrowX; prevArrowT = now
        val predicted = arrowX + vel * meterAdvanceMs
        val margin = (darkR - darkL) * 0.25f
        return if (predicted in (darkL + margin)..(darkR - margin)) {
            meterSince = 0L; prevArrowX = -1f
            Decision(listOf(Action.Tap(tapX, tapY)),
                "Bonus: săgeata ajunge pe segmentul verde-închis (cel mai mare bonus) — APĂS!", id, 0.85f, "bonus")
        } else {
            Decision(listOf(Action.Wait(10)),
                "Bonus: aștept săgeata pe verde-închis (săgeata ${arrowX.toInt()}, ținta ${darkL.toInt()}–${darkR.toInt()}).",
                id, 0.6f, "bonus")
        }
    }

    private fun findArrowX(bmp: Bitmap, arcBottomScreen: Float, h: Float, w: Float): Float? {
        val sy = bmp.height / h
        val sx = bmp.width / w
        val top = (arcBottomScreen * sy).toInt().coerceIn(0, bmp.height - 1)
        val bottom = ((arcBottomScreen + h * 0.07f) * sy).toInt().coerceIn(top + 1, bmp.height)
        val rows = bottom - top
        val px = IntArray(bmp.width * rows)
        bmp.getPixels(px, 0, bmp.width, 0, top, bmp.width, rows)
        var sum = 0L; var n = 0
        val hsv = FloatArray(3)
        for (i in px.indices) {
            rgbToHsv(px[i], hsv)
            if (hsv[0] in 196f..212f && hsv[1] >= 0.5f && hsv[2] >= 0.85f) { sum += i % bmp.width; n++ }
        }
        if (n < 6) return null
        return (sum.toFloat() / n) / sx
    }

    // ------------------------------------------------------------------ mulțimea
    private fun findCrowd(f: Frame): Crowd? {
        val y0 = (f.height * 0.35f).toInt()
        val y1 = (f.height * 0.95f).toInt()
        var n = 0; var sx = 0L; var sy = 0L
        val rowCount = IntArray(f.height)
        val xs = ArrayList<Int>()
        for (y in y0 until y1) for (x in 0 until f.width) {
            val i = y * f.width + x
            if (hH[i] in 214f..238f && hS[i] >= 0.45f && hV[i] >= 0.75f) {
                n++; sx += x; sy += y; rowCount[y]++
                if (n % 3 == 0) xs += x
            }
        }
        if (n < 25 || xs.isEmpty()) return null
        var top = y0
        while (top < y1 && rowCount[top] < 2) top++
        var bottom = y1 - 1
        while (bottom > top && rowCount[bottom] < 2) bottom--
        xs.sort()
        val left = xs[(xs.size * 0.05f).toInt()]
        val right = xs[min(xs.size - 1, (xs.size * 0.95f).toInt())]
        val cyRow = (sy / n).toInt()
        return Crowd(f.toScreenX(sx.toFloat() / n), f.toScreenY(cyRow.toFloat()), f.toScreenY(top.toFloat()),
            f.toScreenY(bottom.toFloat()), f.toScreenX(left.toFloat()), f.toScreenX(right + 1f), cyRow)
    }

    /** Marginile drumului (alb/gri deschis) pe un rând al imaginii de analiză, în pixeli reali. */
    private fun roadEdges(f: Frame, row: Int): Pair<Float, Float>? {
        if (row !in 0 until f.height) return null
        var l = -1; var r = -1
        for (x in 0 until f.width) {
            val i = row * f.width + x
            if (hS[i] <= 0.12f && hV[i] >= 0.78f) { if (l < 0) l = x; r = x }
        }
        if (l < 0 || r - l < f.width * 0.25f) return null
        return f.toScreenX(l.toFloat()) to f.toScreenX(r + 1f)
    }

    private fun roadEdgesNear(f: Frame, row: Int): Pair<Float, Float>? {
        for (d in 0..12) {
            roadEdges(f, row + d)?.let { return it }
            roadEdges(f, row - d)?.let { return it }
        }
        return null
    }

    // ------------------------------------------------------------------ obstacole
    private fun findObstacles(f: Frame, crowd: Crowd, h: Float): List<Obstacle> {
        val yTop = ((crowd.top - h * lookahead) / f.scaleY).toInt().coerceAtLeast((f.height * 0.12f).toInt())
        val yBot = ((crowd.bottom + h * 0.02f) / f.scaleY).toInt().coerceAtMost(f.height - 1)
        if (yBot <= yTop) return emptyList()
        val w = f.width
        val purple = BooleanArray(w * f.height)
        val saw = BooleanArray(w * f.height)
        val metal = BooleanArray(w * f.height)
        for (y in yTop..yBot) for (x in 0 until w) {
            val i = y * w + x
            val hh = hH[i]; val s = hS[i]; val v = hV[i]
            if (hh in 245f..280f && s >= 0.3f && v in 0.25f..0.75f) purple[i] = true
            else if ((hh <= 12f || hh >= 350f) && s in 0.35f..0.62f && v >= 0.85f) saw[i] = true
            else if (hh in 190f..235f && s in 0.1f..0.42f && v in 0.18f..0.5f) metal[i] = true
        }
        val out = ArrayList<Obstacle>()
        for ((mask, kind, minArea, grow) in listOf(
            Quad(purple, "țepi", 40, 1.0f), Quad(saw, "ferăstrău", 12, 3.2f), Quad(metal, "ciocan", 60, 1.2f))) {
            for (b in blobs(mask, w, f.height, minArea)) {
                val bw = b[2] - b[0] + 1
                val bh = b[3] - b[1] + 1
                if (kind == "ciocan" && (bw < 6 || bh > bw * 3.5f)) continue // stâlpii porților sunt subțiri și înalți
                val cx = (b[0] + b[2]) / 2f
                val halfW = (b[2] - b[0] + 1) / 2f * grow
                val edges = roadEdgesNear(f, b[3] + 2) ?: continue
                val rw = max(1f, edges.second - edges.first)
                val uL = (f.toScreenX(cx - halfW) - edges.first) / rw
                val uR = (f.toScreenX(cx + halfW) - edges.first) / rw
                out += Obstacle(uL, uR, f.toScreenY(b[3].toFloat()), kind)
            }
        }
        return out
    }

    private data class Quad(val mask: BooleanArray, val kind: String, val minArea: Int, val grow: Float)

    /** Zone conectate dintr-o mască: [minX, minY, maxX, maxY]. */
    private fun blobs(mask: BooleanArray, w: Int, h: Int, minArea: Int): List<IntArray> {
        val seen = BooleanArray(mask.size)
        val stack = IntArray(mask.size)
        val out = ArrayList<IntArray>()
        for (s in mask.indices) {
            if (!mask[s] || seen[s]) continue
            var sp = 0; stack[sp++] = s; seen[s] = true
            var area = 0; var minX = w; var minY = h; var maxX = 0; var maxY = 0
            while (sp > 0) {
                val i = stack[--sp]; val x = i % w; val y = i / w
                area++
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
                if (x > 0 && mask[i - 1] && !seen[i - 1]) { seen[i - 1] = true; stack[sp++] = i - 1 }
                if (x < w - 1 && mask[i + 1] && !seen[i + 1]) { seen[i + 1] = true; stack[sp++] = i + 1 }
                if (y > 0 && mask[i - w] && !seen[i - w]) { seen[i - w] = true; stack[sp++] = i - w }
                if (y < h - 1 && mask[i + w] && !seen[i + w]) { seen[i + w] = true; stack[sp++] = i + w }
            }
            if (area >= minArea) out += intArrayOf(minX, minY, maxX, maxY)
        }
        return out
    }

    // ------------------------------------------------------------------ citirea textului (în fundal)
    private fun maybeStartOcr(frame: Frame, now: Long) {
        val o = ocr ?: return
        if (ocrBusy || now - lastOcrStart < 200) return
        ocrBusy = true
        lastOcrStart = now
        val p = if (useMarix && noCrowdSince != 0L) 0 else pass++ % 3 // în meniuri citim tot ecranul de fiecare dată
        val hsvH = hH.copyOf(); val hsvS = hS.copyOf(); val hsvV = hV.copyOf()
        exec.execute {
            try {
                val bmp = frame.bitmap
                val sx = frame.screenWidth.toFloat() / bmp.width
                val sy = frame.screenHeight.toFloat() / bmp.height
                val words: List<OcrWord>
                var offY = 0
                var scale = 1f
                if (p == 0) {
                    words = o.read(bmp)
                } else {
                    val top = (bmp.height * 0.12f).toInt()
                    val bottom = (bmp.height * 0.75f).toInt()
                    val enh = Ocr.enhanceWhiteText(bmp, top, bottom, if (p == 1) 0.30f else 0.36f, 1.5f)
                    words = o.read(enh)
                    enh.recycle()
                    offY = top; scale = 1.5f
                }
                val conv = words.map {
                    val b = it.box
                    OcrWord(it.text, Rect(
                        (b.left / scale * sx).toInt(), ((b.top / scale + offY) * sy).toInt(),
                        (b.right / scale * sx).toInt(), ((b.bottom / scale + offY) * sy).toInt()), it.isLine)
                }
                val gates = parseGates(conv, frame, bmp, hsvH, hsvS, hsvV)
                val count = if (p == 0) parseCount(conv, bmp, sx, sy) else null
                val snap = Snapshot(frame.timestamp, conv, gates, count)
                if (p == 0) lastRaw = snap
                if (gates.isNotEmpty()) lastGates = snap
                if (count != null) {
                    ocrCount = count
                    if (count > bestCrowd) bestCrowd = count
                }
            } catch (_: Throwable) {
            } finally {
                ocrBusy = false
            }
        }
    }

    private fun parseGate(t: String): Pair<Char, Int>? {
        val s = t.trim().replace(" ", "").replace('×', 'x').replace('X', 'x').replace('*', 'x')
            .replace('÷', '/').replace('—', '-').replace('–', '-')
        if (s.length < 2) return null
        val op = s[0]
        if (op !in "+-x/") return null
        val num = s.substring(1).replace('O', '0').replace('o', '0').replace('I', '1').replace('l', '1')
            .replace('S', '5').replace('B', '8')
        val n = num.toIntOrNull() ?: return null
        if (n <= 0 || n > 999) return null
        if ((op == 'x' || op == '/') && n > 20) return null
        return op to n
    }

    /** Porțile = texte de tip +80 / x3 așezate pe fundalul albastru (sau roșu) al unei porți. */
    private fun parseGates(words: List<OcrWord>, f: Frame, bmp: Bitmap,
                           hh: FloatArray, ss: FloatArray, vv: FloatArray): List<Gate> {
        val out = ArrayList<Gate>()
        for (wd in words) {
            if (wd.isLine) continue
            val (op, n) = parseGate(wd.text) ?: continue
            if (!onGateBackground(bmp, wd.box, f.screenWidth.toFloat(), f.screenHeight.toFloat())) continue
            val row = (wd.box.exactCenterY() / f.scaleY).toInt().coerceIn(0, f.height - 1)
            // marginile porții pe acest rând = cât se întinde albastrul porții
            var l = -1; var r = -1
            for (x in 0 until f.width) {
                val i = row * f.width + x
                val isGate = (hh[i] in 185f..215f && ss[i] in 0.2f..0.7f && vv[i] >= 0.9f) ||
                    ((hh[i] <= 15f || hh[i] >= 345f) && ss[i] in 0.25f..0.75f && vv[i] >= 0.8f)
                val isText = ss[i] < 0.2f && vv[i] > 0.9f
                if (isGate || isText) { if (l < 0) l = x; r = x }
            }
            if (l < 0 || r - l < f.width * 0.2f) continue
            val left = f.toScreenX(l.toFloat())
            val right = f.toScreenX(r + 1f)
            val u = (wd.box.exactCenterX() - left) / max(1f, right - left)
            out += Gate(op, n, u.coerceIn(0f, 1f), wd.box.exactCenterY(), wd.text.trim())
        }
        return out
    }

    private fun onGateBackground(bmp: Bitmap, box: Rect, sw: Float, sh: Float): Boolean {
        val sx = bmp.width / sw
        val sy = bmp.height / sh
        val cx = box.exactCenterX(); val cy = box.exactCenterY()
        val hw = box.width() * 0.75f; val hh = box.height() * 0.8f
        val pts = listOf(cx - hw to cy, cx + hw to cy, cx to cy - hh, cx to cy + hh,
            cx - hw to cy - hh, cx + hw to cy - hh, cx - hw to cy + hh, cx + hw to cy + hh)
        val hsv = FloatArray(3)
        var good = 0
        for ((x, y) in pts) {
            val px = (x * sx).toInt(); val py = (y * sy).toInt()
            if (px !in 0 until bmp.width || py !in 0 until bmp.height) continue
            rgbToHsv(bmp.getPixel(px, py), hsv)
            val cyan = hsv[0] in 185f..215f && hsv[1] in 0.2f..0.7f && hsv[2] >= 0.85f
            val red = (hsv[0] <= 15f || hsv[0] >= 345f) && hsv[1] in 0.25f..0.75f && hsv[2] >= 0.75f
            if (cyan || red) good++
        }
        return good >= 4
    }

    /** Mărimea mulțimii: numărul alb din bula albastră de deasupra ei. */
    private fun parseCount(words: List<OcrWord>, bmp: Bitmap, sx: Float, sy: Float): Int? {
        val hsv = FloatArray(3)
        var best: Int? = null
        var bestY = -1
        for (wd in words) {
            if (wd.isLine) continue
            val t = wd.text.trim()
            if (!t.all { it.isDigit() } || t.isEmpty() || t.length > 4) continue
            val b = wd.box
            var blue = 0
            for ((x, y) in listOf(b.left - 4 to b.centerY(), b.right + 4 to b.centerY(),
                b.centerX() to b.top - 3, b.centerX() to b.bottom + 3)) {
                val px = (x / sx).toInt(); val py = (y / sy).toInt()
                if (px !in 0 until bmp.width || py !in 0 until bmp.height) continue
                rgbToHsv(bmp.getPixel(px, py), hsv)
                if (hsv[0] in 194f..214f && hsv[1] >= 0.45f && hsv[2] >= 0.8f) blue++
            }
            if (blue >= 2 && b.centerY() > bestY && b.centerY() > bmp.height * sy * 0.3f) {
                best = t.toIntOrNull(); bestY = b.centerY()
            }
        }
        return best
    }

    // ------------------------------------------------------------------ utilitare
    private fun computeHsv(f: Frame) {
        val n = f.pixels.size
        if (hH.size != n) { hH = FloatArray(n); hS = FloatArray(n); hV = FloatArray(n) }
        val tmp = FloatArray(3)
        for (i in 0 until n) {
            rgbToHsv(f.pixels[i], tmp)
            hH[i] = tmp[0]; hS[i] = tmp[1]; hV[i] = tmp[2]
        }
    }

    private fun rgbToHsv(c: Int, out: FloatArray) {
        val r = ((c shr 16) and 0xff) / 255f
        val g = ((c shr 8) and 0xff) / 255f
        val b = (c and 0xff) / 255f
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val d = mx - mn
        var hue = when {
            d == 0f -> 0f
            mx == r -> 60f * (((g - b) / d) % 6f)
            mx == g -> 60f * (((b - r) / d) + 2f)
            else -> 60f * (((r - g) / d) + 4f)
        }
        if (hue < 0f) hue += 360f
        out[0] = hue
        out[1] = if (mx == 0f) 0f else d / mx
        out[2] = mx
    }

    /** Mulțime roșie (inamici) pe ecran => scăderea armatei e luptă, nu obstacol. */
    private fun enemyVisible(f: Frame): Boolean {
        var n = 0
        val y1 = (f.height * 0.9f).toInt()
        for (i in (f.width * (f.height * 0.15f).toInt()) until f.width * y1) {
            val hh = hH[i]
            if ((hh >= 348f || hh <= 12f) && hS[i] in 0.3f..0.62f && hV[i] in 0.5f..0.8f) n++
        }
        return n > 250
    }

    private fun save() {
        memory.setStrategyState(id, JSONObject().put("levels", levels).put("best", bestCrowd)
            .put("meterAdvance", meterAdvanceMs).put("avoidMargin", avoidMargin.toDouble())
            .put("lookahead", lookahead.toDouble()).put("hits", hits))
    }

    override fun feedback(before: Frame, decision: Decision, after: Frame, reward: Float) {}

    override fun stop() {
        save()
        if (useMarix) saveMarix()
        exec.shutdownNow()
        try { ocr?.close() } catch (_: Exception) {}
        super.stop()
    }

    override fun learnedSummary(): String = (if (useMarix) marix.summary() + "\n" else "") +
        "Niveluri: $levels · armată maximă: $bestCrowd · lovituri: $hits · marjă ocolire ${"%.2f".format(avoidMargin)} · privire înainte ${(lookahead * 100).toInt()}%" +
            (if (ocr == null) " · ⚠ citirea textului indisponibilă" else "")

    override fun currentPlan(): String = targetInfo
}
