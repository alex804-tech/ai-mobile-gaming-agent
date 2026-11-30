package ro.aigaming.agent

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings as AndroidSettings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import ro.aigaming.agent.brain.Strategies
import ro.aigaming.agent.capture.ScreenCaptureService
import ro.aigaming.agent.control.GameAccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import ro.aigaming.agent.core.AgentEngine
import ro.aigaming.agent.core.KnowledgeVault
import ro.aigaming.agent.core.FlightRecorder
import ro.aigaming.agent.core.Settings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private data class App(val label: String, val pkg: String)

    private lateinit var tvStatus: TextView
    private lateinit var tvAcc: TextView
    private lateinit var tvCap: TextView
    private lateinit var tvHelp: TextView
    private lateinit var btnAcc: Button
    private lateinit var btnCap: Button
    private lateinit var etKey: EditText
    private lateinit var spGame: Spinner
    private lateinit var spStrategy: Spinner
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var btnAuto: Button
    private lateinit var tvDetect: TextView
    private lateinit var ivScreen: ImageView
    private lateinit var tvStats: TextView
    private lateinit var tvStrategy: TextView
    private lateinit var tvThoughts: TextView
    private lateinit var tvReports: TextView

    private var apps: List<App> = emptyList()
    private val ui = Handler(Looper.getMainLooper())
    private val listener: () -> Unit = { render() }
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val ticker = object : Runnable {
        override fun run() { render(); ui.postDelayed(this, 1000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        tvStatus = findViewById(R.id.tvStatus)
        tvAcc = findViewById(R.id.tvAcc)
        tvCap = findViewById(R.id.tvCap)
        tvHelp = findViewById(R.id.tvHelp)
        btnAcc = findViewById(R.id.btnAcc)
        btnCap = findViewById(R.id.btnCap)
        etKey = findViewById(R.id.etKey)
        spGame = findViewById(R.id.spGame)
        spStrategy = findViewById(R.id.spStrategy)
        btnStart = findViewById(R.id.btnStart)
        btnStop = findViewById(R.id.btnStop)
        btnAuto = findViewById(R.id.btnAuto)
        tvDetect = findViewById(R.id.tvDetect)
        ivScreen = findViewById(R.id.ivScreen)
        tvStats = findViewById(R.id.tvStats)
        tvStrategy = findViewById(R.id.tvStrategy)
        tvThoughts = findViewById(R.id.tvThoughts)
        tvReports = findViewById(R.id.tvReports)
        setupReports()

        btnAcc.setOnClickListener {
            startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS))
            Toast.makeText(this, "Caută „AI Gaming Agent” în listă și activează-l.", Toast.LENGTH_LONG).show()
        }
        btnCap.setOnClickListener { requestCapture() }
        // Android 15+ ascunde din capturi ferestrele cu câmpuri de parolă => aplicația apărea neagră
        // cât timp AI-ul captura ecranul. Textul e oricum mascat cu puncte.
        if (Build.VERSION.SDK_INT >= 35) {
            for (id in intArrayOf(R.id.etKey, R.id.etGh)) {
                findViewById<View>(id).setContentSensitivity(View.CONTENT_SENSITIVITY_NOT_SENSITIVE)
            }
        }
        if (Settings.apiKey(this).isNotBlank()) etKey.hint = "cheie salvată ✓ (scrie alta ca s-o schimbi)"
        findViewById<Button>(R.id.btnKey).setOnClickListener {
            Settings.setApiKey(this, etKey.text.toString())
            etKey.setText("")
            etKey.hint = if (Settings.apiKey(this).isNotBlank()) "cheie salvată ✓" else "sk-ant-…"
            Toast.makeText(this, "Salvat.", Toast.LENGTH_SHORT).show()
        }

        setupSpinners()
        handleDevIntent(intent)

        btnStart.setOnClickListener { startSelected() }
        btnStop.setOnClickListener { AgentEngine.stop() }
        btnAuto.setOnClickListener {
            selectedGame()?.let { Settings.setLastGame(this, it.pkg) }
            AgentEngine.setAutoplay(this, !AgentEngine.autoplay)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDevIntent(intent)
    }

    /** Pornire automată a capturii (comanda de dezvoltare „capture” prin ADB). */
    private fun handleDevIntent(i: Intent?) {
        if (i?.getBooleanExtra("auto_capture", false) == true && ScreenCaptureService.instance == null) requestCapture()
    }

    override fun onResume() {
        super.onResume()
        AgentEngine.addListener(listener)
        ui.post(ticker)
        if (Settings.githubToken(this).isNotBlank() && FlightRecorder.pending(this) > 0) FlightRecorder.uploadAsync(this)
    }

    override fun onPause() {
        AgentEngine.removeListener(listener)
        ui.removeCallbacks(ticker)
        super.onPause()
    }

    // ------------------------------------------------------------------ auto-îmbunătățire
    private fun setupReports() {
        val etGh = findViewById<EditText>(R.id.etGh)
        if (Settings.githubToken(this).isNotBlank()) etGh.hint = "token salvat ✓"
        findViewById<Button>(R.id.btnVaultExport).setOnClickListener {
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "application/json"
                putExtra(Intent.EXTRA_TITLE, "marix-cunostinte-" + java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(Date()) + ".json")
            }, REQ_VAULT_EXPORT)
        }
        findViewById<Button>(R.id.btnGym).setOnClickListener {
            startActivity(android.content.Intent(this, ro.aigaming.agent.ui.GymActivity::class.java))
        }
        findViewById<Button>(R.id.btnVaultImport).setOnClickListener {
            if (AgentEngine.running) { Toast.makeText(this, "Oprește AI-ul înainte să încarci memoria.", Toast.LENGTH_LONG).show(); return@setOnClickListener }
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
            }, REQ_VAULT_IMPORT)
        }
        findViewById<Button>(R.id.btnGh).setOnClickListener {
            Settings.setGithubToken(this, etGh.text.toString())
            etGh.setText("")
            etGh.hint = if (Settings.githubToken(this).isNotBlank()) "token salvat ✓" else "github_pat_…"
            FlightRecorder.uploadAsync(this) { msg -> runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() } }
        }
        findViewById<Button>(R.id.btnSend).setOnClickListener {
            Toast.makeText(this, "Trimit…", Toast.LENGTH_SHORT).show()
            FlightRecorder.uploadAsync(this) { msg -> runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() } }
        }
        findViewById<Button>(R.id.btnCopy).setOnClickListener {
            val text = buildString {
                append("AI Gaming Agent ${FlightRecorder.appVersion(this@MainActivity)} · ${AgentEngine.gameName} · ${AgentEngine.strategyShort}\n")
                append(AgentEngine.learned).append("\n\n")
                for (t in AgentEngine.thoughtsSnapshot().takeLast(60)) {
                    append(timeFmt.format(Date(t.time))).append(" [").append(t.source).append("] ").append(t.text)
                    if (t.actions.isNotBlank()) append(" → ").append(t.actions)
                    append('\n')
                }
            }
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("jurnal AI", text))
            Toast.makeText(this, "Jurnal copiat — îl poți lipi în chat.", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.btnUpdate).setOnClickListener {
            val url = "https://github.com/${Settings.githubRepo(this)}/releases/latest/download/AI-Gaming-Agent.apk"
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
    }

    // ------------------------------------------------------------------ setări

    private fun setupSpinners() {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        apps = packageManager.queryIntentActivities(launcher, 0)
            .map { App(it.loadLabel(packageManager).toString(), it.activityInfo.packageName) }
            .filter { it.pkg != packageName && !GameAccessibilityService.isSystemApp(it.pkg) }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase() }
        val gameLabels = listOf("— alege jocul —") + apps.map { it.label }
        spGame.adapter = darkAdapter(gameLabels)
        val last = Settings.lastGame(this)
        val idx = apps.indexOfFirst { it.pkg == last }
        if (idx >= 0) spGame.setSelection(idx + 1)

        spStrategy.adapter = darkAdapter(Strategies.all.map { it.title })
        val sIdx = Strategies.all.indexOfFirst { it.id == Settings.strategy(this) }
        if (sIdx >= 0) spStrategy.setSelection(sIdx)
        spStrategy.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                Settings.setStrategy(this@MainActivity, Strategies.all[pos].id)
            }

            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    private fun darkAdapter(items: List<String>) = object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, items) {
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
            (super.getView(position, convertView, parent) as TextView).apply {
                setTextColor(Color.parseColor("#E6EBF5")); setPadding(24, 0, 24, 0)
            }

        override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View =
            (super.getDropDownView(position, convertView, parent) as TextView).apply {
                setTextColor(Color.parseColor("#E6EBF5")); setPadding(32, 28, 32, 28)
            }
    }.apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

    private fun selectedGame(): App? = spGame.selectedItemPosition.let { if (it <= 0) null else apps.getOrNull(it - 1) }

    private fun startSelected() {
        val game = selectedGame()
        if (game == null) {
            Toast.makeText(this, "Alege jocul din listă (sau pornește din panoul 🎮 AI din joc).", Toast.LENGTH_LONG).show()
            return
        }
        val err = AgentEngine.start(this, game.pkg, Strategies.all[spStrategy.selectedItemPosition.coerceAtLeast(0)].id)
        if (err != null) Toast.makeText(this, err, Toast.LENGTH_LONG).show()
    }

    // ------------------------------------------------------------------ captura ecranului

    private fun requestCapture() {
        if (ScreenCaptureService.instance != null) {
            Toast.makeText(this, "Captura rulează deja.", Toast.LENGTH_SHORT).show(); return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
            return
        }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val intent = if (Build.VERSION.SDK_INT >= 34)
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()) // tot ecranul
        else mpm.createScreenCaptureIntent()
        startActivityForResult(intent, REQ_CAPTURE)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_NOTIF) requestCapture() // continuăm oricum; notificarea e doar informativă
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode == REQ_VAULT_EXPORT && resultCode == RESULT_OK && uri != null) {
            Thread {
                val ok = runCatching { contentResolver.openOutputStream(uri, "wt")!!.use { it.write(KnowledgeVault.exportAll(this).toByteArray()) } }.isSuccess
                runOnUiThread { Toast.makeText(this, if (ok) "Am salvat tot ce a învățat MARIX." else "Nu am putut salva fișierul.", Toast.LENGTH_LONG).show() }
            }.start()
            return
        }
        if (requestCode == REQ_VAULT_IMPORT && resultCode == RESULT_OK && uri != null) {
            Thread {
                val r = runCatching { KnowledgeVault.importAll(this, contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }) }
                runOnUiThread {
                    Toast.makeText(this, r.fold({ "Am încărcat memoria MARIX pentru $it jocuri." }, { "Nu am putut încărca: ${it.message}" }), Toast.LENGTH_LONG).show()
                }
            }.start()
            return
        }
        if (requestCode != REQ_CAPTURE) return
        if (resultCode == RESULT_OK && data != null) {
            ScreenCaptureService.start(this, resultCode, data)
        } else {
            Toast.makeText(this, "Fără captura ecranului AI-ul nu poate vedea jocul.", Toast.LENGTH_LONG).show()
        }
    }

    // ------------------------------------------------------------------ afișare

    @SuppressLint("SetTextI18n")
    private fun render() {
        val accOk = GameAccessibilityService.instance != null
        val capOk = ScreenCaptureService.instance != null
        tvAcc.text = (if (accOk) "✅ " else "❌ ") + "1. Serviciul de accesibilitate"
        tvCap.text = (if (capOk) "✅ " else "❌ ") + "2. Captura ecranului"
        btnAcc.visibility = if (accOk) View.GONE else View.VISIBLE
        btnCap.visibility = if (capOk) View.GONE else View.VISIBLE
        tvHelp.text = when {
            !accOk -> "Apasă „Activează”, găsește „AI Gaming Agent” (uneori la „Aplicații descărcate”) și pornește-l. " +
                "Dacă e gri/blocat: Setări → Aplicații → AI Gaming Agent → ⋮ (sus-dreapta) → „Permite setări restricționate”, apoi încearcă din nou."
            !capOk -> "Apasă „Pornește” și alege „Întregul ecran” (nu o singură aplicație), apoi „Începe”."
            else -> "Gata! Alege jocul și apasă START AI — sau deschide jocul și folosește panoul plutitor 🎮 AI."
        }

        val running = AgentEngine.running
        tvStatus.text = if (running) "● AI rulează" else if (accOk && capOk) "pregătit" else "neconfigurat"
        tvStatus.setTextColor(Color.parseColor(if (running) "#C4B5FD" else if (accOk && capOk) "#86EFAC" else "#8A96B0"))
        btnStart.isEnabled = !running
        btnStart.alpha = if (running) 0.45f else 1f
        btnStop.isEnabled = running
        btnStop.alpha = if (running) 1f else 0.45f
        btnAuto.text = if (AgentEngine.autoplay) "⟳ AUTO: ON" else "⟳ AUTO PLAY"
        btnAuto.setBackgroundResource(if (AgentEngine.autoplay) R.drawable.btn_auto_on else R.drawable.btn_secondary)

        // GAME DETECTION
        val fg = AgentEngine.foregroundPackage
        val game = AgentEngine.gamePackage
        tvDetect.text = buildString {
            append("Aplicația deschisă: ").append(fg?.let { "${AgentEngine.appLabel(this@MainActivity, it)} ($it)" } ?: "—").append('\n')
            append("Jocul AI-ului: ").append(game?.let { "${AgentEngine.gameName} ($it)" } ?: "—").append('\n')
            append("Ecran: ").append(if (AgentEngine.screenWidth > 0) "${AgentEngine.screenWidth}×${AgentEngine.screenHeight}" else "—")
        }

        // LIVE SCREEN
        AgentEngine.lastFrame?.let { if (ivScreen.tag !== it) { ivScreen.setImageBitmap(it); ivScreen.tag = it } }

        // STATISTICS
        val s = AgentEngine.stats
        val t = s.runtimeSec
        tvStats.text = "Timp        %d:%02d\nAcțiuni     %d   (%d/min)\nEficiență   %d%%\nPartide     %d   Victorii %d\nPași        %d\n%s".format(
            t / 60, t % 60, s.actions, s.actionsPerMin, s.effectivePct, s.games, s.wins, s.steps, AgentEngine.allTime)

        // GAME STRATEGY
        tvStrategy.text = if (AgentEngine.strategyTitle.isBlank()) "Pornește AI-ul ca să vezi strategia."
        else buildString {
            append(AgentEngine.strategyTitle).append('\n').append(AgentEngine.strategyDescription)
            if (AgentEngine.plan.isNotBlank()) append("\n\nPlan curent: ").append(AgentEngine.plan)
            if (AgentEngine.learned.isNotBlank()) append("\nÎnvățat: ").append(AgentEngine.learned)
            val rules = AgentEngine.rules
            if (rules.isNotEmpty()) append("\n\n🧠 MARIX — ce a învățat singur:\n• ").append(rules.joinToString("\n• "))
            val notes = AgentEngine.notes.takeLast(8)
            if (notes.isNotEmpty()) append("\n\nLecții despre joc:\n• ").append(notes.joinToString("\n• "))
        }

        // AI THINKING (cele mai noi sus)
        val sb = SpannableStringBuilder()
        for (th in AgentEngine.thoughtsSnapshot().takeLast(40).asReversed()) {
            val color = when (th.kind) {
                "error" -> "#F87171"; "warn" -> "#FBBF24"; "ok" -> "#86EFAC"; "action" -> "#A5F3FC"
                else -> "#E6EBF5"
            }
            val start = sb.length
            sb.append(timeFmt.format(Date(th.time)))
            if (th.source.isNotBlank()) sb.append(" · ").append(th.source)
            if (th.state.isNotBlank()) sb.append(" · ").append(th.state)
            sb.setSpan(ForegroundColorSpan(Color.parseColor("#8A96B0")), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.append('\n')
            val s2 = sb.length
            sb.append(th.text)
            sb.setSpan(ForegroundColorSpan(Color.parseColor(color)), s2, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (th.actions.isNotBlank()) {
                val s3 = sb.length
                sb.append("\n→ ").append(th.actions)
                sb.setSpan(ForegroundColorSpan(Color.parseColor("#67E8F9")), s3, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            sb.append("\n\n")
        }
        tvThoughts.text = if (sb.isEmpty()) "Aici apar deciziile AI-ului." else sb

        // MEMORIA MARIX
        findViewById<TextView>(R.id.tvVault).text = "Tot ce învață MARIX se salvează pe telefon și, la fiecare 3 minute și la oprire, " +
            "și în Download/MARIX/${KnowledgeVault.FILE_NAME} — rămâne acolo chiar dacă ștergi aplicația. " +
            "După reinstalare apasă „Încarcă din fișier” și MARIX își amintește tot." +
            (if (KnowledgeVault.lastAutoBackup.isNotBlank()) "\nUltima copie automată: ${KnowledgeVault.lastAutoBackup}" else "")

        // AUTO-ÎMBUNĂTĂȚIRE
        val pend = FlightRecorder.pending(this)
        tvReports.text = buildString {
            append("Versiune: ${FlightRecorder.appVersion(this@MainActivity)}\n")
            append("Rapoarte în așteptare: $pend")
            if (Settings.githubToken(this@MainActivity).isBlank()) append("\n⚠ Adaugă tokenul GitHub ca rapoartele să ajungă automat la Claude.")
            if (FlightRecorder.lastUploadStatus.isNotBlank()) append("\n").append(FlightRecorder.lastUploadStatus)
        }
    }

    companion object {
        private const val REQ_CAPTURE = 1001
        private const val REQ_NOTIF = 1002
        private const val REQ_VAULT_EXPORT = 1003
        private const val REQ_VAULT_IMPORT = 1004
    }
}
