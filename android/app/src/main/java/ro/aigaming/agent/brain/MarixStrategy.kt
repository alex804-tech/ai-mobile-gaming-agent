package ro.aigaming.agent.brain

import android.graphics.Rect
import android.os.SystemClock
import org.json.JSONObject
import ro.aigaming.agent.control.GameAccessibilityService
import ro.aigaming.agent.marix.Candidate
import ro.aigaming.agent.marix.MarixCore
import ro.aigaming.agent.marix.MarixBook
import ro.aigaming.agent.marix.MarixDecision
import ro.aigaming.agent.marix.MarixGeneral
import ro.aigaming.agent.marix.MarixObservation
import ro.aigaming.agent.marix.MarixPerception
import ro.aigaming.agent.marix.MarixRunner
import ro.aigaming.agent.marix.MarixSelf
import ro.aigaming.agent.marix.MarixVision
import ro.aigaming.agent.marix.RunnerObs
import ro.aigaming.agent.marix.SignToken
import ro.aigaming.agent.memory.GameMemory
import ro.aigaming.agent.vision.Frame
import ro.aigaming.agent.vision.Ocr
import ro.aigaming.agent.vision.OcrWord
import ro.aigaming.agent.vision.Vision
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin

/**
 * MARIX — AI-ul propriu, pentru ORICE joc. Nicio regulă de joc scrisă de mână:
 *  - meniuri, butoane, temporizare → MarixCore (graf de ecrane + învățare prin recompensă);
 *  - „ce controlez eu” → MarixSelf (mișcă degetul și vede ce îl urmează);
 *  - „ce fac lucrurile și semnele” + unde să merg → MarixRunner (învață din atingeri).
 * Siguranța (niciodată butoane cu bani) e singura regulă fixă.
 */
class MarixStrategy(ctx: GameContext, memory: GameMemory) : Strategy(ctx, memory) {
    companion object {
        /** experiment: pilotul neuronal (antrenat în sală) conduce în jocul real; MARIX doar privește și învață */
        @Volatile var neuralPilotOn = false
        /** „ochii lui MARIX”: salvează imagini cu ce vede și ce crede (pentru depanare) */
        @Volatile var debugEyes = false
        /** pilotul DIRECT pentru Count Masters (pixeli → pericol), scris de mână la cererea utilizatorului */
        @Volatile var directOn = true
    }
    private val neural: ro.aigaming.agent.marix.gym.NeuralPilot? = runCatching {
        ro.aigaming.agent.marix.gym.NeuralPilot(memory.appContext.assets.open("pilot/count_masters.bin").readBytes())
    }.getOrNull()
    override val id = "marix"
    override val title = "MARIX (AI propriu, învață singur)"
    override val description = "Descoperă singur ce controlează, ce fac lucrurile și semnele din joc, ce butoane duc mai departe " +
        "și când să apese. Nu folosește reguli scrise de mână pentru joc și nici internet."
    override val stepDelayMs: Long = 10L
    override val allowAntiStuck = false

    // ------------------------------------------------------------------ minți
    /** experiența generală, comună tuturor jocurilor (fișierul games/_marix_general.json — intră și în seif) */
    private val generalMemory = GameMemory(memory.appContext, "_marix_general")
    private val general = MarixGeneral().also { g ->
        generalMemory.strategyState("general").optString("data").takeIf { it.isNotBlank() }?.let { runCatching { g.import(it) } }
    }
    private val core = MarixCore().also { m -> load("marix")?.let { runCatching { m.import(it) } }; m.general = general }
    private val self = MarixSelf().also { m -> load("marix_self")?.let { runCatching { m.import(it) } } }
    private val runner = MarixRunner().also { m ->
        load("marix_runner")?.let { runCatching { m.import(it) } }
        m.log = { android.util.Log.i("AIAgent", "RUN $it") }
    }
    private val eyes = MarixPerception()

    // Biblioteca MARIX: cartea generală + cartea jocului (din assets/books), ca „talent” de pornire
    private val book: MarixBook? = run {
        val am = memory.appContext.assets
        val all = (am.list("books") ?: emptyArray()).mapNotNull { f ->
            runCatching { f to MarixBook.parse(am.open("books/$f").bufferedReader().readText()) }.getOrNull()
        }
        val general = all.firstOrNull { it.first == "general.txt" }?.second
        val game = all.filter { it.first != "general.txt" }.map { it.second }.firstOrNull { it.matches(ctx.packageName, ctx.gameName) }
        MarixBook.merge(general, game)
    }
    init {
        runner.applyBook(book)
        core.book = book
    }

    private fun load(key: String): String? = memory.strategyState(key).optString("data").takeIf { it.isNotBlank() }
    private fun saveAll() {
        memory.setStrategyState("marix", JSONObject().put("data", core.export()))
        memory.setStrategyState("marix_self", JSONObject().put("data", self.export()))
        memory.setStrategyState("marix_runner", JSONObject().put("data", runner.export()))
        generalMemory.setStrategyState("general", JSONObject().put("data", general.export()))
        generalMemory.save()
        memory.save()   // pe disc imediat (dacă aplicația e închisă brusc, nu se pierde nimic)
    }

    // ------------------------------------------------------------------ citirea textului (în fundal)
    private class Reading(val time: Long, val words: List<OcrWord>, val full: Boolean)
    private val ocr: Ocr? = try { Ocr() } catch (e: Throwable) { null }
    private val exec = Executors.newSingleThreadExecutor()
    @Volatile private var ocrBusy = false
    @Volatile private var lastFull: Reading? = null       // tot ecranul (meniuri, mesaje)
    @Volatile private var lastAny: Reading? = null
    @Volatile private var lastSelfRead: Reading? = null    // doar bula mea, citită mărit        // orice citire (semne, numărul meu)
    private var lastOcrStart = 0L
    private var pass = 0

    // ------------------------------------------------------------------ stare
    private var hH = FloatArray(0); private var hS = FloatArray(0); private var hV = FloatArray(0)
    private var holding = false
    private var fingerX = 0f; private var fingerY = 0f
    private var holdSince = 0L
    private var lastSelf: MarixVision.SelfBlob? = null
    private var lastControl = 0L
    private var lastControlStart = 0L
    private var lastCountSeen = 0L
    private var lastNumberSelf = 0L
    private var lastMeSeen = 0L
    private var prevNumberSelf: Pair<Set<Int>, Int>? = null

    /**
     * „Eu” după carte: cifre (doar cifre) în partea de jos a ecranului, într-o bulă colorată, cu o mulțime de aceeași
     * culoare chiar sub ea. Dintre toate, cea mai de jos (dușmanii vin din față, deci sunt mai sus).
     */
    private fun selfByNumber(f: Frame, w: Float, h: Float): Pair<Set<Int>, Int>? {
        val r = lastAny?.takeIf { SystemClock.uptimeMillis() - it.time < 800 } ?: return null
        var best: Pair<Set<Int>, Int>? = null
        var bestY = -1f
        for (wd in r.words) {
            if (wd.isLine || inOverlay(wd.box)) continue
            val t = wd.text.trim()
            if (t.isEmpty() || t.length > 5 || !t.all { it.isDigit() }) continue
            val cy = wd.box.exactCenterY() / h
            if (cy < 0.3f || cy > 0.92f) continue
            // culoarea dominantă a mulțimii de sub număr
            val hist = IntArray(MarixSelf.BUCKETS)
            val x0 = ((wd.box.exactCenterX() - w * 0.1f) / f.scaleX).toInt().coerceIn(0, f.width - 1)
            val x1 = ((wd.box.exactCenterX() + w * 0.1f) / f.scaleX).toInt().coerceIn(0, f.width - 1)
            val y0 = (wd.box.bottom / f.scaleY).toInt().coerceIn(0, f.height - 1)
            val y1 = ((wd.box.bottom + h * 0.14f) / f.scaleY).toInt().coerceIn(0, f.height - 1)
            var tot = 0
            for (y in y0..y1) for (x in x0..x1) {
                val i = y * f.width + x
                if (hS[i] < 0.35f || hV[i] < 0.35f) continue
                hist[(hH[i] / 15f).toInt().coerceIn(0, MarixSelf.BUCKETS - 1)]++; tot++
            }
            if (tot < 25) continue
            val top = hist.indices.maxByOrNull { hist[it] }!!
            if (hist[top] < tot * 0.35f) continue
            // bula numărului trebuie să aibă aceeași culoare (±2 nuanțe)
            val bub = IntArray(MarixSelf.BUCKETS)
            for ((sx, sy) in listOf(wd.box.left - 6 to wd.box.centerY(), wd.box.right + 6 to wd.box.centerY(),
                    wd.box.centerX() to wd.box.top - 4, wd.box.centerX() to wd.box.bottom + 4)) {
                val x = (sx / f.scaleX).toInt(); val y = (sy / f.scaleY).toInt()
                if (x !in 0 until f.width || y !in 0 until f.height) continue
                val i = y * f.width + x
                if (hS[i] >= 0.3f) bub[(hH[i] / 15f).toInt().coerceIn(0, MarixSelf.BUCKETS - 1)]++
            }
            val bubTop = bub.indices.maxByOrNull { bub[it] }!!
            if (bub[bubTop] < 2) continue   // numărul stă într-o bulă colorată (culoarea ei poate diferi de a mea)
            if (cy > bestY) {
                bestY = cy
                val set = HashSet<Int>(); set += top
                for (d in listOf(-1, 1)) { val nb = (top + d + MarixSelf.BUCKETS) % MarixSelf.BUCKETS; if (hist[nb] >= hist[top] * 0.3f) set += nb }
                val crowdY = (wd.box.bottom / h) + 0.07f
                val band = MarixSelf.BAND_Y.indexOfLast { crowdY >= it }.coerceIn(0, MarixSelf.BANDS - 1)
                best = set to band
            }
        }
        return best
    }
    private var lastAct = 0L
    /** cât s-a „mutat” degetul în total prin reapucări (ca MarixSelf să vadă o mișcare continuă) */
    private var regripOffset = 0f
    private var lastBodyTry = 0L
    // „dacă nu se întâmplă nimic, încearcă altceva”: scena stă pe loc => nu e joc de condus, e un ecran de apăsat
    private var prevFrame: Frame? = null
    private var lastSceneMotion = 0L
    private var controlBlockedUntil = 0L
    private val fingerHist = ArrayDeque<Pair<Long, Float>>()
    private var lastOutcomeTitle = ""
    private var lastSaved = 0L
    private var plan = ""
    private var mode = ""

    override fun decide(frame: Frame): Decision {
        val now = SystemClock.uptimeMillis()
        val n = frame.pixels.size
        if (hH.size != n) { hH = FloatArray(n); hS = FloatArray(n); hV = FloatArray(n) }
        MarixVision.computeHsv(frame.pixels, hH, hS, hV)
        val w = frame.screenWidth.toFloat(); val h = frame.screenHeight.toFloat()
        if (fingerY == 0f) { fingerX = w * 0.5f; fingerY = h * 0.6f }
        val skip = overlaySkip(w, h)
        maybeStartOcr(frame, now)
        if (now - lastSaved > 15000) { saveAll(); lastSaved = now }

        // 2. un mesaj pe ecran (text mare în mijloc) = pauză din control: e un meniu / o alegere
        val full = lastFull?.takeIf { now - it.time < 1500 }
        val message = full != null && full.words.any { l ->
            l.isLine && l.text.count { it.isLetter() } >= 3 && MarixVision.parseSign(l.text) == null &&
                l.box.exactCenterY() in h * 0.15f..h * 0.92f && l.box.height() >= h * 0.018f && !inOverlay(l.box)
        }

        // 1. corpul: ce controlez? (învață cât timp țin degetul apăsat și NU e un meniu/mesaj — acolo degetul mută camera)
        val stats = MarixVision.hueStats(frame.width, frame.height, hH, hS, hV, skip)
        self.observe(if (holding && !message) (fingerX + regripOffset) / w else null, stats)
        // cartea spune că „eu” am un număr deasupra: mă găsesc direct (mai sigur decât doar după mișcare)
        if (book?.selfHasNumber == true && !message && now - lastNumberSelf > 1500) {
            lastNumberSelf = now
            val cand = selfByNumber(frame, w, h)
            val stable = cand != null && cand == prevNumberSelf     // aceeași dovadă de două ori la rând
            prevNumberSelf = cand
            if (stable) cand!!.let { (bk, band) ->
                val corrNew = bk.maxOf { self.correlation(it * MarixSelf.BANDS + band) }
                val corrOld = if (self.known) self.buckets.maxOf { self.correlation(it * MarixSelf.BANDS + self.band) } else 0.0
                val different = !self.known || bk.none { it in self.buckets } || band != self.band
                // dacă știu deja cine sunt, schimb doar dacă noul „eu” se mișcă și cu degetul mai bine
                // ...sau dacă nu mă mai găsesc deloc de câteva secunde (alt mod de joc, altă culoare)
                val lost = now - lastMeSeen > 4000
                if (different && (!self.known || lost || (corrNew >= 0.4 && corrNew > corrOld))) {
                    self.adopt(bk, band, 0.8)
                    lastSelf = null
                    android.util.Log.i("AIAgent", "RUN EU (din carte): culoarea ${bk.sorted().joinToString("+") { ro.aigaming.agent.marix.hueName(it * 15 + 7) }}, banda $band")
                }
            }
        }
        val me = if (self.known) MarixVision.findSelf(frame.width, frame.height, hH, hS, hV, self.buckets, lastSelf?.cx, skip, self.band) else null

        if (me != null) lastMeSeen = now
        // scena se mișcă? (drumul curge când alerg; un ecran de final/meniu stă pe loc)
        if (Vision.diff(prevFrame, frame) > 0.04f) lastSceneMotion = now
        prevFrame = frame
        if (mode == "control" && now - lastSceneMotion > 2500 && now - lastControlStart > 2500) {
            controlBlockedUntil = now + 6000
            holding = false
            lastControl = 0L
        }

        // 3. control continuu (alergare, condus)
        if (me != null && !message && now >= controlBlockedUntil) {
            if (mode != "control") lastControlStart = now
            lastSelf = me
            lastControl = now
            eyes.reset()
            // „am ajuns în joc” doar când e sigur: controlez de 2 s ȘI scena chiar curge (altfel e un ecran static
            // pe care doar mi s-a părut că mă văd — nu răsplătesc acțiunea care „m-a adus” acolo)
            if (now - lastControlStart > 2000 && now - lastSceneMotion < 800)
                core.step(MarixObservation(now, 0L, emptySet(), emptyList(), gameplay = true))
            return control(frame, me, now, w, h, skip)
        }
        // țin degetul, nu știu încă ce controlez și nu e niciun mesaj: explorez corpul (până la 5 s, fără întreruperi)
        if (holding && !self.known && !message && now - holdSince < 5000) {
            mode = "corp"
            val t = (now - holdSince) / 1000.0
            fingerX = (w * (0.5 + 0.2 * sin(2 * PI * t / 1.3))).toFloat()
            return Decision(listOf(Action.MoveHeld(fingerX, fingerY, 40)),
                "Mișc degetul ca să aflu ce controlez… [${self.debugTop()}]", id, 0.5f, "explorez corpul")
        }
        // curiozitate despre propriul corp: nu știu ce controlez și nu e niciun mesaj pe ecran (joc în desfășurare?)
        // => pun singur degetul și îl mișc, ca să aflu (cel mult o dată la 8 s)
        if (!self.known && !holding && !message && full != null && now - lastBodyTry > 8000 && now - lastAct > 800) {
            lastBodyTry = now
            holding = true; holdSince = now
            fingerX = w * 0.5f; fingerY = h * 0.6f
            mode = "corp"
            return Decision(listOf(Action.Hold(fingerX, fingerY)),
                "Sunt curios ce controlez aici — pun degetul și îl mișc.", id, 0.5f, "explorez corpul")
        }
        // am pierdut controlul de puțin timp (animație, luptă): continui ce făceam
        if (holding && now - lastControl < 1500 && !message) {
            mode = "continui"
            return Decision(listOf(Action.MoveHeld(fingerX, fingerY, 40)), "Continui ce făceam (scena se schimbă)…", id, 0.5f, "tranziție")
        }

        // 4. meniuri / ecrane → MarixCore
        menuMessage = message
        return menu(frame, full, now, w, h)
    }

    // ------------------------------------------------------------------ control continuu
    private fun control(frame: Frame, me: MarixVision.SelfBlob, now: Long, w: Float, h: Float, skip: FloatArray?): Decision {
        mode = "control"
        val any0 = lastAny?.takeIf { now - it.time < 900 }
        val selfR = lastSelfRead?.takeIf { now - it.time < 700 }
        // citirea mărită a bulei mele are întâietate (e mai sigură) — o pun înaintea celorlalte cuvinte
        val any = if (selfR == null) any0 else Reading(maxOf(selfR.time, any0?.time ?: 0L), selfR.words + (any0?.words ?: emptyList()), false)
        val things = withNumbers(MarixVision.things(frame.width, frame.height, hH, hS, hV, self.buckets, me, skip), any, me, now, w, h)
        val signs = ArrayList<SignToken>()
        var count: Int? = null
        if (any != null) {
            val age = (now - any.time).coerceAtLeast(0)
            var bestD = Float.MAX_VALUE
            for (wd in any.words) {
                if (wd.isLine || inOverlay(wd.box)) continue
                val x = wd.box.exactCenterX() / w; val y = wd.box.exactCenterY() / h
                val sg = MarixVision.parseSign(wd.text)
                if (sg != null) { signs += SignToken(sg.first, sg.second, x, y, wd.text.trim(), age); continue }
                val t = wd.text.trim()
                if (t.isEmpty() || t.length > 5 || !t.all { it.isDigit() }) continue
                // „numărul meu” = cifrele CHIAR deasupra mea (orice culoare are bula — skinul se poate schimba);
                // mai departe de mine, doar dacă bula are culoarea mea (ca să nu iau numărul unui dușman)
                if (abs(x - me.cx) > 0.15f || y < me.yT - 0.15f || y > me.yB) continue
                val rightAbove = abs(x - me.cx) < 0.08f && y in me.yT - 0.12f..me.yT + 0.04f
                if (!rightAbove && !wearsMyColor(frame, wd.box)) continue
                val d = abs(x - me.cx) + abs(y - me.yT) - (if (rightAbove) 0.5f else 0f)
                if (d < bestD) { bestD = d; count = t.toIntOrNull() }
            }
        }
        if (count != null) lastCountRead = count
        // test de sănătate: dacă nu-mi văd numărul de mult timp cât conduc, probabil nu sunt cine cred că sunt
        if (count != null || lastCountSeen == 0L) lastCountSeen = now
        if (now - lastCountSeen > 15000 && now - lastControlStart > 15000) {
            self.forget(); lastSelf = null; lastCountSeen = 0L; holding = false; lastBodyTry = 0L
            return Decision(listOf(Action.Release), "Nu-mi văd numărul de 15 s — poate nu sunt cine credeam. Mă redescopăr.", id, 0.5f, "explorez corpul")
        }
        val ro = RunnerObs(now, me.cx, (me.xR - me.xL) / 2f, me.yT, me.yB, count, cleanThings(things, signs, me), signs)
        var p = runner.step(ro)   // MARIX învață oricum (privește), chiar dacă nu el conduce
        if (neuralPilotOn) neural?.let { nn -> val tx = nn.step(ro); p = p.copy(targetX = tx, reason = "🧠 Rețeaua conduce: merg la ${(tx * 100).toInt()}%") }
        else if (directOn && ctx.packageName == "freeplay.crowdrun.com") {
            val tx = direct.step(frame.width, frame.height, hH, hS, hV, me, signs, { runner.believedSign(it) }, skip, self.buckets, now, runner.descent)
            p = p.copy(targetX = tx, reason = "Număr ${count ?: "?"}. " + direct.reason)
        }
        plan = p.reason
        if (debugEyes && now - lastEyes > 200) { lastEyes = now; runCatching { saveEyes(frame, me, ro.things, signs, p, count) } }

        // motorul: mută degetul ca „eu” să ajung la țintă (câștigul învățat de MarixSelf)
        if (!holding) {
            holding = true; holdSince = now
            fingerX = w * 0.5f; fingerY = h * 0.6f
            return Decision(listOf(Action.Hold(fingerX, fingerY)), p.reason, id, 0.7f, "control", event = if (p.hit) "hit" else "")
        }
        // motorul ține cont de mișcarea deja trimisă dar încă nevăzută (eu răspund cu întârziere): fără „alunecare” spre margini
        val g = self.gain.toFloat().coerceIn(0.6f, 2f)
        while (fingerHist.size > 1 && now - fingerHist.first().first > 250) fingerHist.removeFirst()
        val pending = g * (fingerX - (fingerHist.firstOrNull()?.second ?: fingerX)) / w
        val err = p.targetX - (me.cx + pending)
        // degetul a ajuns la marginea ecranului dar eu trebuie să merg tot într-acolo: îl ridic și îl pun din nou
        // la mijloc (jocul urmărește MIȘCAREA degetului, nu locul lui) — ca un om care își „reapucă” ecranul
        if ((fingerX <= w * 0.06f && err < -0.03f) || (fingerX >= w * 0.94f && err > 0.03f)) {
            holding = false
            fingerHist.clear()
            regripOffset += fingerX - w * 0.5f   // pentru „corp”, degetul continuă de unde a rămas (nu sare)
            return Decision(listOf(Action.Release), "Degetul e la marginea ecranului — îl ridic și îl pun din nou la mijloc.", id, 0.6f, "control")
        }
        val dx = (err / g * 0.6f * w).coerceIn(-w * 0.10f, w * 0.10f)   // un om trage repede degetul când trebuie să se ferească
        val reason = (if (p.hit) "AU: ${p.hitText}! " else "") + p.reason
        val ev = if (p.hit) "hit" else ""
        fingerX = (fingerX + dx).coerceIn(w * 0.03f, w * 0.97f)
        fingerHist.addLast(now to fingerX)
        return Decision(listOf(Action.MoveHeld(fingerX, fingerY, 40)), reason, id, 0.75f, "control", event = ev)
    }

    /**
     * Un lucru cu un NUMĂR deasupra (care nu e al meu) e alt fel de lucru decât unul fără — de obicei o mulțime / un
     * personaj cu „viață”. Îl marchez („…n”), ca MARIX să învețe separat ce face. Marcajul „ține” cât timp lucrul
     * coboară spre mine (OCR-ul nu citește numărul în fiecare cadru).
     */
    /**
     * Curățenie în ce „vede” MARIX (din imaginile „ochilor”): fundalul (pete uriașe), ce e în afara drumului
     * (gheață, pereți) și bucățile porților (sub un semn citit) NU sunt obstacole.
     */
    private fun cleanThings(things: List<ro.aigaming.agent.marix.SeenThing>, signs: List<SignToken>,
                            me: MarixVision.SelfBlob): List<ro.aigaming.agent.marix.SeenThing> =
        things.filter { t ->
            // umbrele și marginile mulțimii MELE (pete gri/închise chiar în mine) nu sunt obstacole
            if (t.num == null && t.cx in me.xL..me.xR && t.yT >= me.yT - 0.02f && t.yB <= me.yB + 0.04f) return@filter false
            if (t.num != null) return@filter true
            val tw = t.xR - t.xL; val th = t.yB - t.yT
            if (tw > 0.55f || th > 0.2f) return@filter false                                   // fundal
            val k = ((t.yB - 0.10f) / 0.25f).coerceIn(0f, 1f)                                   // drumul se lărgește în jos
            val roadL = 0.14f * (1 - k) - 0.02f; val roadR = 1f - 0.13f * (1 - k) + 0.02f
            if (t.cx < roadL || t.cx > roadR) return@filter false                              // în afara drumului
            signs.none { s -> abs(s.x - t.cx) < 0.22f && s.y in t.yT - 0.08f..t.yB + 0.08f }  // bucată dintr-o poartă
        }

    private val direct = CountMastersPilot()
    private var lastEyes = 0L
    private var eyesN = 0
    /** O imagine: captura reală + dreptunghiuri peste ce vede MARIX (roșu = pericol, verde = bun, gri = nimic), ținta lui. */
    private fun saveEyes(frame: Frame, me: MarixVision.SelfBlob, things: List<ro.aigaming.agent.marix.SeenThing>,
                         signs: List<SignToken>, p: ro.aigaming.agent.marix.RunnerPlan, count: Int?) {
        val W = 432; val H = (W * frame.screenHeight / frame.screenWidth.toFloat()).toInt()
        val bmp = android.graphics.Bitmap.createScaledBitmap(frame.bitmap, W, H, true).copy(android.graphics.Bitmap.Config.ARGB_8888, true)
        val c = android.graphics.Canvas(bmp)
        val st = android.graphics.Paint().apply { style = android.graphics.Paint.Style.STROKE; strokeWidth = 3f }
        val tx = android.graphics.Paint().apply { textSize = 15f; isFakeBoldText = true; isAntiAlias = true }
        val bg = android.graphics.Paint().apply { color = android.graphics.Color.argb(170, 0, 0, 0) }
        for (t in things) {
            val e = runner.believedEffect(t.type, t.num)
            st.color = when { e < -0.05 -> android.graphics.Color.RED; e > 0.05 -> android.graphics.Color.GREEN; else -> android.graphics.Color.LTGRAY }
            c.drawRect(t.xL * W, t.yT * H, t.xR * W, t.yB * H, st)
            if (t.num != null || e < -0.05) {
                val label = (t.num?.let { "$it " } ?: "") + "%.1f".format(e)
                tx.color = st.color
                c.drawRect(t.xL * W, t.yT * H - 16f, t.xL * W + tx.measureText(label) + 4f, t.yT * H, bg)
                c.drawText(label, t.xL * W + 2f, t.yT * H - 3f, tx)
            }
        }
        for (s in signs) {
            val e = runner.believedSign(s)
            tx.color = if (e >= 0) android.graphics.Color.GREEN else android.graphics.Color.rgb(255, 140, 0)
            val label = "${s.text} ${"%+.1f".format(e)}"
            c.drawRect(s.x * W - 4f, s.y * H - 16f, s.x * W + tx.measureText(label), s.y * H + 2f, bg)
            c.drawText(label, s.x * W, s.y * H - 2f, tx)
        }
        if (directOn) {
            // harta pericolului (pilotul direct): celule roșii cât de periculoase sunt, și costul pe coloane jos
            val dp = android.graphics.Paint()
            val rows = CountMastersPilot.ROWS; val cols = CountMastersPilot.COLS
            for (r in 0 until rows) for (cc in 0 until cols) {
                val v = direct.danger[r][cc]; if (v < 0.03f) continue
                dp.color = android.graphics.Color.argb((60 + 160 * kotlin.math.min(1f, v * 4f)).toInt(), 255, 0, 0)
                val yA = (direct.y0 + (direct.y1 - direct.y0) * r / rows) * H; val yB2 = (direct.y0 + (direct.y1 - direct.y0) * (r + 1) / rows) * H
                c.drawRect(cc * W / cols.toFloat(), yA, (cc + 1) * W / cols.toFloat(), yB2, dp)
            }
            for (r in 0 until rows) for (cc in 0 until cols) {
                val v = direct.ramp[r][cc]; if (v < 0.1f) continue
                dp.color = android.graphics.Color.argb(150, 255, 230, 0)
                val yA = (direct.y0 + (direct.y1 - direct.y0) * r / rows) * H; val yB2 = (direct.y0 + (direct.y1 - direct.y0) * (r + 1) / rows) * H
                c.drawRect(cc * W / cols.toFloat(), yA, (cc + 1) * W / cols.toFloat(), yB2, dp)
            }
            val mx = direct.cost.maxOrNull()?.coerceAtLeast(1f) ?: 1f
            for (cc in 0 until cols) {
                val v = direct.cost[cc] / mx
                dp.color = if (v < 0) android.graphics.Color.GREEN else android.graphics.Color.rgb(255, (200 * (1 - v)).toInt().coerceIn(0, 200), 0)
                c.drawRect(cc * W / cols.toFloat(), H - 8f - 60f * kotlin.math.abs(v), (cc + 1) * W / cols.toFloat() - 1f, H - 8f, dp)
            }
        }
        st.color = android.graphics.Color.CYAN
        c.drawRect(me.xL * W, me.yT * H, me.xR * W, me.yB * H, st)
        st.color = android.graphics.Color.YELLOW; st.strokeWidth = 4f
        c.drawLine(p.targetX * W, me.yT * H - 120f, p.targetX * W, me.yB * H, st)
        tx.color = android.graphics.Color.WHITE; tx.textSize = 13f
        c.drawRect(0f, 0f, W.toFloat(), 40f, bg)
        val r = "eu=${count ?: "?"}  " + p.reason
        c.drawText(r.take(60), 4f, 15f, tx); c.drawText(r.drop(60).take(60), 4f, 32f, tx)
        val dir = java.io.File(memory.appContext.getExternalFilesDir(null), "eyes").apply { mkdirs() }
        java.io.FileOutputStream(java.io.File(dir, "e%04d.jpg".format(eyesN++ % 900))).use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 70, it) }
        bmp.recycle()
    }

    private class Numbered(var cx: Float, var yB: Float, var t: Long, var n: Int)
    private var lastCountRead: Int? = null
    private val numbered = ArrayList<Numbered>()
    private fun withNumbers(things: List<ro.aigaming.agent.marix.SeenThing>, any: Reading?, me: MarixVision.SelfBlob,
                            now: Long, w: Float, h: Float): List<ro.aigaming.agent.marix.SeenThing> {
        numbered.removeAll { now - it.t > 1200 }
        val digits = any?.words?.filter { wd ->
            val s = wd.text.trim()
            // (nu cifrele de sus ale jocului — monede, scor — și nu numere uriașe)
            !wd.isLine && !inOverlay(wd.box) && s.isNotEmpty() && s.length <= 3 && s.all { it.isDigit() } &&
                wd.box.exactCenterY() / h > 0.12f &&
                !(abs(wd.box.exactCenterX() / w - me.cx) < 0.1f && wd.box.exactCenterY() / h in me.yT - 0.14f..me.yT + 0.05f)
        }.orEmpty()
        return things.map { t ->
            val byNumber = digits.firstOrNull { wd ->
                wd.box.exactCenterX() / w in t.xL - 0.03f..t.xR + 0.03f && wd.box.exactCenterY() / h in t.yT - 0.10f..t.yT + 0.04f
            }?.text?.trim()?.toIntOrNull()?.takeIf { it >= 1 && abs(it - (lastCountRead ?: -99)) > 1 }   // nu „0” și nu numărul MEU citit în altă parte
            val remembered = numbered.firstOrNull { abs(it.cx - t.cx) < 0.08f && t.yB in it.yB - 0.03f..it.yB + 0.15f }
            if (byNumber != null || remembered != null) {
                // numărul CEL MAI MARE văzut pe el: în luptă bula scade (52 → 20 → 0), dar el avea 52 când a început
                val n = max(byNumber ?: 0, remembered?.n ?: 0)
                if (remembered != null) { remembered.cx = t.cx; remembered.yB = t.yB; remembered.t = now; remembered.n = n } else numbered += Numbered(t.cx, t.yB, now, n)
                t.copy(type = if (t.type.endsWith("n")) t.type else t.type + "n", num = n)
            } else t
        }
    }

    // ------------------------------------------------------------------ meniuri
    private var menuMessage = false

    private fun menu(frame: Frame, full: Reading?, now: Long, w: Float, h: Float): Decision {
        mode = "meniu"
        // nu știu încă ce controlez și țin degetul apăsat: mișc degetul ca să aflu („bâlbâială motorie”)
        fun babbleOr(d: Decision): Decision {
            if (!holding || self.known || menuMessage) return d
            val t = (now - holdSince) / 1000.0
            fingerX = (w * (0.5 + 0.2 * sin(2 * PI * t / 1.3))).toFloat()
            return Decision(listOf(Action.MoveHeld(fingerX, fingerY, 40)),
                "Mișc degetul ca să aflu ce controlez… [${self.debugTop()}]", id, 0.5f, "explorez corpul")
        }
        if (full == null || full.time < lastAct + 250) {
            return babbleOr(Decision(listOf(Action.Wait(40)), "MARIX citește ecranul…", id, 0.5f, "meniu"))
        }
        val overlay = GameAccessibilityService.instance?.overlay?.bounds
        val obs = eyes.observe(frame, now, full.words.filter { it.isLine || it.text.isNotBlank() }, hH, hS, hV,
            Vision.dhash(frame), false, overlay)
        val d = core.step(obs) ?: return babbleOr(Decision(listOf(Action.Wait(30)), "…", id, 0.5f, "meniu"))
        return when (d) {
            is MarixDecision.Wait -> babbleOr(if (holding)
                Decision(listOf(Action.MoveHeld(fingerX, fingerY, 40)), d.reason, id, 0.5f, "meniu: ${obs.title}")
            else Decision(listOf(Action.Wait(30)), d.reason, id, 0.5f, "meniu: ${obs.title}"))
            is MarixDecision.Act -> {
                lastAct = now
                lastFull = null
                val c = d.candidate
                val a: Action = when (c.kind) {
                    Candidate.Kind.HOLD -> {
                        holding = true; holdSince = now; fingerX = c.x; fingerY = c.y
                        Action.Hold(c.x, c.y)
                    }
                    Candidate.Kind.BACK -> { holding = false; Action.Key("BACK") }
                    Candidate.Kind.SWIPE_UP -> { holding = false; Action.Swipe(w * 0.5f, h * 0.78f, w * 0.5f, h * 0.4f, 350) }
                    else -> { holding = false; Action.Tap(c.x, c.y) }
                }
                val ev = if (obs.outcome != 0 && obs.title != lastOutcomeTitle) {
                    lastOutcomeTitle = obs.title
                    runner.endLevel(obs.outcome > 0)
                    runner.resetLevel()
                    saveAll()
                    if (obs.outcome > 0) "level_complete" else "game_over"
                } else ""
                if (obs.outcome == 0) lastOutcomeTitle = ""
                Decision(listOf(a), d.reason, id, 0.7f, "meniu: ${obs.title}", event = ev)
            }
        }
    }

    // ------------------------------------------------------------------ OCR
    private fun maybeStartOcr(frame: Frame, now: Long) {
        val o = ocr ?: return
        if (ocrBusy || now - lastOcrStart < 150) return
        ocrBusy = true
        lastOcrStart = now
        // în control: alternăm citirea întregului ecran cu una „text alb pe culoare” (semnele de pe porți);
        // în meniuri: tot ecranul
        val k = pass++ % 3
        // a treia citire (în control): doar bula cu numărul MEU, mărită — ca să știu mereu câți am (altfel planul greșește)
        val me = lastSelf
        if (mode == "control" && k == 2 && me != null) {
            exec.execute {
                try {
                    val bmp = frame.bitmap
                    val x0 = ((me.cx - 0.16f) * bmp.width).toInt().coerceIn(0, bmp.width - 2)
                    val x1 = ((me.cx + 0.16f) * bmp.width).toInt().coerceIn(x0 + 1, bmp.width)
                    val y0 = ((me.yT - 0.13f) * bmp.height).toInt().coerceIn(0, bmp.height - 2)
                    val y1 = ((me.yT + 0.04f) * bmp.height).toInt().coerceIn(y0 + 1, bmp.height)
                    val crop = android.graphics.Bitmap.createBitmap(bmp, x0, y0, x1 - x0, y1 - y0)
                    val up = android.graphics.Bitmap.createScaledBitmap(crop, (x1 - x0) * 3, (y1 - y0) * 3, true)
                    val words = o.read(up)
                    val sx = frame.screenWidth.toFloat() / bmp.width; val sy = frame.screenHeight.toFloat() / bmp.height
                    lastSelfRead = Reading(frame.timestamp, words.map {
                        val b = it.box
                        OcrWord(it.text, Rect(((b.left / 3f + x0) * sx).toInt(), ((b.top / 3f + y0) * sy).toInt(),
                            ((b.right / 3f + x0) * sx).toInt(), ((b.bottom / 3f + y0) * sy).toInt()), false)
                    }, false)
                    up.recycle(); if (crop !== bmp) crop.recycle()
                } catch (_: Throwable) {
                } finally { ocrBusy = false }
            }
            return
        }
        val enhanced = mode == "control" && k == 1
        exec.execute {
            try {
                val bmp = frame.bitmap
                val sx = frame.screenWidth.toFloat() / bmp.width
                val sy = frame.screenHeight.toFloat() / bmp.height
                var offY = 0; var scale = 1f
                val words = if (!enhanced) o.read(bmp) else {
                    val top = (bmp.height * 0.10f).toInt(); val bottom = (bmp.height * 0.85f).toInt()
                    val enh = Ocr.enhanceWhiteText(bmp, top, bottom, 0.33f, 1.5f)
                    offY = top; scale = 1.5f
                    o.read(enh).also { enh.recycle() }
                }
                val conv = words.map {
                    val b = it.box
                    OcrWord(it.text, Rect((b.left / scale * sx).toInt(), ((b.top / scale + offY) * sy).toInt(),
                        (b.right / scale * sx).toInt(), ((b.bottom / scale + offY) * sy).toInt()), it.isLine)
                }
                val r = Reading(frame.timestamp, conv, !enhanced)
                lastAny = r
                if (!enhanced) lastFull = r
            } catch (_: Throwable) {
            } finally { ocrBusy = false }
        }
    }

    /** Fundalul din jurul textului are culoarea mea? (bula cu numărul meu e colorată ca mine; a dușmanului — ca el) */
    private fun wearsMyColor(f: Frame, box: Rect): Boolean {
        val pts = listOf(box.left - 6 to box.centerY(), box.right + 6 to box.centerY(), box.centerX() to box.top - 4,
            box.centerX() to box.bottom + 4, box.left to box.top - 2, box.right to box.bottom + 2)
        var mine = 0
        for ((sx, sy) in pts) {
            val x = (sx / f.scaleX).toInt(); val y = (sy / f.scaleY).toInt()
            if (x !in 0 until f.width || y !in 0 until f.height) continue
            val i = y * f.width + x
            if (hS[i] < 0.3f) continue
            val b = (hH[i] / 15f).toInt().coerceIn(0, MarixSelf.BUCKETS - 1)
            if (self.buckets.any { abs(it - b) <= 1 || abs(it - b) >= MarixSelf.BUCKETS - 1 }) mine++
        }
        return mine >= 2
    }

    private fun inOverlay(r: Rect): Boolean {
        val ov = GameAccessibilityService.instance?.overlay?.bounds ?: return false
        return Rect.intersects(ov, r)
    }

    private fun overlaySkip(w: Float, h: Float): FloatArray? {
        val ov = GameAccessibilityService.instance?.overlay?.bounds ?: return null
        return floatArrayOf(ov.left / w, ov.top / h, ov.right / w, ov.bottom / h)
    }

    // ------------------------------------------------------------------ raport
    override fun stop() {
        saveAll()
        exec.shutdownNow()
        try { ocr?.close() } catch (_: Exception) {}
        super.stop()
    }

    override fun learnedSummary(): String = core.summary() + "\n" + runner.summary() + " · " + self.describe() +
        (if (ocr == null) " · ⚠ citirea textului indisponibilă" else "")

    override fun knowledgeRules(): List<String> =
        listOfNotNull(book?.let { "📖 CARTE: ${it.name}" + if (it.type.isNotBlank()) " (${it.type})" else "" }) +
            listOf("EU = " + self.describe()) + runner.rules() + core.rules(10) + general.rules() + (runner.lessons.takeLast(3) + core.lessons.takeLast(3))

    override fun currentPlan(): String = plan
}
