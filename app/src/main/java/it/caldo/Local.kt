package it.caldo

import android.os.SystemClock
import java.io.Closeable
import java.io.IOException
import java.net.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.*

internal enum class OffResult { CONFIRMED, UNSEEN, UNREACHABLE }

private fun millis() = SystemClock.elapsedRealtime()

internal class Local : Closeable {
    // Respect Android routing. VPNs such as Tailscale can forbid network pinning.
    private val socket = DatagramSocket()
    private var sequence = ""
    private var observeToken = ByteArray(0)
    private var latest: Heater? = null
    private var snapshot = 0
    private var identity = ""
    val commands = Channel<Map<String,Int>>(capacity=1)
    override fun close() { commands.close(); socket.close() }

    private fun send(bytes: ByteArray, target: InetAddress = socket.inetAddress) {
        socket.send(DatagramPacket(bytes, bytes.size, target, 5683))
    }
    private fun read(until: Long): Pair<InetAddress, Wire.Reply>? {
        while (millis() < until) {
            socket.soTimeout = (until - millis()).toInt().coerceAtLeast(1)
            val packet = DatagramPacket(ByteArray(8192),8192)
            try { socket.receive(packet) } catch (_: SocketTimeoutException) { return null }
            if (!packet.address.isSiteLocalAddress || packet.port != 5683) continue
            val reply = runCatching { Wire.reply(packet.data.copyOf(packet.length)) }.getOrNull() ?: continue
            reply.ack?.let { send(it,packet.address) }
            return packet.address to reply
        }
        return null
    }

    private fun find(ip: String, expected: String, multicast: Boolean): InetAddress {
        // Prefer the last working address. Multicast is local Philips discovery only:
        // it does not cross a VPN, and a new heater is only enrolled on Wi-Fi.
        if (!multicast && expected.isEmpty()) throw IOException("Connect once on home Wi-Fi to pair Caldo with the heater.")
        val destinations = buildList {
            add(privateIp(ip))
            if (multicast && expected.isNotEmpty()) add(InetAddress.getByName("224.0.1.187"))
        }
        for (addr in destinations) repeat(2) {
            val token = Wire.nonce()
            send(Wire.request("sys/dev/info",token,multicast=addr.isMulticastAddress),addr)
            val end = millis() + 1150
            while (true) {
                val (source,r) = read(end) ?: break
                if (!r.token.contentEquals(token) || (!addr.isMulticastAddress && addr != source)) continue
                val info = runCatching { Json.parseToJsonElement(r.value).jsonObject }.getOrNull() ?: continue
                if (info["modelid"]?.jsonPrimitive?.content != "CX5120/11") continue
                val id = info["device_id"]?.jsonPrimitive?.content.orEmpty()
                if (id.isBlank() || (expected.isNotEmpty() && expected != id)) continue
                if (expected.isBlank() && addr.isMulticastAddress) continue
                identity = id
                return source
            }
        }
        throw IOException("No CX5120 reply. Check the connection and the heater’s IP address.")
    }

    private fun receive(until: Long, token: ByteArray? = null): String? {
        while (true) {
            val (_,r) = read(until) ?: return null
            if (token != null && r.token.contentEquals(token)) return r.value
            if (observeToken.isEmpty() || !r.token.contentEquals(observeToken)) continue
            val result = runCatching {
                val fields = Json.parseToJsonElement(Wire.decrypt(r.value)).jsonObject
                    .getValue("state").jsonObject.getValue("reported").jsonObject
                Heater(fields)
            }.getOrNull() ?: continue
            latest = result
            snapshot++
            if (token == null) return null
        }
    }

    private fun exchange(path: String, payload: String): String {
        val t = Wire.nonce()
        send(Wire.request("sys/dev/$path",t,payload))
        return receive(millis()+2800,t) ?: throw SocketTimeoutException()
    }

    private fun sync() {
        sequence = exchange("sync",Wire.hex(Wire.nonce()))
        require(sequence.matches(Regex("[0-9a-fA-F]{8}")))
    }

    private fun applyChanges(changes: Map<String,Int>) {
        val packet = Wire.encrypt(sequence,Wire.command(changes))
        sequence = packet.take(8)
        val ack = Json.parseToJsonElement(exchange("control",packet)).jsonObject
        if (ack["status"]?.jsonPrimitive?.content != "success")
            throw IOException("The heater declined the command. Reconnect and check its display.")
    }

    /** Sends one change and waits for the heater's own report. Returns the reported state, or null if none matched. */
    fun once(ip: String, expected: String, multicast: Boolean, changes: Map<String,Int>, wait: Long = 4500): Heater? {
        require(expected.isNotEmpty())
        socket.connect(find(ip,expected,multicast),5683)
        sync()
        observeToken = Wire.nonce()
        send(Wire.request("sys/dev/status",observeToken,observe=true))
        receive(millis()+1200)
        val before = snapshot
        applyChanges(changes)
        val until = millis()+wait
        while (millis() < until && (snapshot == before || latest?.matches(changes) != true)) receive(until)
        return latest?.takeIf { snapshot != before && it.matches(changes) }
    }

    fun turnOff(ip: String, expected: String, multicast: Boolean): OffResult =
        // An already-off heater may not push a new report, so its last report counts too.
        if (once(ip,expected,multicast,mapOf("D03102" to 0))?.on == false || latest?.on == false) OffResult.CONFIRMED
        else OffResult.UNSEEN

    suspend fun run(
        ip: String, expected: String, light: Int, multicast: Boolean,
        onFound: (String,String) -> Unit, onStatus: (Heater) -> Unit,
        onMessage: (String) -> Unit, onDone: (String) -> Unit
    ) {
        if (ip.isBlank()) throw IOException("Enter your heater IP in connection settings.")
        val addr = find(ip,expected,multicast)
        socket.connect(addr,5683)
        sync()
        onFound(addr.hostAddress!!,identity)
        observeToken = Wire.nonce()
        send(Wire.request("sys/dev/status",observeToken,observe=true))
        receive(millis()+2100)
        currentCoroutineContext().ensureActive()
        if (latest == null) {
            // 0.4.9 only sends observations after a change. Never toggle power.
            onMessage("Refreshing via the display…")
            try {
                applyChanges(mapOf("D03105" to (100-light)))
                receive(millis()+500)
            } finally {
                applyChanges(mapOf("D03105" to light))
            }
            val until = millis()+4500
            while (millis() < until && latest?.number("D03105") != light) receive(until)
        }
        if (latest == null) throw IOException("Connected, but no status arrived. Try reconnecting.")
        var nextCheck = millis()+30000
        var shown = 0
        while (currentCoroutineContext().isActive) {
            if (shown != snapshot) {
                onStatus(checkNotNull(latest))
                shown = snapshot
            }
            val changes = commands.tryReceive().getOrNull()
            if (changes != null) {
                val before = snapshot
                applyChanges(changes)
                val until = millis()+4200
                while (millis() < until && (snapshot == before || latest?.matches(changes) != true))
                    receive(until)
                onStatus(checkNotNull(latest))
                shown = snapshot
                onDone(if (snapshot != before && latest?.matches(changes) == true) ""
                    else "No matching update. Check the heater before retrying.")
            } else if (millis() >= nextCheck) {
                sync()
                nextCheck = millis()+30000
            } else receive(millis()+200)
        }
    }
}
