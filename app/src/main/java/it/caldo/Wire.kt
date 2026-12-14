package it.caldo

import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

// Native port of kongo09/aioairctrl cc28046, MIT. See assets/aioairctrl-LICENSE.txt.
internal object Wire {
    private val random = SecureRandom()
    fun nonce() = ByteArray(4).also(random::nextBytes)
    private const val HEX = "0123456789ABCDEF"
    fun hex(bytes: ByteArray) = buildString {
        for (byte in bytes) {
            append(HEX[(byte.toInt() ushr 4) and 15])
            append(HEX[byte.toInt() and 15])
        }
    }
    private fun digest(alg: String, data: String) =
        hex(MessageDigest.getInstance(alg).digest(data.toByteArray()))
    private fun cipher(counter: String, mode: Int): Cipher {
        val key = digest("MD5", "JiangPan$counter")
        return Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
            init(mode, SecretKeySpec(key.take(16).toByteArray(), "AES"),
                IvParameterSpec(key.takeLast(16).toByteArray()))
        }
    }
    fun encrypt(previous: String, value: String): String {
        require(previous.matches(Regex("[0-9A-Fa-f]{8}")))
        val next = ((previous.toLong(16) + 1) and 0xffffffffL).toString(16).uppercase().padStart(8, '0')
        val body = next + hex(cipher(next, Cipher.ENCRYPT_MODE).doFinal(value.toByteArray()))
        return body + digest("SHA-256", body)
    }
    fun decrypt(packet: String): String {
        require(packet.length >= 104 && (packet.length - 72) % 32 == 0)
        val body = packet.dropLast(64)
        require(digest("SHA-256", body) == packet.takeLast(64))
        val data = ByteArray((body.length - 8) / 2) { i -> body.substring(8+2*i,10+2*i).toInt(16).toByte() }
        return cipher(body.take(8), Cipher.DECRYPT_MODE).doFinal(data).decodeToString()
    }
    fun command(changes: Map<String, Int>) = buildJsonObject {
        putJsonObject("state") {
            putJsonObject("desired") {
                put("CommandType", "app")
                put("DeviceId", "")
                put("EnduserId", "")
                changes.forEach { (k,v) -> put(k,v) }
            }
        }
    }.toString()

    // CoAP requests, Observe (6) and Uri-Path (11).
    fun request(path: String, token: ByteArray, payload: String? = null, observe: Boolean = false, multicast: Boolean = false): ByteArray {
        require(token.size == 4)
        return ByteArrayOutputStream().apply {
            write(if (multicast) 0x54 else 0x44)
            write(if (payload == null) 1 else 2)
            write(nonce(), 0, 2)
            write(token)
            if (observe) write(0x60)
            var delta = if (observe) 5 else 11
            for (part in path.trim('/').split('/')) {
                val bytes = part.toByteArray()
                require(bytes.size in 1..12)
                write((delta shl 4) or bytes.size)
                write(bytes)
                delta = 0
            }
            if (payload != null) {
                write(255)
                write(payload.toByteArray())
            }
        }.toByteArray()
    }

    data class Reply(val token: ByteArray, val value: String, val ack: ByteArray?)
    fun reply(bytes: ByteArray): Reply {
        var i = 0
        fun next(): Int = bytes[i++].toInt() and 255
        fun length(n: Int) = when(n) {
            in 0..12 -> n
            13 -> 13 + next()
            14 -> 269 + 256 * next() + next()
            else -> error("Invalid CoAP option")
        }
        val header = next()
        require(header ushr 6 == 1 && (header and 15) <= 8 && next() in 64..95)
        i += 2
        val ack = if (header and 48 == 0) byteArrayOf(0x60, 0, bytes[2], bytes[3]) else null
        val token = bytes.copyOfRange(i,i+(header and 15))
        i += token.size
        while (i < bytes.size) {
            val opt = next()
            if (opt == 255) return Reply(token,bytes.decodeToString(i,bytes.size),ack)
            length(opt ushr 4)
            val size = length(opt and 15)
            i += size
        }
        error("Missing CoAP payload")
    }
}

internal fun privateIp(text: String): InetAddress {
    val parts = text.split('.')
    require(parts.size == 4 && parts.all { p ->
        p.length in 1..3 && p.all { it in '0'..'9' } && p.toInt() in 0..255
    })
    return InetAddress.getByAddress(parts.map { it.toInt().toByte() }.toByteArray()).also {
        require(it.isSiteLocalAddress)
    }
}

internal enum class Mode(val label: String, val a: Int, val b: Int) {
    AUTO("Auto",3,0), LOW("Low",3,66), HIGH("High",3,65), FAN("Fan",1,-127);
    val values get() = mapOf("D0310A" to a, "D0310C" to b)
}

internal class Heater(val fields: JsonObject) {
    val model = (fields["D01S05"] ?: fields["modelid"])?.jsonPrimitive?.content.orEmpty()
    fun number(key: String) = fields[key]?.jsonPrimitive?.content?.toIntOrNull()
    val on = number("D03102") == 1
    val target = number("D0310E")
    val room = number("D03224")?.div(10f)
    val mode = Mode.entries.find { it.a == number("D0310A") && it.b == number("D0310C") }
    init {
        require(model.substringBefore('/') == "CX5120" && number("D03102") in 0..1)
    }
    fun matches(changes: Map<String,Int>) = changes.all { (key,value) ->
        number(key) == value || (key == "D0320F" && value == 17222 && number(key) == 17920)
    }
}
