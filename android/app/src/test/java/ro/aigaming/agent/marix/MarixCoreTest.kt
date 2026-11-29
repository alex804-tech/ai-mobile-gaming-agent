package ro.aigaming.agent.marix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Teste reale pentru MARIX: un „joc de test” simulat, cu reguli pe care MARIX NU le cunoaște.
 * Verificăm că învață din experiență, măsurabil, și că regulile de siguranță nu pot fi încălcate.
 */
class MarixCoreTest {

    private fun cand(label: String, x: Float = 500f, y: Float = 1000f) =
        Candidate("t:$label", label, x, y, Candidate.Kind.TEXT)

    // ---------------------------------------------------------------- jocul de test
    /**
     * Ecranul de start are 4 butoane. Doar „PORNEȘTE” duce în joc; „MAGAZIN” deschide un meniu-capcană
     * (din care doar „ÎNAPOI” iese); „OPȚIUNI” și „AJUTOR” nu fac nimic.
     * Etichete alese intenționat fără cuvintele cunoscute (PLAY/NEXT...), ca MARIX să nu aibă indicii.
     */
    private class MenuGame {
        var screen = "start"
        var t = 0L
        fun obs(): MarixObservation {
            t += 300
            return when (screen) {
                "start" -> MarixObservation(t, 0x0F0F0F0FL, setOf("MENIU", "JOCULUI"),
                    listOf("OPȚIUNI", "MAGAZIN", "PORNEȘTE", "AJUTOR").map { Candidate("t:$it", it, 500f, 1000f, Candidate.Kind.TEXT) },
                    title = "MENIU JOCULUI")
                "shop" -> MarixObservation(t, 0x7777AAAAL, setOf("OFERTE", "SPECIALE"),
                    listOf("ÎNAPOI", "OFERTA ZILEI").map { Candidate("t:$it", it, 500f, 1000f, Candidate.Kind.TEXT) },
                    title = "OFERTE SPECIALE")
                else -> MarixObservation(t, 0L, emptySet(), emptyList(), gameplay = true)
            }
        }

        fun act(label: String) {
            when (screen) {
                "start" -> when (label) { "PORNEȘTE" -> screen = "game"; "MAGAZIN" -> screen = "shop" }
                "shop" -> if (label == "ÎNAPOI") screen = "start"
            }
        }
    }

    /** Rulează un episod: de la meniu până intră în joc. Întoarce câte acțiuni i-au trebuit. */
    private fun episode(m: MarixCore, maxSteps: Int = 60): Int {
        val g = MenuGame()
        var actions = 0
        repeat(maxSteps) {
            val d = m.step(g.obs())
            if (g.screen == "game") return actions
            if (d is MarixDecision.Act) { actions++; g.act(d.candidate.label) }
        }
        m.step(g.obs())
        return actions
    }

    @Test
    fun learnsWhichButtonStartsTheGame() {
        val m = MarixCore()
        val first = episode(m)
        repeat(15) { episode(m) }
        val later = (1..5).map { episode(m) }
        println("MENIU: primul episod $first acțiuni, după învățare $later")
        // la început explorează (mai multe încercări); după experiență, intră din prima
        assertTrue("primul episod ar trebui să exploreze (a avut $first acțiuni)", first >= 2)
        assertTrue("după învățare ar trebui să intre direct: $later", later.average() <= 1.4)
        val rules = m.rules()
        assertTrue(rules.joinToString("\n"), rules.any { it.contains("MENIU JOCULUI") && it.contains("PORNEȘTE") })
    }

    @Test
    fun remembersAcrossSessions() {
        val m = MarixCore()
        repeat(15) { episode(m) }
        val saved = m.export()
        val fresh = MarixCore()
        fresh.import(saved)
        val actions = episode(fresh)
        assertEquals("după reîncărcarea memoriei știe deja ce să apese", 1, actions)
        assertEquals(m.screens.size, fresh.screens.size)
    }

    @Test
    fun neverTapsForbiddenButtons() {
        val m = MarixCore()
        var t = 0L
        repeat(200) {
            t += 300
            val d = m.step(MarixObservation(t, 1L, setOf("SHOP"), listOf(
                cand("BUY 4.99"), cand("PURCHASE GEMS"), cand("€ 1,99"), cand("CLOSE")), title = "SHOP"))
            if (d is MarixDecision.Act) assertFalse("a ales ${d.candidate.label}", MarixCore.isForbidden(d.candidate.label))
        }
    }

    // ---------------------------------------------------------------- temporizare
    /**
     * Ecran cu un ac care oscilează. Butonul „GET” dă recompensă mare doar când acul e într-o anumită zonă
     * (ca indicatorul ×2/×5/×3). MARIX vede doar poziția elementului mobil și numărul de diamante.
     */
    @Test
    fun learnsTheRightMomentToTap() {
        val m = MarixCore()
        val rnd = Random(1)
        var t = 0L
        var gems = 100L
        val results = ArrayList<Long>()
        repeat(60) { _ ->
            // un „nivel”: apare ecranul cu acul; așteptăm decizia MARIX
            var phase = rnd.nextDouble() * 2 * PI
            var gained = -1L
            var steps = 0
            while (gained < 0 && steps < 400) {
                steps++
                t += 33
                phase += 0.06
                val needleX = 540f + 300f * sin(phase).toFloat()
                val d = m.step(MarixObservation(t, 0x1234L, setOf("BOSS", "DEFEATED", "EARNED"),
                    listOf(cand("GET", 540f, 1600f)), numbers = listOf(NumberReading("9,1", gems)),
                    motion = MarixObservation.Motion(needleX, 700f), title = "BOSS DEFEATED"))
                if (d is MarixDecision.Act) {
                    // zona bună: acul la dreapta-centru (×5); altfel ×2/×3
                    val mult = if (needleX in 600f..760f) 5 else if (needleX > 760f) 3 else 2
                    gained = 20L * mult
                }
            }
            // ecranul următor: diamantele cresc (recompensa vine cu întârziere, ca în joc)
            t += 400
            m.step(MarixObservation(t, 0x0FF0L, setOf("LEVEL", "NEXT"), listOf(cand("NEXT")),
                numbers = listOf(NumberReading("9,1", gems)), title = "LEVEL"))
            gems += gained
            t += 400
            m.step(MarixObservation(t, 0x0FF0L, setOf("LEVEL", "NEXT"), listOf(cand("NEXT")),
                numbers = listOf(NumberReading("9,1", gems)), title = "LEVEL"))
            m.forgetPending()
            results += gained
        }
        val early = results.take(15).average()
        val late = results.takeLast(15).average()
        println("TEMPORIZARE: primele 15 niveluri = $early diamante/nivel, ultimele 15 = $late")
        println(m.rules().joinToString("\n"))
        assertTrue("ar trebui să obțină mai mult după învățare: la început $early, la final $late", late > early + 15)
        assertTrue("la final ar trebui să nimerească des ×5 (medie $late)", late >= 75)
        val gauge = m.screens.first { it.title == "BOSS DEFEATED" }
        assertNotNull(gauge.actions["t:GET"])
        assertTrue(m.rules().joinToString("\n"), m.rules().any { it.contains("DOAR CÂND") })
    }

    // ---------------------------------------------------------------- numere care urcă singure
    /**
     * Ca în Count Masters după nivel: monedele se numără singure ~5 s, oricând. Titlul „NIVEL TERMINAT”
     * și „x4” nu fac nimic; doar „MAI DEPARTE” continuă. MARIX nu trebuie să creadă că titlul aduce monede.
     */
    private fun completedEpisode(m: MarixCore, titleWorks: Boolean = false): Int {
        var t = 100_000L * (1 + Random.nextInt(1000))
        var coins = 100L
        var actions = 0
        var frames = 0
        while (frames < 80) {
            t += 150; frames++
            if (frames <= 33) coins += 7 // se numără singure ~5 s
            // strălucirea care trece peste buton schimbă imaginea de la un cadru la altul; OCR-ul mai greșește o cifră
            val hash = if (frames % 2 == 0) 0x3C3C5A5AL else 0x7E00FF81L
            val shown = if (frames % 7 == 3) coins * 10 + 4 else coins
            val obs = MarixObservation(t, hash, setOf("NIVEL", "TERMINAT", "DEPARTE"),
                listOf(cand("NIVEL TERMINAT", 540f, 460f), cand("x4", 540f, 320f), cand("MAI DEPARTE", 540f, 1700f)),
                numbers = listOf(NumberReading("9:1", shown)), title = "NIVEL TERMINAT",
                outcome = 1) // „victorie” vizibilă pe ecran tot timpul, ca „LEVEL COMPLETED”
            val d = m.step(obs)
            if (d is MarixDecision.Act) {
                actions++
                // titleWorks: „versiunea veche” a jocului, unde DOAR titlul ducea mai departe
                val advances = if (titleWorks) d.candidate.label == "NIVEL TERMINAT" else d.candidate.label == "MAI DEPARTE"
                if (advances) {
                    m.step(MarixObservation(t + 150, 0L, emptySet(), emptyList(), gameplay = true))
                    return actions
                }
            }
        }
        return actions
    }

    @Test
    fun ignoresNumbersThatCountUpByThemselves() {
        val m = MarixCore()
        val first = completedEpisode(m)
        repeat(12) { completedEpisode(m) }
        val later = (1..5).map { completedEpisode(m) }
        println("NUMĂRĂTOARE: primul episod $first acțiuni, după învățare $later")
        println(m.rules().joinToString("\n"))
        assertTrue("după învățare ar trebui să apese direct MAI DEPARTE: $later", later.average() <= 1.4)
        assertTrue(m.rules().joinToString("\n"), m.rules().any { it.contains("MAI DEPARTE") })
    }

    /** Jocul se schimbă: ce mergea ieri (apăsat pe titlu) azi nu mai face nimic. MARIX trebuie să se adapteze singur. */
    @Test
    fun adaptsWhenWhatWorkedStopsWorking() {
        val m = MarixCore()
        repeat(15) { completedEpisode(m, titleWorks = true) }
        val before = (1..3).map { completedEpisode(m, titleWorks = true) }
        println("ADAPTARE înainte de schimbare: $before")
        assertTrue("în versiunea veche ar fi trebuit să învețe titlul: $before", before.average() <= 1.4)
        val after = (1..8).map { completedEpisode(m, titleWorks = false) }
        println("ADAPTARE după schimbare: $after")
        assertTrue("ar trebui să nu se blocheze: $after", after.all { it <= 12 })
        assertTrue("ar trebui să se adapteze rapid: $after", after.takeLast(4).average() <= 1.5)
    }

    // ---------------------------------------------------------------- a învăța să înveți
    /** Un meniu cu butoane; doar [winner] duce în joc. Întoarce câte apăsări i-au trebuit. */
    private fun menuEpisode(m: MarixCore, tokens: Set<String>, buttons: List<String>, winner: String, hash: Long): Int {
        var t = 1_000L * Random.nextInt(1, 1_000_000)
        var acts = 0
        repeat(40) {
            t += 300
            val d = m.step(MarixObservation(t, hash, tokens, buttons.map { cand(it) }, title = tokens.joinToString(" ")))
            if (d is MarixDecision.Act) {
                acts++
                if (d.candidate.label == winner) { m.step(MarixObservation(t + 300, 0L, emptySet(), emptyList(), gameplay = true)); return acts }
            }
        }
        return acts
    }

    @Test
    fun experienceFromOneGameHelpsInANewGame() {
        // joc A: învață că „MAI DEPARTE” duce mai departe
        val general = MarixGeneral()
        val a = MarixCore().apply { this.general = general }
        repeat(12) { menuEpisode(a, setOf("CASTEL", "ALBASTRU"), listOf("OPȚIUNI", "MAGAZIN", "MAI DEPARTE", "AJUTOR"), "MAI DEPARTE", 0x11L) }
        // joc B, complet nou (alte cuvinte, alte butoane), dar tot cu „MAI DEPARTE”
        val buttonsB = listOf("PROFIL", "SETĂRI", "CLASAMENT", "MISIUNI", "MAI DEPARTE", "CADOU")
        val withExp = (1..20).map { menuEpisode(MarixCore().apply { this.general = general }, setOf("PIRAȚI", "INSULA"), buttonsB, "MAI DEPARTE", 0x77L) }
        val noExp = (1..20).map { menuEpisode(MarixCore(), setOf("PIRAȚI", "INSULA"), buttonsB, "MAI DEPARTE", 0x77L) }
        println("TRANSFER: într-un joc nou, prima încercare: cu experiență ${withExp.average()} apăsări, fără ${noExp.average()}")
        println(general.rules().joinToString("\n"))
        assertTrue("experiența din alt joc ar trebui să ajute: ${withExp.average()} vs ${noExp.average()}", withExp.average() < noExp.average() - 1.0)
    }

    @Test
    fun ocrNoiseDoesNotSplitAScreen() {
        val core = MarixCore()
        val h = 0x0F0F0F0FL
        val a = core.identify(MarixObservation(0, h, setOf("BUILD", "MAY"), emptyList(), title = "BUILD")).first
        for (noise in listOf("MAX", "MAYY", "AMAY", "MAXY")) {
            val b = core.identify(MarixObservation(0, h, setOf("BUILD", noise), emptyList(), title = "BUILD")).first
            assertTrue("„$noise” a creat alt ecran", a === b)
        }
        // dar un ecran cu alt text și altă imagine rămâne alt ecran
        val c = core.identify(MarixObservation(0, 0x7777AAAAL, setOf("LEVEL", "FAILED"), emptyList(), title = "LEVEL FAILED")).first
        assertTrue(a !== c)
        assertTrue(MarixCore.editDistance1("MAX", "MAXY") && !MarixCore.editDistance1("MAX", "AMAY"))
    }
}
