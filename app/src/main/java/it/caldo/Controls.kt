package it.caldo

import android.app.*
import android.appwidget.*
import android.content.*
import android.content.pm.PackageManager
import android.net.*
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.RemoteViews
import android.widget.Toast
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*
import kotlin.concurrent.thread
import org.json.JSONObject

internal fun clock(seconds: Long) = SimpleDateFormat("HH:mm",Locale.getDefault()).format(Date(seconds*1000))

internal fun Context.snapshot(): JSONObject? {
    val host = BuildConfig.RELAY
    val cm = getSystemService(ConnectivityManager::class.java)
    if (!host.startsWith("100.") || host.split('.')[1].toIntOrNull() !in 64..127 ||
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) != true) return null
    return runCatching {
        val link = URL("http://$host:18741/v1/status").openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
        try {
            link.instanceFollowRedirects=false
            link.connectTimeout=2400
            link.readTimeout=2400
            link.useCaches=false
            require(link.responseCode==200 && link.contentLength in 1..65536)
            val json = JSONObject(link.inputStream.bufferedReader().use { it.readText() })
            require(json.has("now") && json.has("history") && json.has("today"))
            json
        } finally { link.disconnect() }
    }.getOrNull()
}

internal fun Context.updateReading(key: String, temp: Float?, mode: String, seconds: Long) {
    val p = devicePrefs(key)
    if (temp==null || seconds < p.getLong("sample",0L)) return
    p.edit().putFloat("room_c",temp).putString("mode",mode).putLong("sample",seconds).apply()
    ControlsWidget.render(this)
}

private fun Context.launchRemote(): PendingIntent = PendingIntent.getActivity(this,8,
    Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

class OffReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!isOrderedBroadcast || intent.action!="it.caldo.OFF" || Build.VERSION.SDK_INT < 34 || BuildConfig.TRUSTED_SIGNER.length!=64) return
        val uid = sentFromUid
        val cert = BuildConfig.TRUSTED_SIGNER.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        if (uid<0 || !context.packageManager.hasSigningCertificate(uid,cert,PackageManager.CERT_INPUT_SHA256)) return
        off(context.applicationContext,goAsync(),true)
    }

    companion object {
        /** Result codes for the ordered broadcast. 1 = command accepted but the heater's report wasn't seen. */
        const val ACCEPTED_UNSEEN = 1
        /** Turns off every paired heater at once. The worst outcome is the one reported. */
        internal fun off(ctx:Context,pending:PendingResult,ordered:Boolean=false) {
            thread {
                try {
                    val keys = Heaters.keys(ctx).filter { ctx.devicePrefs(it).getString("id","").orEmpty().isNotEmpty() }
                    val results = arrayOfNulls<OffResult>(keys.size)
                    keys.mapIndexed { i,key -> thread { results[i] = ctx.sendOff(key) } }.forEach { it.join() }
                    keys.forEachIndexed { i,key ->
                        val r = results[i] ?: OffResult.UNREACHABLE
                        if (r != OffResult.UNREACHABLE) {
                            ctx.devicePrefs(key).edit().putString("mode",if(r==OffResult.CONFIRMED) "Standby" else "Off requested").apply()
                            HeatTimer.heaterOff(ctx,key)
                        }
                    }
                    val result = results.map { it ?: OffResult.UNREACHABLE }.maxOrNull() ?: OffResult.UNREACHABLE
                    if (ordered) {
                        pending.resultCode = when(result) {
                            OffResult.CONFIRMED -> Activity.RESULT_OK
                            OffResult.UNSEEN -> ACCEPTED_UNSEEN
                            OffResult.UNREACHABLE -> Activity.RESULT_CANCELED
                        }
                        pending.setResultData(keys.firstNotNullOfOrNull { ctx.routeTo(ctx.devicePrefs(it).getString("ip","").orEmpty())?.label } ?: "none")
                    }
                    ControlsWidget.render(ctx)
                    if (result != OffResult.CONFIRMED) ctx.mainExecutor.execute {
                        Toast.makeText(ctx,if(result==OffResult.UNSEEN) "Off sent but not confirmed. Check the heater." else "Heater unreachable. Check it.",Toast.LENGTH_LONG).show()
                    }
                } finally { pending.finish() }
            }
        }
    }
}

class ControlsWidget : AppWidgetProvider() {
    override fun onReceive(context: Context,intent: Intent) {
        if (intent.action=="it.caldo.WIDGET_OFF") {
            OffReceiver.off(context.applicationContext,goAsync())
        } else super.onReceive(context,intent)
    }
    override fun onUpdate(ctx:Context, manager:AppWidgetManager, ids:IntArray) {
        render(ctx)
        val pending=goAsync()
        thread {
            try {
                val row=ctx.snapshot()?.optJSONObject("latest") ?: return@thread
                ctx.updateReading("0",row.getDouble("temp").toFloat(),if(row.getBoolean("on")) row.getString("mode") else "Standby",row.getLong("ts"))
            } finally { pending.finish() }
        }
    }
    companion object {
        fun render(ctx: Context) {
            val key = Heaters.selected(ctx)
            val p = ctx.devicePrefs(key)
            val seconds=p.getLong("sample",0)
            val room = if (p.contains("room_c")) degrees(p.getFloat("room_c",0f),Choices.fahrenheit(ctx)) else "–"
            val views=RemoteViews(ctx.packageName,R.layout.widget).apply {
                setTextViewText(R.id.temperature,Heaters.name(ctx,key).ifEmpty { "Caldo" }+"   "+room)
                val run=HeatTimer.load(ctx,key).current
                val timer=when(run?.state) {
                    Session.State.RUNNING, Session.State.ENDING -> " · off "+clock(run.endAt/1000)
                    Session.State.SCHEDULED, Session.State.PROMPTED -> " · timer "+clock(run.startAt/1000)
                    else -> ""
                }
                if(seconds>0) setTextViewText(R.id.status,p.getString("mode","")+" · "+clock(seconds)+timer)
                setOnClickPendingIntent(R.id.open,ctx.launchRemote())
                setOnClickPendingIntent(R.id.off,PendingIntent.getBroadcast(ctx,9,
                    Intent(ctx,ControlsWidget::class.java).setAction("it.caldo.WIDGET_OFF"),PendingIntent.FLAG_IMMUTABLE))
            }
            AppWidgetManager.getInstance(ctx).updateAppWidget(ComponentName(ctx,ControlsWidget::class.java),views)
        }
    }
}

class ControlsTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        val key=Heaters.selected(this)
        val p=devicePrefs(key)
        val at=p.getLong("sample",0)
        qsTile?.apply {
            label=Heaters.name(this@ControlsTile,key).ifEmpty { "Caldo" }
            val run=HeatTimer.load(this@ControlsTile,key).current?.takeIf { it.state==Session.State.RUNNING }
            subtitle=if (run!=null) "Off at "+clock(run.endAt/1000)
                else if (at>0 && p.contains("room_c")) degrees(p.getFloat("room_c",0f),Choices.fahrenheit(this@ControlsTile))+" · "+clock(at) else "Open controls"
            state=Tile.STATE_INACTIVE
            updateTile()
        }
    }

    @Suppress("DEPRECATION")
    override fun onClick() {
        super.onClick()
        if (Build.VERSION.SDK_INT>=34) startActivityAndCollapse(launchRemote())
        else startActivityAndCollapse(Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
