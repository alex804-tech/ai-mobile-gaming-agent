package ro.aigaming.agent.memory

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * „Caietul” AI-ului pentru un joc: lecții învățate, ce a învățat fiecare strategie,
 * statistici totale. Se salvează în memoria telefonului => învățarea rămâne între sesiuni.
 */
class GameMemory(context: Context, val packageName: String) {
    /** pentru memorii înrudite (ex. experiența generală MARIX, comună tuturor jocurilor) */
    val appContext: Context = context.applicationContext
    private val file = File(File(context.filesDir, "games").apply { mkdirs() },
        packageName.replace(Regex("[^\\w.-]"), "_") + ".json")
    private val data: JSONObject = try {
        if (file.exists()) JSONObject(file.readText()) else JSONObject()
    } catch (e: Exception) {
        JSONObject() // fișier stricat => pornim de la zero
    }

    init {
        if (!data.has("notes")) data.put("notes", JSONArray())
        if (!data.has("strategies")) data.put("strategies", JSONObject())
        if (!data.has("totals")) data.put("totals", JSONObject())
    }

    // ----- lecții în cuvinte (scrise de AI-ul multimodal) -----
    val notes: List<String>
        @Synchronized get() {
            val arr = data.getJSONArray("notes")
            return (0 until arr.length()).map { arr.getString(it) }
        }

    @Synchronized
    fun addNote(note: String): Boolean {
        val clean = note.trim().replace(Regex("\\s+"), " ").take(300)
        if (clean.isEmpty()) return false
        val current = notes
        if (current.any { it.equals(clean, ignoreCase = true) }) return false
        val updated = (current + clean).takeLast(MAX_NOTES)
        data.put("notes", JSONArray(updated))
        return true
    }

    // ----- starea internă a fiecărei strategii -----
    @Synchronized
    fun strategyState(id: String): JSONObject = data.getJSONObject("strategies").optJSONObject(id) ?: JSONObject()

    @Synchronized
    fun setStrategyState(id: String, state: JSONObject) {
        data.getJSONObject("strategies").put(id, state)
    }

    // ----- statistici totale -----
    @Synchronized
    fun total(key: String): Long = data.getJSONObject("totals").optLong(key, 0)

    @Synchronized
    fun addTotal(key: String, value: Long) {
        val t = data.getJSONObject("totals")
        t.put(key, t.optLong(key, 0) + value)
    }

    @Synchronized
    fun save() {
        try {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(data.toString())
            tmp.renameTo(file)
        } catch (_: Exception) {
        }
    }

    companion object {
        const val MAX_NOTES = 60
    }
}
