package it.caldo

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.BackHandler
import org.json.JSONObject
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import kotlin.math.*

internal val Ink = Color(0xff131415)
internal val Panel = Color(0xff202123)
internal val Orange = Color(0xffff935c)
internal val Dim = Color(0xffadaeb2)
internal val Paper = Color(0xfff8f6f1)
internal val Green = Color(0xffaff0bc)
private val scheme = darkColorScheme(primary=Orange, onPrimary=Ink, background=Ink, surface=Panel,
    onSurface=Paper, onBackground=Paper, surfaceContainerHigh=Panel)
internal val shape = RoundedCornerShape(24.dp)

/** Shows temperatures in °F when true. */
internal val LocalF = staticCompositionLocalOf { false }

internal class HomeUi(val heaters: List<Pair<String,String>>, val selected: String, val f: Boolean, val rate: Double,
    val select: (String)->Unit, val add: ()->Unit, val remove: ()->Unit, val save: (String,Boolean,Double,String)->Unit) {
    val name get() = heaters.firstOrNull { it.first==selected }?.second.orEmpty()
}

@Composable internal fun Glyph(kind: String, tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(24.dp)) {
        scale(size.width/24f, pivot=Offset.Zero) {
            fun line(x:Float,y:Float,u:Float,v:Float) =
                drawLine(tint,Offset(x,y),Offset(u,v),1.85f,StrokeCap.Round)
            val stroke=Stroke(1.8f,cap=StrokeCap.Round,join=StrokeJoin.Round)
            when(kind) {
                "power" -> {
                    drawArc(tint,-52f,284f,false,Offset(3f,4f),Size(18f,18f),style=stroke)
                    line(12f,2f,12f,12f)
                }
                "Auto" -> {
                    drawCircle(tint,9.5f,Offset(12f,12f),style=stroke)
                    line(8f,16f,12f,7.5f); line(12f,7.5f,16f,16f); line(10f,13f,14f,13f)
                }
                "Low","High" -> for (x in if (kind=="Low") listOf(9f,15f) else listOf(5f,12f,19f)) {
                    drawPath(Path().apply {
                        moveTo(x,20f)
                        cubicTo(x-6f,13f,x+6f,11f,x,4f)
                    },tint,style=stroke)
                }
                "Fan" -> {
                    drawCircle(tint,2f,Offset(12f,12f))
                    repeat(4) { rotate(90f*it,Offset(12f,12f)) {
                        drawPath(Path().apply {
                            moveTo(11f,9f); cubicTo(4f,3f,14f,-1f,14f,4f); lineTo(13f,9f)
                        },tint,style=stroke)
                    } }
                }
                "Swing" -> {
                    drawArc(tint,30f,120f,false,Offset(1f,4f),Size(22f,14f),style=stroke)
                    line(3f,10f,12f,5f); line(12f,5f,21f,10f)
                    line(2f,15f,2f,10f); line(22f,15f,22f,10f)
                }
                "Timer" -> {
                    drawCircle(tint,8.5f,Offset(12f,13f),style=stroke)
                    line(10f,1.5f,14f,1.5f); line(12f,8f,12f,13f); line(12f,13f,15f,15f)
                }
                "Display" -> {
                    drawCircle(tint,4f,Offset(12f,12f),style=stroke)
                    repeat(8) { rotate(45f*it,Offset(12f,12f)) { line(12f,2f,12f,4f) } }
                }
                "Sound" -> {
                    drawPath(Path().apply {
                        moveTo(3f,9f); lineTo(7f,9f); lineTo(12f,5f); lineTo(12f,19f)
                        lineTo(7f,15f); lineTo(3f,15f); close()
                    },tint,style=stroke)
                    for (r in listOf(5f,9f)) drawArc(tint,-45f,90f,false,
                        Offset(12f-r,12f-r),Size(r*2,r*2),style=stroke)
                }
                "wifi" -> {
                    for (r in listOf(8f,14f)) drawArc(tint,-135f,90f,false,
                        Offset(12f-r,19f-r),Size(r*2,r*2),style=stroke)
                    drawCircle(tint,1.8f,Offset(12f,18f))
                }
            }
        }
    }
}

@Composable private fun Dial(heater: Heater?, mode: Mode, target: Int, enabled: Boolean, change:(Int)->Unit) {
    val room = heater?.room
    val accent = if (mode == Mode.FAN) Color(0xff97d8fa) else Orange
    Box(Modifier.fillMaxWidth().height(298.dp),contentAlignment=Alignment.Center) {
        Canvas(Modifier.size(295.dp)) {
            val r = size.minDimension/2
            val progress = ((room ?: 0f)/37f).coerceIn(0f,1f)
            drawCircle(Brush.radialGradient(listOf(accent.copy(.105f),Color.Transparent)),radius=r)
            fun point(angle: Float, radius: Float): Offset {
                val theta = angle * PI / 180.0
                return center + Offset(cos(theta).toFloat(),sin(theta).toFloat())*radius
            }
            repeat(81) { i ->
                val angle=135f+i*270f/80
                val color=if (room!=null && i<=progress*80f) accent else Color(0xff414245)
                drawLine(color,point(angle,r*.975f),point(angle,r*(if(i%5==0) .85f else .91f)),
                    2.2.dp.toPx(),StrokeCap.Round)
            }
            if (mode==Mode.AUTO && heater!=null) {
                val at = point(135f+270f*target/37f,r*.945f)
                drawCircle(Ink,8.dp.toPx(),at)
                drawCircle(Paper,5.dp.toPx(),at)
            }
        }
        Column(horizontalAlignment=Alignment.CenterHorizontally) {
            Spacer(Modifier.height(6.dp))
            Text("ROOM",color=Dim,fontSize=12.sp,letterSpacing=2.sp,fontWeight=FontWeight.Bold)
            val value = room?.let { degrees(it,LocalF.current) } ?: "–"
            Text(value,fontSize=if(value.length>3) 60.sp else 82.sp,
                fontWeight=FontWeight.Light,letterSpacing=(-3).sp,lineHeight=90.sp)
            Text(when(heater?.on) { true -> heater.mode?.label ?: "On"; false -> "Standby"; null -> "No reading" },
                color=if(heater?.on==true) accent else Dim,fontSize=16.sp)
        }
        if (mode==Mode.AUTO && heater!=null) {
            Row(Modifier.align(Alignment.BottomCenter).padding(bottom=4.dp).width(232.dp),
                horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                Step("−",enabled && target>1) {change(target-1)}
                Column(horizontalAlignment=Alignment.CenterHorizontally) {
                    Text("Target",color=Dim,fontSize=13.sp)
                    Text(targetText(target,LocalF.current),fontSize=24.sp,fontWeight=FontWeight.SemiBold)
                }
                Step("+",enabled && target<37) {change(target+1)}
            }
        }
    }
}

@Composable internal fun Step(text:String,enabled:Boolean,container:Color=Panel,onClick:()->Unit) {
    FilledTonalButton(onClick,Modifier.size(52.dp),enabled,shape=CircleShape,
        colors=ButtonDefaults.filledTonalButtonColors(containerColor=container,contentColor=Paper),
        contentPadding=PaddingValues(0.dp)) {Text(text,fontSize=26.sp)}
}

@Composable internal fun Remote(ip:String, heater:Heater?, connecting:Boolean, busy:Boolean,
    message:String, connect:(String)->Unit, submit:(Map<String,Int>,Int)->Unit, history:JSONObject?, reachable:Boolean,
    via:Via?, timers:TimerUi, home:HomeUi) {
    var planning by remember { mutableStateOf<Session?>(null) }
    var creating by remember { mutableStateOf(false) }
    var insights by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    val ctx=LocalContext.current
    var network by remember { mutableStateOf(false) }
    var confirm by remember(heater?.on) { mutableStateOf(false) }
    var timer by remember(heater?.on) { mutableStateOf(false) }
    var preset by remember { mutableStateOf(Mode.AUTO) }
    var desired by remember { mutableIntStateOf(20) }
    val on = heater?.on == true
    val mode = if (on) heater?.mode ?: Mode.AUTO else preset
    val target = if (on && heater?.mode==Mode.AUTO) heater.target ?: desired else desired
    val enabled = heater != null && !busy
    val error = heater?.number("D03240") ?: 0
    MaterialTheme(colorScheme=scheme) { CompositionLocalProvider(LocalF provides home.f) {
        Surface(Modifier.fillMaxSize(),color=Ink,contentColor=Paper) {
            if (insights) {
                BackHandler { insights=false }
                History(history,reachable,home.rate) { insights=false }
                return@Surface
            }
            Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal=22.dp,vertical=16.dp),
                horizontalAlignment=Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Image(painterResource(R.drawable.ic_caldo),null,Modifier.size(46.dp).clip(CircleShape))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.clickable(enabled=home.heaters.size>1) { picking=true }) {
                        Text("Caldo",fontSize=25.sp,fontWeight=FontWeight.SemiBold,letterSpacing=(-.7).sp)
                        Text(if(home.heaters.size>1) home.name+"  ›" else home.name.ifEmpty { "Philips CX5120" },
                            fontSize=13.sp,color=if(home.heaters.size>1) Orange else Dim,maxLines=1)
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick={insights=true}) { Text("History") }
                    TextButton(onClick={network=true}) {
                        val color=if(heater!=null) Green else Dim
                        Glyph("wifi",color)
                        Spacer(Modifier.width(6.dp))
                        Text(if(heater!=null) via?.label ?: "Local" else if(connecting) "Linking" else "Offline",color=color)
                    }
                }
                Spacer(Modifier.height(20.dp))
                Dial(heater,mode,target,enabled) { value ->
                    desired=value
                    if(on) submit(mapOf("D0310E" to value),0)
                }
                if (heater==null) {
                    if(history!=null && !connecting) {
                        HistorySummary(history,reachable)
                        TextButton({insights=true}) { Text("View history") }
                    }
                    if(connecting) LinearProgressIndicator(Modifier.fillMaxWidth().padding(20.dp))
                    Text(message,Modifier.padding(14.dp),textAlign=TextAlign.Center,color=Dim)
                    if(!connecting) {
                        Button({connect(ip)},Modifier.fillMaxWidth().height(56.dp),enabled=ip.isNotBlank()) { Text("Reconnect") }
                        TextButton({network=true}) { Text(if(ip.isBlank()) "Set up this heater" else "Connection settings") }
                    }
                    if (timers.book.current!=null) {
                        Spacer(Modifier.height(12.dp))
                        Column(Modifier.fillMaxWidth().clip(shape).background(Panel)) { TimerRow(timers) { planning=it } }
                    }
                    return@Column
                }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    Mode.entries.forEach { option ->
                        val selected=option==mode
                        val color=if(selected) Orange else Dim
                        val style=RoundedCornerShape(19.dp)
                        Column(Modifier.weight(1f).clip(style)
                            .background(if(selected) Color(0xff38281f) else Panel)
                            .then(if(selected) Modifier.border(1.dp,Orange.copy(.7f),style) else Modifier)
                            .clickable(enabled=enabled && !selected && error==0){
                                preset = option
                                if(on) submit(option.values + (if(option==Mode.AUTO) mapOf("D0310E" to desired) else emptyMap()),0)
                            }.padding(vertical=14.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                            Glyph(option.label,color)
                            Spacer(Modifier.height(7.dp))
                            Text(option.label,color=color,fontSize=14.sp,fontWeight=FontWeight.Medium)
                        }
                    }
                }
                Spacer(Modifier.height(18.dp))
                Button(onClick={if(on) submit(mapOf("D03102" to 0),0) else confirm=true},
                    enabled=enabled && (on || error==0),modifier=Modifier.fillMaxWidth().height(60.dp),
                    colors=ButtonDefaults.buttonColors(containerColor=if(on) Paper else Orange)) {
                    if (busy) CircularProgressIndicator(Modifier.size(20.dp),strokeWidth=2.dp)
                    else Glyph("power",Ink)
                    Spacer(Modifier.width(12.dp))
                    Text(if (busy) "Updating…" else if (on) "Turn off" else "Start · ${mode.label}",
                        fontSize=18.sp,fontWeight=FontWeight.SemiBold)
                }
                if(error!=0 || message.isNotEmpty())
                    Text(if (error!=0) "Heater error $error. Check the display." else message,
                        Modifier.padding(top=10.dp),color=Orange,textAlign=TextAlign.Center)
                Spacer(Modifier.height(20.dp))
                Column(Modifier.fillMaxWidth().clip(shape).background(Panel)) {
                    TimerRow(timers,{creating=true}) { planning=it }
                    HorizontalDivider(Modifier.padding(horizontal=20.dp),color=Color(0xff303135))
                    val code=heater.number("D03110") ?: 0
                    Row(Modifier.fillMaxWidth().clickable(enabled=enabled && on) {timer=true}.padding(horizontal=20.dp).height(55.dp),
                        verticalAlignment=Alignment.CenterVertically) {
                        Glyph("Timer",Dim)
                        Text("Sleep timer",Modifier.padding(start=16.dp).weight(1f))
                        Text(when { !on -> "When running"; code==0 -> "Off  ›"; code==1 -> "30 min  ›"; else -> "${code-1} h  ›" },color=Dim)
                    }
                    for ((name,key,v) in listOf(Triple("Swing","D0320F",17222),Triple("Display","D03105",100),Triple("Sound","D03130",100))) {
                        val current=heater.number(key) ?: continue
                        HorizontalDivider(Modifier.padding(horizontal=20.dp),color=Color(0xff303135))
                        Row(Modifier.fillMaxWidth().padding(horizontal=20.dp).height(55.dp),verticalAlignment=Alignment.CenterVertically) {
                            Glyph(name,Dim)
                            Text(name,Modifier.padding(start=16.dp).weight(1f))
                            Switch(checked=current>0,onCheckedChange={submit(mapOf(key to if(it) v else 0),0)},
                                enabled=enabled && (on || name!="Swing"))
                        }
                    }
                }
            }
        }
        if (confirm && !on && enabled) {
            var off by remember { mutableIntStateOf(timers.autoOff) }
            AlertDialog(
            onDismissRequest={confirm=false},title={Text(if(mode==Mode.FAN) "Start the fan?" else "Start heating?")},
            text={Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Text(when(mode) {
                    Mode.AUTO -> "Auto will maintain a target of ${targetText(target,home.f)}."
                    Mode.LOW -> "Start in low heat mode."
                    Mode.HIGH -> "Start in high heat mode."
                    Mode.FAN -> "Run the fan without heating."
                })
                MinutesStepper("Turn off after",off,allowNone=true) { off=it }
                MonitorLimit(off)
            }},
            dismissButton={TextButton({confirm=false}) {Text("Cancel")}},
            confirmButton={Button({
                confirm=false
                timers.setAutoOff(off)
                submit(mode.values + mapOf("D03102" to 1) + (if(mode==Mode.AUTO) mapOf("D0310E" to target) else emptyMap()),off)
            }) {Text("Start")}})
        }
        if (creating || planning!=null) PlanDialog(planning,heater,enabled && !on,timers,
            startNow={ minutes,t -> submit(Mode.AUTO.values + mapOf("D03102" to 1,"D0310E" to t),minutes) },
            close={ creating=false; planning=null })
        if(timer && on) {
            var hours by remember { mutableIntStateOf(((heater?.number("D03110") ?: 0)-1).coerceIn(0,12)) }
            AlertDialog(onDismissRequest={timer=false},title={Text("Sleep timer")},text={
                Column {
                    Text(if(hours==0) "No timer" else "Turn off in $hours h",fontSize=22.sp)
                    Slider(hours.toFloat(),{hours=it.roundToInt()},valueRange=0f..12f,steps=11)
                }
            },dismissButton={TextButton({timer=false}){Text("Cancel")}},confirmButton={Button({
                timer=false
                submit(mapOf("D03110" to if(hours==0) 0 else hours+1),0)
            }){Text("Apply")}})
        }
        if(picking) AlertDialog(onDismissRequest={picking=false},title={Text("Heaters")},text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                home.heaters.forEach { (k,name) ->
                    Tile(name,k==home.selected,Modifier.fillMaxWidth()) { picking=false; home.select(k) }
                }
            }
        },confirmButton={TextButton({picking=false}) {Text("Close")}})
        if(network) {
            var entry by remember { mutableStateOf(ip) }
            var name by remember { mutableStateOf(home.name) }
            var fahrenheit by remember { mutableStateOf(home.f) }
            var rate by remember { mutableStateOf(price(home.rate).filter { it.isDigit() || it==',' || it=='.' }) }
            var removing by remember { mutableStateOf(false) }
            val cost=parsePrice(rate)
            AlertDialog(onDismissRequest={network=false},title={Text("Settings")},text={
                Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(14.dp)) {
                    OutlinedTextField(name,{name=it.take(24)},singleLine=true,label={Text("Heater name")},
                        placeholder={Text("Living room")})
                    OutlinedTextField(entry,{entry=it.trim()},singleLine=true,label={Text("Heater IP address")},
                        keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal))
                    Text("Use home Wi-Fi, or a VPN to your home network. Reconnecting may briefly flash the heater display and beep.",color=Dim,fontSize=13.sp)
                    if(heater!=null) Text("CX5120/11   ·   ${heater.number("rssi")} dBm\nFirmware ${heater.fields["D01S12"]?.toString()?.trim('"')}",color=Dim,fontSize=13.sp)
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        Tile("°C",!fahrenheit,Modifier.weight(1f)) { fahrenheit=false }
                        Tile("°F",fahrenheit,Modifier.weight(1f)) { fahrenheit=true }
                    }
                    OutlinedTextField(rate,{rate=it.take(8)},singleLine=true,label={Text("Price per kWh")},
                        supportingText={Text(if(cost==null) "Enter the price on your bill, e.g. 0.25" else "From your bill, taxes included")},
                        isError=cost==null,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal))
                    TextButton({network=false;home.add()}) { Text("Add another heater") }
                    if(home.heaters.size>1) {
                        if(!removing) TextButton({removing=true}) { Text("Remove this heater") }
                        else TextButton({network=false;home.remove()}) { Text("Tap again to remove ${home.name}",color=Orange) }
                    }
                    val wm=AppWidgetManager.getInstance(ctx)
                    if(wm.isRequestPinAppWidgetSupported) TextButton({
                        wm.requestPinAppWidget(ComponentName(ctx,ControlsWidget::class.java),null,null)
                    }) { Text("Add Home screen widget") }
                    if (android.os.Build.VERSION.SDK_INT >= 33) TextButton({
                        ctx.getSystemService(android.app.StatusBarManager::class.java)?.requestAddTileService(
                            ComponentName(ctx,ControlsTile::class.java),"Caldo",
                            android.graphics.drawable.Icon.createWithResource(ctx,R.drawable.ic_heat),ctx.mainExecutor) {}
                    }) { Text("Add Quick Settings tile") }
                    Text("Caldo ${BuildConfig.VERSION_NAME}   ·   Based on aioairctrl",fontSize=12.sp,color=Dim)
                }
            },dismissButton={TextButton({network=false}) {Text("Close")}},
            confirmButton={Button({network=false;home.save(name,fahrenheit,cost!!,entry)},
                enabled=cost!=null && !busy && !connecting && runCatching { privateIp(entry) }.isSuccess){Text("Save")}})
        }
    } }
}

@Composable private fun HistorySummary(data:JSONObject,connected:Boolean) {
    val f=LocalF.current
    val now=System.currentTimeMillis()/1000
    val current=connected && data.optLong("health")>now-100
    val s=data.optJSONObject("latest")
    Column(Modifier.fillMaxWidth().clip(shape).background(Panel).padding(20.dp)) {
        val local=data.optBoolean("local")
        Text(when { local -> "This phone  ·  Last reading it saw"; current -> "Home monitor  ·  Last reading"; else -> "Saved reading  ·  Monitor offline" },
            color=if(current || local) Green else Dim,fontSize=14.sp)
        if(s!=null) {
            Spacer(Modifier.height(8.dp))
            Text(degrees(s.optDouble("temp").toFloat(),f)+"  ·  "+
                (if(s.optBoolean("on")) s.optString("mode") else "Standby"),fontSize=30.sp)
            Text("Heater report at "+clock(s.optLong("ts"))+"   ·   "+
                ((now-s.optLong("ts")).coerceAtLeast(0)/60)+" min ago",color=Dim)
        } else Text("Waiting for the first report…")
    }
}

@Composable private fun History(data:JSONObject?,connected:Boolean,rate:Double,close:()->Unit) {
    val f=LocalF.current
    Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(22.dp),
        verticalArrangement=Arrangement.spacedBy(18.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text("History",Modifier.weight(1f),fontSize=28.sp,fontWeight=FontWeight.SemiBold)
            TextButton(close){ Text("Back to Caldo") }
        }
        if(data==null) {
            Text("No readings yet.",color=Dim)
            return@Column
        }
        val local=data.optBoolean("local")
        HistorySummary(data,connected)
        val chart=data.optJSONArray("history")
        val points=List(chart?.length() ?: 0) { i ->
            val row=chart!!.getJSONArray(i)
            row.getLong(0) to row.getDouble(1).toFloat()
        }
        if(points.isNotEmpty()) {
            val lo=points.minOf { it.second }
            val hi=points.maxOf { it.second }
            val start=points.first().first
            val span=max(300L,points.last().first-start)
            Column(Modifier.fillMaxWidth().clip(shape).background(Panel).padding(20.dp),
                verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("Room temperature   ·   Last 24 h", fontWeight=FontWeight.Medium)
                Text("Low ${degrees(lo,f)}    High ${degrees(hi,f)}",color=Dim,fontSize=14.sp)
                Canvas(Modifier.fillMaxWidth().height(122.dp).padding(5.dp)) {
                    for(i in 0..4) drawLine(Color(0xff393a3c),Offset(0f,size.height*i/4),Offset(size.width,size.height*i/4),1.dp.toPx())
                    val positions=points.map { (t,v) ->
                        Offset(size.width*(t-start).toFloat()/span,size.height*(hi+0.5f-v)/(hi-lo+1))
                    }
                    positions.forEachIndexed { i,pos ->
                        if(i>0 && points[i].first-points[i-1].first < 650)
                            drawLine(Orange,positions[i-1],pos,2.5.dp.toPx(),StrokeCap.Round)
                        drawCircle(Orange,if(i==positions.lastIndex) 4.dp.toPx() else 2.dp.toPx(),pos)
                    }
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    Text(clock(start),color=Dim)
                    Text(if(points.size==1) "Collecting samples…" else clock(points.last().first),color=Dim)
                }
            }
        }
        val energy=data.optDouble("today")
        Column(Modifier.fillMaxWidth().clip(shape).background(Panel).padding(20.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("Estimated today",color=Dim)
            Text("%.2f kWh    %s".format(energy,money(energy*rate)),fontSize=26.sp,color=Orange)
            Text(if(local) "Time seen on, at rated power and ${price(rate)}/kWh. Change the price in Settings."
                else "Based on mode and target at ${price(rate)}/kWh. Actual power and thermostat cycles can vary.",color=Dim,fontSize=14.sp)
        }
        if(local) {
            Text("Readings this phone saw while Caldo was open.",color=Dim,fontSize=14.sp)
            return@Column
        }
        Text("Home automations",fontSize=22.sp,fontWeight=FontWeight.Medium)
        Column(Modifier.fillMaxWidth().clip(shape).background(Panel).padding(20.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
            for ((label,key,unit) in listOf(Triple("Runtime limit","minutes"," min"),Triple("Phone away","away"," min"),Triple("Temperature drop","drop","° in 5 min"))) {
                val v=data.optDouble(key)
                Row {
                    Text(label,Modifier.weight(1f))
                    Text(if(v==0.0) "Off" else v.toString().removeSuffix(".0")+unit,color=Orange)
                }
            }
            Row {
                Text("Silent hours",Modifier.weight(1f))
                Text("%02d:00 – %02d:00".format(data.optInt("night_start"),data.optInt("night_end")),color=Orange)
            }
            data.optJSONArray("event")?.let { Text("Last stop · "+clock(it.getLong(0))+" · "+it.getString(1),color=Dim) }
        }
        Text("The home monitor applies these rules while it runs. A lost phone connection can trigger shutoff. Heat stays off until you start it again.",color=Dim,fontSize=14.sp)
    }
}
