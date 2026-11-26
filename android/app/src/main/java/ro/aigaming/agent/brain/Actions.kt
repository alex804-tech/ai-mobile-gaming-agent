package ro.aigaming.agent.brain

/** Acțiunile pe care AI-ul le poate face. Coordonatele sunt în pixeli reali ai ecranului. */
sealed class Action {
    data class Tap(val x: Float, val y: Float) : Action()
    data class Swipe(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val durationMs: Long = 300) : Action()
    data class LongPress(val x: Float, val y: Float, val durationMs: Long = 800) : Action()
    data class Key(val name: String) : Action()          // BACK sau HOME
    data class Wait(val ms: Long) : Action()
    data class Launch(val pkg: String) : Action()

    val isWait: Boolean get() = this is Wait

    fun describe(): String = when (this) {
        is Tap -> "Atinge (${x.toInt()}, ${y.toInt()})"
        is Swipe -> "Swipe (${x1.toInt()},${y1.toInt()}) → (${x2.toInt()},${y2.toInt()})"
        is LongPress -> "Ține apăsat (${x.toInt()}, ${y.toInt()}) $durationMs ms"
        is Key -> "Tasta $name"
        is Wait -> "Așteaptă $ms ms"
        is Launch -> "Deschide $pkg"
    }
}

/** O decizie: ce acțiuni facem și DE CE (afișat în AI THINKING). */
data class Decision(
    val actions: List<Action>,
    val reasoning: String,
    val source: String,
    val confidence: Float = 0.5f,
    val gameState: String = "",
    val event: String = "",              // "game_over" / "level_complete" (dacă strategia își dă seama)
    val plan: String = "",
)
