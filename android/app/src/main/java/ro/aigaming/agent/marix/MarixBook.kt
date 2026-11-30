package ro.aigaming.agent.marix

/**
 * O „carte” din Biblioteca MARIX: cunoștințe de pornire despre un tip de joc (sau despre jocuri în general),
 * scrise ca text simplu, pe care oricine le poate citi și completa. Îi dau lui MARIX un avantaj („talent”),
 * dar NU îl opresc din învățat: experiența poate contrazice cartea.
 *
 * Formatul (o regulă pe rând):
 *   CARTE: nume            TIP: tipul jocului         PACHET: pachet Android   CUVINTE: A | B
 *   DESCRIERE: text liber (pentru oameni și pentru jurnal)
 *   SEMN x X × = înmulțește | adună | scade | împarte | nimic
 *   BUTON BUN: A | B        BUTON RĂU: A | B
 *   PRUDENT: …              (lucrurile necunoscute din drum sunt probabil obstacole)
 *   PIERDEREA DOARE: 1.5    (pierderile cântăresc mai mult decât câștigurile egale)
 *   FEREASTRĂ: colțul de sus închide
 */
class MarixBook(
    val name: String,
    val type: String,
    val packages: Set<String>,
    val keywords: Set<String>,
    val description: List<String>,
    /** simbol → ipoteza OpModel (H_ADD, H_SUB, H_MUL, H_DIV, H_NONE) */
    val signs: Map<Char, Int>,
    val goodButtons: Set<String>,
    val badButtons: Set<String>,
    val prudent: Boolean,
    val lossAversion: Double,
    val windowCornerCloses: Boolean,
    /** „eu” = cel de jos, cu numărul meu într-o bulă de culoarea mea deasupra */
    val selfHasNumber: Boolean = false,
    /** marginile drumului/ecranului sunt periculoase */
    val edgesDangerous: Boolean = false,
    /** „LUCRU: tipare = efect”: ce face fiecare lucru, spus direct (în ordine; primul tipar care se potrivește câștigă) */
    val thingRules: List<Pair<Regex, Double>> = emptyList(),
    /** „RAMPĂ: tipare”: lucrurile pe care sari (peste ce urmează imediat după ele) */
    val rampTypes: List<Regex> = emptyList(),
) {
    /** efectul spus direct de carte pentru un tip de lucru (ln al schimbării), sau null dacă nu spune nimic */
    fun thingEffect(type: String): Double? = thingRules.firstOrNull { it.first.matches(type) }?.second

    fun matches(pkg: String, gameName: String): Boolean {
        val g = gameName.uppercase()
        return pkg in packages || keywords.any { it.isNotBlank() && g.contains(it) }
    }

    companion object {
        fun parse(text: String): MarixBook {
            var name = ""; var type = ""
            val pk = HashSet<String>(); val kw = HashSet<String>(); val desc = ArrayList<String>()
            val signs = HashMap<Char, Int>(); val good = HashSet<String>(); val bad = HashSet<String>()
            var prudent = false; var loss = 1.0; var corner = false; var selfNum = false; var edges = false
            val rules = ArrayList<Pair<Regex, Double>>()
            val ramps = ArrayList<Regex>()
            for (raw in text.lines()) {
                val l = raw.trim()
                if (l.isEmpty() || l.startsWith("#")) continue
                val i = l.indexOf(':')
                val head = if (i > 0) l.substring(0, i).trim().uppercase() else ""
                val body = if (i > 0) l.substring(i + 1).trim() else ""
                fun list() = body.split('|').map { it.trim().uppercase() }.filter { it.isNotEmpty() }
                when {
                    head == "CARTE" -> name = body
                    head == "TIP" -> type = body
                    head == "PACHET" -> pk += body.split('|').map { it.trim() }
                    head == "CUVINTE" -> kw += list()
                    head == "DESCRIERE" -> desc += body
                    head == "BUTON BUN" -> good += list()
                    head == "BUTON RĂU" || head == "BUTON RAU" -> bad += list()
                    head == "PRUDENT" -> prudent = true
                    head == "MARGINI" -> edges = body.lowercase().contains("pericul")
                    head == "RAMPĂ" || head == "RAMPA" -> for (pat in body.split(Regex("\\s+")).filter { it.isNotBlank() })
                        ramps += Regex(pat.split('*').joinToString(".*") { Regex.escape(it) })
                    head == "LUCRU" && body.contains('=') -> {
                        // tipare cu „*” (orice): „c6* c7 = 0”, „*+0* = -0.9”
                        val eff = body.substringAfter('=').trim().split(Regex("\\s+"))[0].replace(',', '.').toDoubleOrNull()
                        if (eff != null) for (pat in body.substringBefore('=').trim().split(Regex("\\s+")).filter { it.isNotBlank() })
                            rules += Regex(pat.split('*').joinToString(".*") { Regex.escape(it) }) to eff
                    }
                    head == "EU" -> selfNum = body.lowercase().contains("număr") || body.lowercase().contains("numar")
                    head == "PIERDEREA DOARE" -> loss = body.replace(',', '.').toDoubleOrNull()?.coerceIn(1.0, 3.0) ?: 1.5
                    head == "FEREASTRĂ" || head == "FEREASTRA" -> corner = body.lowercase().contains("închide") || body.lowercase().contains("inchide")
                    l.uppercase().startsWith("SEMN ") && l.contains('=') -> {
                        val syms = l.substring(5, l.indexOf('=')).trim().split(Regex("\\s+")).filter { it.length == 1 }
                        val m = l.substring(l.indexOf('=') + 1).trim().lowercase()
                        val h = when {
                            m.startsWith("înmul") || m.startsWith("inmul") -> MarixRunner.OpModel.H_MUL
                            m.startsWith("adun") -> MarixRunner.OpModel.H_ADD
                            m.startsWith("scad") -> MarixRunner.OpModel.H_SUB
                            m.startsWith("împ") || m.startsWith("imp") -> MarixRunner.OpModel.H_DIV
                            else -> MarixRunner.OpModel.H_NONE
                        }
                        for (sy in syms) { signs[sy[0]] = h; signs[sy[0].uppercaseChar()] = h }
                    }
                }
            }
            return MarixBook(name, type, pk, kw, desc, signs, good, bad, prudent, loss, corner, selfNum, edges, rules, ramps)
        }

        /** Combină cartea generală cu cartea jocului (cea a jocului are prioritate). */
        fun merge(general: MarixBook?, game: MarixBook?): MarixBook? {
            if (general == null) return game
            if (game == null) return general
            return MarixBook(game.name, game.type, game.packages, game.keywords, general.description + game.description,
                general.signs + game.signs, general.goodButtons + game.goodButtons,
                (general.badButtons + game.badButtons) - game.goodButtons,
                game.prudent || general.prudent, maxOf(game.lossAversion, general.lossAversion),
                game.windowCornerCloses || general.windowCornerCloses, game.selfHasNumber || general.selfHasNumber, game.edgesDangerous || general.edgesDangerous,
                game.thingRules + general.thingRules, game.rampTypes + general.rampTypes)
        }
    }
}
