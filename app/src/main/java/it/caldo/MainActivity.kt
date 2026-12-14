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
    private var key by mutableStateOf("0")
    private val prefs get() = devicePrefs(key)
    private var ip by mutableStateOf("")
    private var heaters by mutableStateOf(listOf<Pair<String,String>>())
    private var fahrenheit by mutableStateOf(false)
    private var rate by mutableDoubleStateOf(0.3)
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
    private var timerPrefs: SharedPreferences? = null
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _,_ -> book = HeatTimer.load(this,key) }
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        key = Heaters.selected(this)
        ip = prefs.getString("ip",if (key=="0") BuildConfig.INITIAL_IP else "")!!
        refreshChoices()
        setContent {
            Remote(ip, heater, connecting, busy, message, ::connect, ::submit, history, reachable, via,
                TimerUi(book, exact, HeatTimer.autoOff(this), ::schedule, ::editTimer, ::cancelTimer,
                    { HeatTimer.setAutoOff(this, it) }, ::offFromTimer, ::fixAlarms),
                HomeUi(heaters, key, fahrenheit, rate, ::selectHeater, ::addHeater, ::removeHeater, ::saveSettings))
        }
    }

    override fun onResume() {
        super.onResume()
        exact = HeatTimer.exact(this)
        lifecycleScope.launch(Dispatchers.IO) { Heaters.keys(applicationContext).forEach { HeatTimer.step(applicationContext, it, "open") } }
    }

    override fun onStart() {
        super.onStart()
        watchTimer()
        startPolling()
        connect(ip)
    }

    private fun watchTimer() {
        timerPrefs?.unregisterOnSharedPreferenceChangeListener(listener)
        book = HeatTimer.load(this,key)
        timerPrefs = HeatTimer.prefs(this,key).also { it.registerOnSharedPreferenceChangeListener(listener) }
    }

    private fun refreshChoices() {
        heaters = Heaters.keys(this).map { it to Heaters.name(this,it) }
        fahrenheit = Choices.fahrenheit(this)
        rate = Choices.rate(this)
    }

    /** The home monitor watches one heater, the first one; the others use the phone's own readings. */
    private fun startPolling() {
        polling?.cancel()
        history = null
        reachable = false
        val k = key
        polling = lifecycleScope.launch {
            while (isActive) {
                val remote = if (k=="0") withContext(Dispatchers.IO) { snapshot() } else null
                reachable = remote != null
                if (remote != null) devicePrefs(k).edit().putInt("monitor_limit", remote.optInt("minutes")).apply()
                val data = remote ?: withContext(Dispatchers.IO) { Readings.summary(this@MainActivity,k) }
                if (data != null) {
                    history=data
                    data.optJSONObject("latest")?.let { row ->
                        if (heater==null) updateReading(k,row.optDouble("temp").toFloat(),
                            if(row.optBoolean("on")) row.optString("mode") else "Standby",row.optLong("ts"))
                    }
                }
                delay(20000)
            }
        }
    }

    private fun selectHeater(next: String) {
        if (next == key) return
        Heaters.select(this,next)
        key = next
        ip = prefs.getString("ip","").orEmpty()
        message = ""
        via = null
        refreshChoices()
        watchTimer()
        startPolling()
        ControlsWidget.render(this)
        connect(ip)
    }

    private fun addHeater() {
        val next = Heaters.add(this)
        selectHeater(next)
    }

    private fun removeHeater() {
        val gone = key
        generation++
        task?.cancel()
        client = null
        heater = null
        Heaters.remove(this,gone)
        key = ""
        selectHeater(Heaters.selected(this))
    }

    private fun saveSettings(name: String, f: Boolean, price: Double, address: String) {
        Heaters.rename(this,key,name)
        Choices.save(this,f,price)
        refreshChoices()
        ControlsWidget.render(this)
        if (address != ip || heater == null) connect(address)
    }
    override fun onStop() {
        timerPrefs?.unregisterOnSharedPreferenceChangeListener(listener)
        timerPrefs = null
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
            val error = runCatching { HeatTimer.update(applicationContext, key, change) }.exceptionOrNull()
            if (error != null) withContext(Dispatchers.Main) { message = error.message ?: "Couldn’t save the timer." }
        }
    }
    private fun schedule(at: Long, minutes: Int, target: Int) = timerChange { b, now -> Plan.schedule(b, now, at, minutes, target) }
    private fun editTimer(at: Long, minutes: Int, target: Int) = timerChange { b, now -> Plan.edit(b, now, at, minutes, target) }
    private fun cancelTimer() = timerChange { b, _ -> Plan.cancel(b) }
    private fun offFromTimer() {
        if (heater?.on == true && client != null) submit(mapOf("D03102" to 0))
        else sendBroadcast(Intent(this, SessionReceiver::class.java).setAction(HeatTimer.ACTION + ".off").putExtra("key", key))
    }
    private fun fixAlarms() {
        if (Build.VERSION.SDK_INT >= 31) startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, android.net.Uri.parse("package:$packageName")))
    }

    private fun connect(address: String) {
        val n = ++generation
        val k = key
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
                if (address.isBlank()) throw IOException("Enter this heater’s IP address in Settings. Pair it on home Wi-Fi.")
                val path = requireRoute(address)
                update { via = path }
                Local().use { link ->
                    link.run(address,devicePrefs(k).getString("id","").orEmpty(),devicePrefs(k).getInt("display",100),path==Via.WIFI,
                        onFound = { found,id -> update {
                            val twin = Heaters.keys(this@MainActivity).firstOrNull { it!=k && devicePrefs(it).getString("id","")==id }
                            if (twin != null) {
                                // The same heater twice would mean two timers fighting over it.
                                generation++
                                task?.cancel()
                                connecting = false
                                message = "This heater is already in Caldo as ${Heaters.name(this@MainActivity,twin).ifEmpty { "your first heater" }}."
                            } else {
                                ip = found
                                devicePrefs(k).edit().putString("ip",found).putString("id",id).apply()
                                message = "Waiting for room temperature…"
                            }
                        } },
                        onStatus = { state -> update {
                            if (connecting) message = ""
                            client = link
                            heater = state
                            updateReading(k,state.room,if(state.on) state.mode?.label ?: "On" else "Standby",
                                System.currentTimeMillis()/1000)
                            connecting = false
                            val label = if(state.on) state.mode?.label ?: "On" else "Standby"
                            lifecycleScope.launch(Dispatchers.IO) {
                                record(k, state.room, state.on, label, state.target ?: 0)
                                HeatTimer.report(applicationContext, k, state.on)
                            }
                            state.number("D03105")?.takeIf { it==0 || it==100 }?.let {
                                devicePrefs(k).edit().putInt("display",it).apply()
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
                                    HeatTimer.update(applicationContext, k) { b, now -> Plan.startedNow(b, now, minutes, target) }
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
