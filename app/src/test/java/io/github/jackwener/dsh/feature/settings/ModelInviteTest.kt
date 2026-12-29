package io.github.jackwener.dsh.feature.settings
import org.junit.Assert.*
import org.junit.Test
class ModelInviteTest {
    private val token = "sk-" + "magpie-key-" + "a".repeat(48)
    private val good = "SugarDotModels/1 http://192.168.1.20:50001/v1 $token"
    @Test fun valid() {
        assertEquals(token,parseModelInvite(good)?.key)
        assertEquals("http://192.168.1.20:50001/v1",parseModelInvite(good)?.endpoint)
    }
    @Test fun reject() {
        for (bad in listOf("127.0.0.1","8.8.8.8","10.0.0.256","172.32.0.1","10.01.1.1","localhost")) assertNull(parseModelInvite(good.replace("192.168.1.20",bad)))
        assertNull(parseModelInvite(good.replace("50001","65536")))
        assertNull(parseModelInvite(good.replace("/v1 ","/admin ")))
        assertNull(parseModelInvite(good.dropLast(1)))
    }
}
