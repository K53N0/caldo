package it.caldo

import org.junit.Assert.*
import org.junit.Test
import kotlinx.serialization.json.*

class WireTest {
    private val data = """{"D03102":1}"""
    private val sample = "0000FF0A165F7C1568EFB4ECEEFA0A3EDF45875BA4C2DFF3631403BE03A635962444E17123F46B46098CF7118D536E2BB1615956"
    @Test fun aioairctrlVector() {
        assertEquals(sample,Wire.encrypt("0000FF09",data))
        assertEquals(data,Wire.decrypt(sample))
        assertEquals("000000001FB1D538A5A0CA98EDF739FBDFE071FDAB3E6A4843AC5F25EC04D9F1D9032030D77313C0B442721F5BAA038AD99BEA2F",Wire.encrypt("FFFFFFFF",data))
        assertTrue(runCatching { Wire.decrypt(sample.dropLast(1)+"9") }.isFailure)
    }
    @Test fun statusRequest() {
        val b = Wire.request("sys/dev/status",byteArrayOf(1,2,3,4),observe=true)
        assertEquals("0102030460537379730364657606737461747573".uppercase(), Wire.hex(b.copyOfRange(4,b.size)))
    }
    @Test fun parseReply() {
        val r=Wire.reply(byteArrayOf(0x44,69,1,2,5,6,7,8,0x61,0,0x61,50,-1,65))
        assertEquals("A",r.value)
        assertArrayEquals(byteArrayOf(96,0,1,2),r.ack)
        assertArrayEquals(byteArrayOf(5,6,7,8),r.token)
        assertTrue(runCatching { Wire.reply(byteArrayOf(0x44,69,1,2)) }.isFailure)
    }
    @Test fun privateAddressesOnly() {
        for (ip in listOf("127.0.0.1","1.1.1.1","host","192.168.9.256","10.3.2")) {
            assertTrue(runCatching { privateIp(ip) }.isFailure)
        }
        assertEquals("192.168.40.10",privateIp("192.168.40.10").hostAddress)
    }
    @Test fun reported() {
        val h=Heater(Json.parseToJsonElement("""{"D01S05":"CX5120/11","D03102":0,"D03224":160,"D0310A":3,"D0310C":66,"D0320F":17920}""").jsonObject)
        assertEquals(16f,h.room)
        assertEquals(Mode.LOW,h.mode)
        assertFalse(h.on)
        assertTrue(h.matches(mapOf("D0320F" to 17222)))
        assertFalse(h.matches(mapOf("D03102" to 1)))
        assertTrue(runCatching { Heater(Json.parseToJsonElement("""{"D01S05":"CX3120","D03102":1}""").jsonObject) }.isFailure)
    }
    @Test fun desired() {
        val d = Json.parseToJsonElement(Wire.command(Mode.FAN.values)).jsonObject.getValue("state")
            .jsonObject.getValue("desired").jsonObject
        assertEquals("-127",d["D0310C"].toString())
        assertFalse(d.containsKey("D03102"))
    }
}
