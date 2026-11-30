package ro.aigaming.agent.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Comenzi de dezvoltare prin ADB (folosite de Claude în timpul testelor pe laptop).
 * Protejat cu permisiunea DUMP: doar ADB/sistemul o au, nicio aplicație obișnuită nu poate trimite comenzi.
 *
 *   adb shell am broadcast -a ro.aigaming.agent.DEV -n ro.aigaming.agent/.core.DevCommandReceiver --es cmd start
 *   cmd = start | stop | autoplay_on | autoplay_off | status | strategy:<id>
 */
class DevCommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val cmd = intent.getStringExtra("cmd") ?: "status"
        val pkg = intent.getStringExtra("pkg")
        when {
            cmd == "start" -> {
                val err = if (pkg != null) AgentEngine.start(context, pkg, Settings.strategy(context))
                else { AgentEngine.startFromOverlay(context); null }
                Log.i("AIAgent", "DEV start -> ${err ?: "ok"}")
            }
            cmd == "stop" -> AgentEngine.stop()
            cmd == "capture" -> context.startActivity(
                Intent(context, ro.aigaming.agent.MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra("auto_capture", true))
            cmd == "autoplay_on" -> AgentEngine.setAutoplay(context, true)
            cmd == "direct_on" -> ro.aigaming.agent.brain.MarixStrategy.directOn = true
            cmd == "direct_off" -> ro.aigaming.agent.brain.MarixStrategy.directOn = false
            cmd == "eyes_on" -> ro.aigaming.agent.brain.MarixStrategy.debugEyes = true
            cmd == "eyes_off" -> ro.aigaming.agent.brain.MarixStrategy.debugEyes = false
            cmd == "pilot_on" -> ro.aigaming.agent.brain.MarixStrategy.neuralPilotOn = true
            cmd == "pilot_off" -> ro.aigaming.agent.brain.MarixStrategy.neuralPilotOn = false
            cmd == "autoplay_off" -> AgentEngine.setAutoplay(context, false)
            cmd.startsWith("strategy:") -> Settings.setStrategy(context, cmd.substringAfter(':'))
        }
        val s = AgentEngine.stats
        Log.i("AIAgent", "DEV status running=${AgentEngine.running} autoplay=${AgentEngine.autoplay} " +
            "game=${AgentEngine.gamePackage} strategy=${AgentEngine.strategyShort} steps=${s.steps} actions=${s.actions} " +
            "games=${s.games} wins=${s.wins} ready=${AgentEngine.readiness() ?: "ok"} learned=${AgentEngine.learned}")
        for (r in AgentEngine.rules) Log.i("AIAgent", "DEV rule $r")
        val svc = ro.aigaming.agent.control.GameAccessibilityService.instance
        Log.i("AIAgent", "DEV fg=${ro.aigaming.agent.control.GameAccessibilityService.currentPackage} " +
            "raw=${ro.aigaming.agent.control.GameAccessibilityService.currentPackageRaw} windows=${svc?.windowsDebug()}")
    }
}
