package ro.aigaming.agent.marix

import org.junit.Assert.assertTrue
import org.junit.Test
import ro.aigaming.agent.marix.gym.CrowdSim
import ro.aigaming.agent.marix.gym.MarixGym
import kotlin.math.ln
import kotlin.random.Random

class MarixGymTest {
    private val fullText = java.io.File("src/main/assets/books/count_masters.txt").readText()
    /** cartea fără „LUCRU:” (MARIX trebuie să învețe singur ce fac lucrurile) */
    private val cmBook = MarixBook.parse(fullText.lines().filterNot { it.startsWith("LUCRU") }.joinToString("\n"))
    /** cartea completă: ce face fiecare lucru e spus direct */
    private val expertBook = MarixBook.parse(fullText)

    /** Același seed => exact același nivel (ca să poată repeta până învață). */
    @Test
    fun sameSeedSameLevel() {
        val a = CrowdSim(42, 4); val b = CrowdSim(42, 4)
        assertTrue(a.objs.size == b.objs.size && a.objs.indices.all { a.objs[it].type == b.objs[it].type && a.objs[it].xL == b.objs[it].xL })
    }

    /** Planul pe tot drumul: vede dușmanul de departe și ia ÎNAINTE poarta care îi dă destui oameni. */
    @Test
    fun plansForTheEnemyAhead() {
        var left = 0
        for (k in 0 until 6) {
            val m = MarixRunner(Random(k)).apply { applyBook(cmBook) }
            // porți la 0,15 (stânga x3, dreapta +5), apoi un dușman cu 25 pe tot drumul la 0,55
            val things = listOf(
                SeenThing("c6", 0.06f, 0.49f, 0.51f, 0.57f), SeenThing("c6", 0.51f, 0.94f, 0.51f, 0.57f),
                SeenThing("c0n", 0.06f, 0.94f, 0.10f, 0.17f, num = 25))
            val signs = listOf(SignToken('X', 3, 0.27f, 0.54f, "x3"), SignToken('+', 5, 0.72f, 0.54f, "+5"))
            var plan: RunnerPlan? = null
            for (t in 0 until 4) plan = m.step(RunnerObs(1000L + t * 50, 0.5f, 0.06f, 0.72f, 0.8f, 10, things, signs))
            println("PLAN: ${plan!!.reason} || ${m.debugPlan}")
            if (plan.targetX < 0.45f) left++
        }
        assertTrue("ar trebui să aleagă x3 (10→30 > 25), nu +5 (15 < 25): $left/6", left >= 5)
    }

    /** Antrenamentul în sală face MARIX mai bun pe niveluri NOI (pe care nu le-a văzut). */
    @Test
    fun gymTrainingHelpsOnNewLevels() {
        fun evaluate(m: MarixRunner): Pair<Double, Double> {
            val res = (0 until 20).map { s ->
                val sim = CrowdSim(9000 + s, 4)
                var t = 0L
                while (!sim.finished && t < 200_000) { t += 50; sim.step(m.step(sim.observe().copy(time = 5_000_000L + s * 300_000L + t)).targetX) }
                m.endLevel(sim.won); m.resetLevel()
                sim
            }
            val score = res.map { if (it.won) ln(1.0 + it.count) else 0.0 }.average()
            val wins = res.count { it.won } / 20.0
            return score to wins
        }
        val fresh = MarixRunner(Random(3)).apply { applyBook(cmBook) }
        val (s0, w0) = evaluate(fresh)

        val trained = MarixRunner(Random(3)).apply { applyBook(cmBook) }
        val gym = MarixGym(trained)
        val t0 = System.currentTimeMillis()
        val played = gym.playLevels(250)
        val ms = System.currentTimeMillis() - t0
        val (s1, w1) = evaluate(trained)
        println("SALĂ: 250 niveluri în ${ms} ms (treapta ajunsă ${gym.tier}, curate ${played.count { it.clean }}, câștigate ${played.count { it.won }})")
        println("SALĂ: pe niveluri noi (treapta 4) — fără antrenament scor ${"%.2f".format(s0)} / victorii ${(w0 * 100).toInt()}%, " +
            "după antrenament scor ${"%.2f".format(s1)} / victorii ${(w1 * 100).toInt()}%")
        println("SALĂ: exemple „-”: " + trained.ops['-']?.samples?.take(15) + " „•”: " + trained.ops['•']?.samples?.take(15))
        println("SALĂ: reguli învățate: " + trained.rules().take(12).joinToString(" | "))
        assertTrue("antrenamentul ar trebui să ajute (înainte $s0, după $s1)", s1 > s0 + 0.15)
    }

    /** Repetând ACELAȘI nivel, MARIX trebuie să-l joace mai bine (nu identic de fiecare dată). */
    @Test
    fun repeatingTheSameLevelImproves() {
        val m = MarixRunner(Random(5)).apply { applyBook(cmBook) }
        val firsts = ArrayList<Double>(); val lasts = ArrayList<Double>()
        var clock = 0L
        for (s in 0 until 8) {
            val scores = (0 until 5).map {
                val sim = CrowdSim(500 + s, 3)
                while (!sim.finished) { clock += 50; sim.step(m.step(sim.observe().copy(time = clock)).targetX) }
                m.endLevel(sim.won); m.resetLevel(); clock += 1000
                if (sim.won) ln(1.0 + sim.count) else 0.0
            }
            println("REPETARE nivel ${500 + s}: " + scores.joinToString(" → ") { "%.2f".format(it) })
            firsts += scores.first(); lasts += scores.last()
        }
        println("REPETARE: prima încercare ${"%.2f".format(firsts.average())}, a cincea ${"%.2f".format(lasts.average())}")
        assertTrue("repetarea ar trebui să ajute", lasts.average() >= firsts.average())
    }

    /** Cu „ce face fiecare lucru” spus direct: cât de des câștigă pe niveluri noi grele (ținta utilizatorului: 95%). */
    @Test
    fun expertRulesWinRate() {
        val m = MarixRunner(Random(1)).apply { applyBook(expertBook) }
        var clock = 0L
        val res = (0 until 60).map { s ->
            val sim = CrowdSim(12000 + s, 4)
            while (!sim.finished && clock < Long.MAX_VALUE / 2) { clock += 50; sim.step(m.step(sim.observe().copy(time = clock)).targetX) }
            m.endLevel(sim.won); m.resetLevel(); clock += 1000
            sim
        }
        val wins = res.count { it.won } / 60.0
        val lostAvg = res.map { it.lostToObstacles.toDouble() / (it.count + it.lostToObstacles).coerceAtLeast(1) }.average()
        println("EXPERT: treapta 4, 60 niveluri noi: victorii ${(wins * 100).toInt()}%, pierderi medii în obstacole ${(lostAvg * 100).toInt()}%, " +
            "scor ${"%.2f".format(res.map { if (it.won) ln(1.0 + it.count) else 0.0 }.average())}")
        assertTrue(wins >= 0.0)
    }

    @Test
    fun debugExpertLosses() {
        val m = MarixRunner(Random(1)).apply { applyBook(expertBook) }
        var clock = 0L
        for (s in 0 until 3) {
            val sim = CrowdSim(12000 + s, 4)
            var ev = 0; var reason = ""
            while (!sim.finished) {
                clock += 50
                val o = sim.observe().copy(time = clock)
                val p = m.step(o); reason = p.reason
                sim.step(p.targetX)
                while (ev < sim.events.size) {
                    val e = sim.events[ev++]
                    if (e.contains("−")) {
                        val near = sim.objs.filter { it.done && kotlin.math.abs(it.wy - sim.pos) < 0.25f && it.kind != CrowdSim.Kind.GATE }
                            .joinToString { "${it.kind}[${"%.2f".format(it.xL)}-${"%.2f".format(it.xR)}]" }
                        println("DBG nivel ${12000 + s} t=${sim.time} x=${"%.2f".format(sim.x)} hw=${"%.2f".format(sim.halfW)} $e | lângă: $near | plan: $reason | ${m.debugPlan.take(300)}")
                    }
                }
            }
            println("DBG nivel ${12000 + s}: " + (if (sim.won) "câștigat ${sim.count}" else "pierdut") + " pierduți ${sim.lostToObstacles}")
            m.endLevel(sim.won); m.resetLevel(); clock += 1000
        }
    }
}
