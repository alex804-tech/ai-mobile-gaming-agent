package ro.aigaming.agent.marix.gym

import ro.aigaming.agent.marix.MarixRunner
import kotlin.math.ln
import kotlin.math.max

/**
 * Antrenorul: îl pune pe MARIX (același [MarixRunner], aceeași memorie ca în jocul real) să joace în [CrowdSim].
 *
 * Programa (ca la școală):
 *  - repetă ACELAȘI nivel până îl trece „curat” (câștigă fără să piardă oameni în obstacole), cel mult [maxRepeats] ori;
 *  - după [toPromote] niveluri curate la rând pe o treaptă, urcă la treapta următoare (0 porți … 4 tot);
 *  - din când în când recapitulează o treaptă mai ușoară, ca să nu uite.
 * Timpul e „virtual”: un pas = 50 ms de joc, oricât de repede rulează calculatorul.
 */
class MarixGym(val runner: MarixRunner, var tier: Int = 0, private var seed: Int = 1) {
    var sim = CrowdSim(seed, tier)
        private set
    var attempt = 1; private set
    var levelsPlayed = 0; private set
    var levelsWon = 0; private set
    var cleanStreak = 0; private set
    var lastReason = ""; private set
    val history = ArrayList<Result>()          // ultimele niveluri (pentru grafic)
    var maxRepeats = 4
    var toPromote = 3
    private var clock = 0L                     // timpul pentru MARIX (continuă de la un nivel la altul)
    /** dacă e setat, conduce rețeaua neuronală (MARIX doar privește) */
    @Volatile var pilot: NeuralPilot? = null

    data class Result(val tier: Int, val seed: Int, val attempt: Int, val won: Boolean, val clean: Boolean,
                      val count: Int, val ideal: Int, val lost: Int)

    /** Un pas de 50 ms. Întoarce rezultatul dacă nivelul s-a terminat. */
    fun tick(): Result? {
        clock += 50
        val o = sim.observe().copy(time = clock)
        val p = pilot
        if (p != null) {
            val tx = p.step(o)
            lastReason = "🧠 Rețeaua: merg la ${(tx * 100).toInt()}%"
            sim.step(tx)
        } else {
            val plan = runner.step(o)
            lastReason = plan.reason
            sim.step(plan.targetX)
        }
        if (!sim.finished) return null
        return finishLevel()
    }

    private fun finishLevel(): Result {
        if (pilot != null) pilot?.reset() else { runner.endLevel(sim.won); runner.resetLevel() }
        // „curat” = câștigat fără pierderi (sau aproape: sub 5%)
        val clean = sim.won && sim.lostToObstacles <= 0.05 * (sim.count + sim.lostToObstacles)
        val r = Result(tier, seed, attempt, sim.won, clean, sim.count, sim.idealCount(), sim.lostToObstacles)
        history += r
        if (history.size > 400) history.removeAt(0)
        levelsPlayed++
        if (sim.won) levelsWon++
        // programa
        if (clean) {
            cleanStreak++
            nextLevel()
            if (cleanStreak >= toPromote && tier < 4) { tier++; cleanStreak = 0; seed++; restart() }
        } else if (attempt >= maxRepeats) {
            cleanStreak = 0
            nextLevel()
        } else {
            attempt++
            restart()                         // ACELAȘI nivel, din nou
        }
        clock += 1000
        return r
    }

    private fun nextLevel() {
        attempt = 1
        seed++
        // recapitulare: un nivel din 6 e de pe o treaptă mai ușoară
        restart(if (tier > 0 && seed % 6 == 0) tier - 1 else tier)
    }

    private fun restart(t: Int = tier) { sim = CrowdSim(seed, t) }

    /** Joacă [n] niveluri cât de repede se poate (pentru teste / antrenament în fundal). */
    fun playLevels(n: Int, maxTicks: Int = 4000): List<Result> {
        val out = ArrayList<Result>()
        while (out.size < n) {
            var r: Result? = null
            var k = 0
            while (r == null && k++ < maxTicks) r = tick()
            if (r == null) { runner.endLevel(false); runner.resetLevel(); nextLevel(); continue }
            out += r
        }
        return out
    }

    /** Cât de bine joacă acum: media ln(1+oameni la final) / ln(1+ideal) pe ultimele niveluri. */
    fun skill(last: Int = 30): Double {
        val h = history.takeLast(last)
        if (h.isEmpty()) return 0.0
        return h.map { if (it.won) ln(1.0 + it.count) / ln(1.0 + max(1, it.ideal)) else 0.0 }.average()
    }

    fun changeTier(t: Int) { tier = t.coerceIn(0, 4); cleanStreak = 0; attempt = 1; seed++; restart() }
}
