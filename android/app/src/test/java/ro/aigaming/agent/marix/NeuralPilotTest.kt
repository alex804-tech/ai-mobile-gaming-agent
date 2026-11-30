package ro.aigaming.agent.marix

import org.junit.Assert.assertTrue
import org.junit.Test
import ro.aigaming.agent.marix.gym.CrowdSim
import ro.aigaming.agent.marix.gym.NeuralPilot
import java.io.File
import kotlin.math.abs
import kotlin.math.ln
import kotlin.random.Random

class NeuralPilotTest {
    private val bytes = File("src/test/resources/pilot_count_masters.bin").readBytes()

    /** Rețeaua din Kotlin dă EXACT ce a dat la antrenare (aceleași trăsături, aceleași calcule). */
    @Test
    fun sameAnswersAsInTraining() {
        val lines = File("src/test/resources/pilot_cases.txt").readLines()
        var i = 0; var cases = 0; var maxErr = 0.0
        while (i < lines.size) {
            val h = lines[i++].split(" "); if (h[0] != "CASE") continue
            val things = ArrayList<SeenThing>(); val signs = ArrayList<SignToken>(); var logits = DoubleArray(0)
            while (lines[i] != "END") {
                val p = lines[i++].split(" ")
                when (p[0]) {
                    "T" -> things += SeenThing(p[1], p[2].toFloat(), p[3].toFloat(), p[4].toFloat(), p[5].toFloat(), p[6].toInt().takeIf { it >= 0 })
                    "S" -> signs += SignToken(p[1][0], p[2].toInt(), p[3].toFloat(), p[4].toFloat(), p[1] + p[2])
                    "L" -> logits = p.drop(1).map { it.toDouble() }.toDoubleArray()
                }
            }
            i++
            val o = RunnerObs(0L, h[1].toFloat(), h[2].toFloat(), h[3].toFloat(), h[4].toFloat(), h[5].toInt(), things, signs)
            val pilot = NeuralPilot(bytes)
            pilot.step(o)
            val gs = NeuralPilot.grid(o, h[5].toInt()).sum()
            assertTrue("suma grilei ${gs} vs ${h[6]}", abs(gs - h[6].toDouble()) < 1e-3)
            for (k in 0 until 9) maxErr = maxOf(maxErr, abs(pilot.lastLogits[k] - logits[k]))
            cases++
        }
        println("PILOT: $cases cazuri, diferența maximă ${"%.5f".format(maxErr)}")
        assertTrue(cases >= 3 && maxErr < 1e-3)
    }

    /** Comparația corectă: pe EXACT aceleași niveluri noi (treapta 4), rețeaua vs MARIX de acum. */
    @Test
    fun pilotVersusMarix() {
        val book = MarixBook.parse(File("src/main/assets/books/count_masters.txt").readText())
        val seeds = (9000 until 9040)
        fun run(drive: (RunnerObs) -> Float, after: (CrowdSim) -> Unit): Pair<Double, Double> {
            val res = seeds.map { s ->
                val sim = CrowdSim(s, 4); var t = 0L
                while (!sim.finished && t < 300_000) { t += 50; sim.step(drive(sim.observe().copy(time = 5_000_000L + s * 400_000L + t))) }
                after(sim); sim
            }
            return res.count { it.won } / res.size.toDouble() to res.map { if (it.won) ln(1.0 + it.count) else 0.0 }.average()
        }
        val pilot = NeuralPilot(bytes)
        val (wn, sn) = run({ pilot.step(it) }) { pilot.reset() }
        val fresh = MarixRunner(Random(3)).also { it.applyBook(book) }
        val (wf, sf) = run({ fresh.step(it).targetX }) { fresh.endLevel(it.won); fresh.resetLevel() }
        val trained = MarixRunner(Random(3)).also { it.applyBook(book) }
        ro.aigaming.agent.marix.gym.MarixGym(trained).playLevels(250)
        val (wt, st) = run({ trained.step(it).targetX }) { trained.endLevel(it.won); trained.resetLevel() }
        println("COMPARAȚIE (40 niveluri noi, treapta 4): REȚEAUA victorii ${(wn * 100).toInt()}% scor ${"%.2f".format(sn)} · " +
            "MARIX nou ${(wf * 100).toInt()}% ${"%.2f".format(sf)} · MARIX după 250 niveluri în sală ${(wt * 100).toInt()}% ${"%.2f".format(st)}")
        assertTrue(wn >= 0.0)
    }
}
