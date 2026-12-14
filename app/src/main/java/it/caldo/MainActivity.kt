package it.caldo

import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import org.json.JSONObject
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import java.net.SocketTimeoutException
import java.io.IOException

class MainActivity : ComponentActivity() {
    private val prefs by lazy { getSharedPreferences("device",MODE_PRIVATE) }
    private var ip by mutableStateOf("")
    private var heater by mutableStateOf<Heater?>(null)
    private var message by mutableStateOf("")
    private var busy by mutableStateOf(false)
    private var connecting by mutableStateOf(false)
    private var client: Local? = null
    private var task: Job? = null
    private var polling: Job? = null
    private var history by mutableStateOf<JSONObject?>(null)
    private var reachable by mutableStateOf(false)
    private var generation = 0
    private var via by mutableStateOf<Via?>(null)
    private var book by mutableStateOf(Sessions())
    private var exact by mutableStateOf(true)
    /** Minutes of automatic off for a start that is waiting for the heater's confirmation. */
    private var pendingAutoOff = 0
    private var pendingTarget = 0
    private val timerPrefs by lazy { getSharedPreferences("timer",MODE_PRIVATE) }
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _,_ -> book = HeatTimer.load(this) }
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        ip = prefs.getString("ip",BuildConfig.INITIAL_IP)!!
        setContent {
            Remote(ip, heater, connecting, busy, message, ::connect, ::submit, history, reachable, via,
                TimerUi(book, exact, HeatTimer.autoOff(this), ::schedule, ::editTimer, ::cancelTimer,
                    { HeatTimer.setAutoOff(this, it) }, ::offFromTimer, ::fixAlarms))
        }
    }

    override fun onResume() {
        super.onResume()
        exact = HeatTimer.exact(this)
        lifecycleScope.launch(Dispatchers.IO) { HeatTimer.step(applicationContext, "open") }
    }

    override fun onStart() {
        super.onStart()
        book = HeatTimer.load(this)
        timerPrefs.registerOnSharedPreferenceChangeListener(listener)
        polling = lifecycleScope.launch {
            while (isActive) {
                val remote = withContext(Dispatchers.IO) { snapshot() }
                reachable = remote != null
                if (remote != null) devicePrefs().edit().putInt("monitor_limit", remote.optInt("minutes")).apply()
                val data = remote ?: withContext(Dispatchers.IO) { Readings.summary(this@MainActivity) }
                if (data != null) {
                    history=data
                    data.optJSONObject("latest")?.let { row ->
                        if (heater==null) updateReading(row.optDouble("temp").toFloat(),
                            if(row.optBoolean("on")) row.optString("mode") else "Standby",row.optLong("ts"))
                    }
                }
                delay(20000)
            }
        }
        connect(ip)
    }
    override fun onStop() {
        timerPrefs.unregisterOnSharedPreferenceChangeListener(listener)
        polling?.cancel()
        reachable = false
        generation++
        task?.cancel()
        client = null
        heater = null
        super.onStop()
    }

    private fun submit(changes: Map<String,Int>, autoOff: Int = 0) {
        if (busy || heater == null) return
        if (client?.commands?.trySend(changes)?.isSuccess == true) {
            busy = true
            message = ""
            pendingAutoOff = if (changes["D03102"] == 1) autoOff else 0
            pendingTarget = changes["D0310E"] ?: heater?.target ?: 20
            if (pendingAutoOff > 0) askForNotifications()
        }
    }

    private fun askForNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun timerChange(change: (Sessions, Long) -> Sessions) {
        askForNotifications()
        lifecycleScope.launch(Dispatchers.IO) {
            val error = runCatching { HeatTimer.update(applicationContext, change) }.exceptionOrNull()
            if (error != null) withContext(Dispatchers.Main) { message = error.message ?: "Couldn’t save the timer." }
        }
    }
    private fun schedule(at: Long, minutes: Int, target: Int) = timerChange { b, now -> Plan.schedule(b, now, at, minutes, target) }
    private fun editTimer(at: Long, minutes: Int, target: Int) = timerChange { b, now -> Plan.edit(b, now, at, minutes, target) }
    private fun cancelTimer() = timerChange { b, _ -> Plan.cancel(b) }
    private fun offFromTimer() {
        if (heater?.on == true && client != null) submit(mapOf("D03102" to 0))
        else sendBroadcast(Intent(this, SessionReceiver::class.java).setAction(HeatTimer.ACTION + ".off"))
    }
    private fun fixAlarms() {
        if (Build.VERSION.SDK_INT >= 31) startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, android.net.Uri.parse("package:$packageName")))
    }

    private fun connect(address: String) {
        val n = ++generation
        val old = task
        old?.cancel()
        client = null
        heater = null
        busy = false
        connecting = true
        ip = address
        message = "Connecting to your heater…"
        fun update(block: () -> Unit) = runOnUiThread { if (n == generation) block() }
        task = lifecycleScope.launch(Dispatchers.IO) {
            old?.join()
            try {
                val path = requireRoute(address)
                update { via = path }
                Local().use { link ->
                    link.run(address,prefs.getString("id","").orEmpty(),prefs.getInt("display",100),path==Via.WIFI,
                        onFound = { found,id -> update {
                            ip = found
                            prefs.edit().putString("ip",found).putString("id",id).apply()
                            message = "Waiting for room temperature…"
                        } },
                        onStatus = { state -> update {
                            if (connecting) message = ""
                            client = link
                            heater = state
                            updateReading(state.room,if(state.on) state.mode?.label ?: "On" else "Standby",
                                System.currentTimeMillis()/1000)
                            connecting = false
                            val label = if(state.on) state.mode?.label ?: "On" else "Standby"
                            lifecycleScope.launch(Dispatchers.IO) {
                                record(state.room, state.on, label, state.target ?: 0)
                                HeatTimer.report(applicationContext, state.on)
                            }
                            state.number("D03105")?.takeIf { it==0 || it==100 }?.let {
                                prefs.edit().putInt("display",it).apply()
                            }
                        } },
                        onMessage = { update { message = it } },
                        onDone = { update {
                            busy = false
                            message = it
                            val minutes = pendingAutoOff
                            pendingAutoOff = 0
                            // The heater acknowledged the start. Its report may lag or differ, so the
                            // automatic off is armed anyway: an off for a heater already off is harmless.
                            if (minutes > 0) {
                                val target = heater?.target?.takeIf { heater?.on == true } ?: pendingTarget
                                lifecycleScope.launch(Dispatchers.IO) {
                                    HeatTimer.update(applicationContext) { b, now -> Plan.startedNow(b, now, minutes, target) }
                                }
                            }
                        } }
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update {
                    message = when {
                        busy -> "Command unconfirmed. Check the heater before retrying."
                        e is SocketTimeoutException -> "No reply. Check the connection to home and retry."
                        e is IOException -> e.message ?: "Check the connection to home."
                        else -> "Couldn’t read this device. Check the IP address."
                    }
                    heater = null
                    client = null
                    via = null
                    connecting = false
                    busy = false
                }
            }
        }
    }
}
