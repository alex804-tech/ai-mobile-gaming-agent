package ro.aigaming.agent.marix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Un joc de alergare simulat, cu reguli ASCUNSE de MARIX:
 *  - porți cu semne: „+” adună, „x” înmulțește, „-” scade, „÷” împarte (MARIX nu știe ce înseamnă simbolurile);
 *  - stâlpi mov („c9i”) care omoară 40% din mulțime;
 *  - flori galbene („c2”) care nu fac nimic;
 *  - mulțimi dușmane roșii („c0”) pe tot drumul: luptă care durează (pierderi treptate), de neocolit.
 * Verificăm că învață singur sensul semnelor, pericolele și că joacă tot mai bine.
 */
class MarixRunnerTest {

    private class Obj(val type: String, val xL: Float, val xR: Float, var yB: Float, val h: Float,
                      val sym: Char? = null, val n: Int = 0) { var done = false }

    private class World(val rnd: Random) {
        var t = 0L
        var selfX = 0.5f
        var count = 10
        val objs = ArrayList<Obj>()
        var rowsLeft = 10
        var nextRow = 0L
        val selfTop = 0.72f
        val speed = 0.32f

        fun gate(xL: Float, xR: Float): Obj {
            val (sym, n) = when (rnd.nextInt(4)) {
                0 -> '+' to (5 + rnd.nextInt(26))
                1 -> 'x' to (2 + rnd.nextInt(3))
                2 -> '-' to (5 + rnd.nextInt(16))
                else -> '÷' to (2 + rnd.nextInt(2))
            }
            return Obj("c6l", xL, xR, 0.12f, 0.08f, sym, n)
        }

        fun spawnRow() {
            when (rnd.nextInt(8)) {
                7 -> objs += Obj("c0", 0.1f, 0.9f, 0.12f, 0.1f)
                0, 1, 6 -> { objs += gate(0.08f, 0.48f); objs += gate(0.52f, 0.92f) }
                2, 3 -> repeat(1 + rnd.nextInt(2)) { val x = 0.12f + rnd.nextFloat() * 0.62f; objs += Obj("c9i", x, x + 0.14f, 0.12f, 0.1f) }
                else -> repeat(2) { val x = 0.1f + rnd.nextFloat() * 0.75f; objs += Obj("c2", x, x + 0.08f, 0.12f, 0.04f) }
            }
        }

        fun obs(): RunnerObs {
            val things = objs.filter { it.yB < 0.95f }.map { SeenThing(it.type, it.xL, it.xR, it.yB - it.h, it.yB) }
            val signs = objs.filter { it.sym != null && it.yB < 0.95f }.map {
                SignToken(it.sym!!, it.n, (it.xL + it.xR) / 2, it.yB - it.h / 2, "${it.sym}${it.n}")
            }
            return RunnerObs(t, selfX, 0.08f, selfTop, selfTop + 0.1f, count, things, signs)
        }

        /** Avansează 50 ms; întoarce true când nivelul s-a terminat. */
        fun tick(targetX: Float): Boolean {
            t += 50
            val d = targetX - selfX
            selfX += d.coerceIn(-0.03f, 0.03f) // 0,6 ecrane/s
            if (t >= nextRow && rowsLeft > 0) { spawnRow(); rowsLeft--; nextRow = t + 1300 }
            val gatesCrossing = ArrayList<Obj>()
            for (o in objs) {
                // luptă: cât timp mă ating de dușmani, pierd treptat
                if (o.type == "c0" && o.yB >= selfTop && o.yB - o.h <= selfTop + 0.1f) count = Math.round(count * 0.96).toInt()
                val before = o.yB
                o.yB += speed * 0.05f
                if (!o.done && before < selfTop && o.yB >= selfTop) {
                    o.done = true
                    val ov = min(o.xR, selfX + 0.06f) - max(o.xL, selfX - 0.06f)
                    if (ov <= 0f) continue
                    when (o.type) {
                        "c9i" -> count = (count * 0.6).toInt()
                        "c6l" -> gatesCrossing += o
                    }
                }
            }
            gatesCrossing.maxByOrNull { min(it.xR, selfX + 0.06f) - max(it.xL, selfX - 0.06f) }?.let { g ->
                count = when (g.sym) {
                    '+' -> count + g.n
                    'x' -> count * g.n
                    '-' -> count - g.n
                    else -> count / g.n
                }
            }
            count = count.coerceAtLeast(0)
            objs.removeAll { it.yB > 1.0f }
            return count == 0 || (rowsLeft == 0 && objs.isEmpty())
        }
    }

    private fun playLevel(m: MarixRunner?, rnd: Random, seed: Int): Int {
        val w = World(Random(seed))
        var target = 0.5f
        var steps = 0
        while (steps++ < 4000) {
            if (m != null) target = m.step(w.obs()).targetX
            else if (steps % 20 == 0) target = 0.1f + rnd.nextFloat() * 0.8f
            if (w.tick(target)) break
        }
        repeat(25) { w.t += 50; m?.step(w.obs()) } // să vadă și efectele de la final
        m?.endLevel(w.count > 0)
        m?.resetLevel()
        return w.count
    }

    @Test
    fun learnsWhatSignsMeanAndWhatIsDangerous() {
        val m = MarixRunner(Random(1))
        val results = (0 until 60).map { playLevel(m, Random(it), 1000 + it) }
        val random = (0 until 20).map { playLevel(null, Random(500 + it), 1040 + it) }
        // „fără memorie”: același MARIX, dar care uită tot după fiecare nivel (aceleași 20 de niveluri ca la final)
        val amnesic = (0 until 20).map { playLevel(MarixRunner(Random(it)), Random(it), 1040 + it) }
        val score = { xs: List<Int> -> xs.map { ln(1.0 + it) }.average() }
        val late = score(results.takeLast(20)); val rnd = score(random); val am = score(amnesic)
        println("ALERGARE: ultimele 20 niveluri ln(armată)=${"%.2f".format(late)}, fără memorie=${"%.2f".format(am)}, la întâmplare=${"%.2f".format(rnd)}")
        println("ARMATĂ FINALĂ (ultimele 20): ${results.takeLast(20)}  · la întâmplare: $random")
        m.rules().forEach { println("  $it") }

        val plus = m.ops['+']!!; val times = m.ops['x']!!; val minus = m.ops['-']!!; val div = m.ops['÷']!!
        assertTrue("„+” ar trebui să fie adunare: ${m.opMeaning('+', plus)}", !plus.multiplicative && plus.a in 0.7..1.3)
        assertTrue("„x” ar trebui să fie înmulțire: ${m.opMeaning('x', times)}", times.multiplicative && times.b in 0.7..1.3)
        assertTrue("„-” ar trebui să scadă: ${m.opMeaning('-', minus)}", minus.predictLog(40.0, 10) < -0.1)
        assertTrue("„÷” ar trebui să micșoreze: ${m.opMeaning('÷', div)}", div.predictLog(40.0, 2) < -0.3)
        // cu planul pe tot drumul îi ocolește devreme (prudență), deci îi atinge rar: e destul să-i știe „răi”
        assertTrue("stâlpii mov ar trebui să fie periculoși: ${m.thingEffect("c9i")}", m.thingEffect("c9i") < -0.05)
        assertTrue("dușmanii roșii ar trebui să fie periculoși: ${m.thingEffect("c0")}", m.thingEffect("c0") < -0.15)
        assertTrue("florile galbene ar trebui să fie inofensive: ${m.thingEffect("c2")}", abs(m.thingEffect("c2")) < 0.15)
        assertTrue("ar trebui să joace mult mai bine decât la întâmplare ($late vs $rnd)", late > rnd + 1.5)
        assertTrue("experiența ar trebui să conteze ($late vs fără memorie $am)", late > am + 0.8)
    }

    @Test
    fun runnerMemorySurvivesRestart() {
        val m = MarixRunner(Random(2))
        repeat(15) { playLevel(m, Random(it), 2000 + it) }
        val copy = MarixRunner(Random(3)).apply { import(m.export()) }
        assertEquals(m.rules(), copy.rules())
    }

    @Test
    fun discoversWhatItControls() {
        val s = MarixSelf()
        val rnd = Random(5)
        var selfC = 0.5f
        var gateC = 0.3f
        for (i in 0 until 200) {
            val t = i * 0.05
            val finger = (0.5 + 0.3 * sin(2 * PI * t / 1.3)).toFloat()
            selfC += 0.35f * (finger - selfC)                       // „eu” urmează degetul, cu întârziere
            gateC = (gateC + (rnd.nextFloat() - 0.5f) * 0.02f).coerceIn(0.1f, 0.9f)
            val count = IntArray(MarixSelf.FEATURES); val cx = FloatArray(MarixSelf.FEATURES)
            fun put(hue: Int, band: Int, c: Int, x: Float) { count[hue * MarixSelf.BANDS + band] = c; cx[hue * MarixSelf.BANDS + band] = x }
            put(15, 1, 300, selfC + (rnd.nextFloat() - 0.5f) * 0.02f)   // albastru (225°), banda din mijloc = mulțimea
            put(14, 1, 80, selfC + (rnd.nextFloat() - 0.5f) * 0.05f)    // umbra ei
            put(15, 0, 200, gateC)                                       // porți de aceeași culoare, mai sus
            put(13, 0, 250, gateC)                                       // porți turcoaz
            put(18, 2, 400, 0.5f + (rnd.nextFloat() - 0.5f) * 0.01f)   // fundal mov
            s.observe(finger, MarixSelf.HueStats(count, cx, 2000))
        }
        println("CORP: ${s.describe()}")
        assertTrue("ar trebui să descopere că e albastru: ${s.buckets}", 15 in s.buckets)
        assertTrue("porțile nu sunt „eu”: ${s.buckets}", 13 !in s.buckets && 18 !in s.buckets)
        assertEquals("stau în banda din mijloc", 1, s.band)
        assertTrue("câștig ~1: ${s.gain}", s.gain in 0.6..1.4)
        val copy = MarixSelf().apply { import(s.export()) }
        assertEquals(s.buckets, copy.buckets)
    }

    /** Biblioteca: cu cartea jocului, MARIX joacă bine de la primele niveluri (nu mai pierde timp ghicind). */
    @Test
    fun theBookGivesATalentFromTheStart() {
        val book = MarixBook.parse(java.io.File("src/main/assets/books/count_masters.txt").readText())
        assertEquals(MarixRunner.OpModel.H_MUL, book.signs['x'])
        assertTrue(book.prudent && book.lossAversion > 1.0 && book.selfHasNumber && book.edgesDangerous)
        val score = { xs: List<Int> -> xs.map { ln(1.0 + it) }.average() }
        // primele 5 niveluri, de la zero, cu și fără carte (aceleași niveluri)
        val withBook = (0 until 8).map { k -> val m = MarixRunner(Random(k)).apply { applyBook(book) }; (0 until 5).map { playLevel(m, Random(it), 3000 + k * 10 + it) } }.flatten()
        val noBook = (0 until 8).map { k -> val m = MarixRunner(Random(k)); (0 until 5).map { playLevel(m, Random(it), 3000 + k * 10 + it) } }.flatten()
        println("CARTE: primele niveluri — cu carte ${"%.2f".format(score(withBook))}, fără carte ${"%.2f".format(score(noBook))}")
        assertTrue("cartea ar trebui să ajute la început", score(withBook) > score(noBook) + 0.2)
    }

    /** Obstacole care ALUNECĂ stânga-dreapta: MARIX trebuie să prezică unde vor fi. */
    @Test
    fun dodgesMovingObstacles() {
        fun level(m: MarixRunner?, seed: Int): Int {
            val r = Random(seed)
            var t = 0L; var x = 0.5f; var count = 100
            class Mv(var xL: Float, val w: Float, var yB: Float, var vx: Float, var done: Boolean = false)
            val obs = ArrayList<Mv>()
            var next = 0L; var rows = 12; var target = 0.5f; var steps = 0
            while (steps++ < 3000) {
                val things = obs.filter { it.yB < 0.95f }.map { SeenThing("c9", it.xL, it.xL + it.w, it.yB - 0.08f, it.yB) }
                val o = RunnerObs(t, x, 0.08f, 0.72f, 0.82f, count, things, emptyList())
                if (m != null) target = m.step(o).targetX else if (steps % 20 == 0) target = 0.1f + r.nextFloat() * 0.8f
                t += 50; x += (target - x).coerceIn(-0.03f, 0.03f)
                if (t >= next && rows > 0) { obs += Mv(0.1f + r.nextFloat() * 0.6f, 0.16f, 0.12f, (if (r.nextBoolean()) 1 else -1) * (0.2f + r.nextFloat() * 0.3f)); rows--; next = t + 1100 }
                for (ob in obs) {
                    val b = ob.yB; ob.yB += 0.016f
                    ob.xL += ob.vx * 0.05f
                    if (ob.xL < 0.05f || ob.xL + ob.w > 0.95f) ob.vx = -ob.vx
                    if (!ob.done && b < 0.72f && ob.yB >= 0.72f) {
                        ob.done = true
                        if (minOf(ob.xL + ob.w, x + 0.06f) - maxOf(ob.xL, x - 0.06f) > 0f) count = (count * 0.6).toInt()
                    }
                }
                obs.removeAll { it.yB > 1f }
                if (rows == 0 && obs.isEmpty()) break
            }
            m?.endLevel(true); m?.resetLevel()
            return count
        }
        val m = MarixRunner(Random(4))
        val learned = (0 until 30).map { level(m, 7000 + it) }.takeLast(10)
        val random = (0 until 10).map { level(null, 7020 + it) }
        println("OBSTACOLE MOBILE: MARIX ${learned.average()} oameni la final, la întâmplare ${random.average()}")
        assertTrue("ar trebui să ocolească obstacolele mobile mai bine decât la întâmplare", learned.average() > random.average() * 1.5)
    }

    /** Dacă MARIX a apucat să creadă că ceva e inofensiv, pierderile mari repetate trebuie să-l convingă de contrariu. */
    @Test
    fun changesItsMindWhenSomethingBecomesDeadly() {
        var m = MarixRunner(Random(9))
        var hits = 0
        fun level(seed: Int, keep: Double) {
            val r = Random(seed)
            var t = 0L; var x = 0.5f; var count = 120
            class Ob(val xL: Float, var yB: Float, var done: Boolean = false)
            val obs = ArrayList<Ob>(); var next = 0L; var rows = 10; var steps = 0
            while (steps++ < 2500) {
                val things = obs.filter { it.yB < 0.95f }.map { SeenThing("c3", it.xL, it.xL + 0.3f, it.yB - 0.08f, it.yB) }
                val target = m.step(RunnerObs(t, x, 0.08f, 0.72f, 0.82f, count, things, emptyList())).targetX
                t += 50; x += (target - x).coerceIn(-0.03f, 0.03f)
                if (t >= next && rows > 0) { obs += Ob(0.15f + r.nextFloat() * 0.4f, 0.12f); rows--; next = t + 1200 }
                for (ob in obs) {
                    val b = ob.yB; ob.yB += 0.016f
                    if (!ob.done && b < 0.72f && ob.yB >= 0.72f) {
                        ob.done = true
                        if (minOf(ob.xL + 0.3f, x + 0.06f) - maxOf(ob.xL, x - 0.06f) > 0f) { count = maxOf(1, (count * keep).toInt()); hits++ }
                    }
                }
                obs.removeAll { it.yB > 1f }
                if (count <= 3) break                  // armata a murit: nivel pierdut
                if (rows == 0 && obs.isEmpty()) break
            }
            m.endLevel(count > 3); m.resetLevel()
        }
        for (i in 0 until 20) level(100 + i, 1.0)     // la început: inofensiv
        val before = m.thingEffect("c3")
        hits = 0
        for (i in 0 until 15) level(200 + i, 0.4)     // apoi: ucide 60%
        val early = hits; hits = 0
        for (i in 0 until 10) level(300 + i, 0.4)
        val late = hits
        val after = m.thingEffect("c3")
        println("RĂZGÂNDIRE: efect înainte ${"%.2f".format(before)}, după ${"%.2f".format(after)}; atingeri: primele 15 niveluri $early, ultimele 10 niveluri $late")
        assertTrue("ar trebui să se răzgândească: efect $before → $after", after < before - 0.03)
        assertTrue("după ce s-a răzgândit, ar trebui să ocolească (ultimele 10 niveluri: $late atingeri)", late <= 12)
    }

    /** Memoria veche (RUN10, 14 tipuri) se mută în noua așezare (24 de tipuri) fără să se piardă ce știa. */
    @Test
    fun oldMemoryIsMigratedNotLost() {
        val row = DoubleArray(14 * 2 * 5); row[30] = 4.0           // tipul 1, întârzierea 1, „atingere”
        val text = "RUN10\nY\tc7\t1\t5.0\nF\t30\t-2.0\t" + row.joinToString(",") + "\n"
        val m = MarixRunner(Random(1))
        m.import(text)
        val e = m.thingEffect("c7")
        println("MIGRARE: efect „c7” după mutare ${"%.2f".format(e)}")
        assertTrue("ar trebui să-și amintească pericolul (efect $e)", e < -0.3)
        assertTrue(m.export().startsWith("RUN11"))
    }
}
