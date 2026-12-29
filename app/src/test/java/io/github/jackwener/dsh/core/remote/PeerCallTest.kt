package io.github.jackwener.dsh.core.remote

import io.github.jackwener.dsh.core.capability.*
import io.github.jackwener.dsh.core.model.PermissionPreset
import java.util.UUID
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class PeerCallTest {
    private val launch = PeerCall(true,"job",UUID.randomUUID().toString(),"app_launch","org.example.demo")
    private val status = launch.copy(action="device_status",app=null)

    @Test fun tightlyBoundArguments() {
        val args = launch.invocation("test").getValue("args").jsonObject
        assertEquals(JsonPrimitive("agent"),args["screen"])
        assertEquals(setOf("package","screen"),args.keys)
        val scroll = launch.copy(action="screen_scroll",direction="down")
        assertEquals(setOf("screen","direction"),scroll.invocation("id").getValue("args").jsonObject.keys)
        for (bad in listOf(launch.copy(action="screen_tap"),launch.copy(action="device_status"),
            launch.copy(app="invalid/target"),launch.copy(request="a b"),launch.copy(pending=false),scroll.copy(direction="back"))) {
            assertThrows(IllegalArgumentException::class.java) { bad.invocation("x") }
        }
    }
    @Test fun respectsCurrentChatAndDoesNotGrantOnReadOnly() {
        for (preset in PermissionPreset.entries) {
            assertTrue(status.permitted(preset,false))
            assertEquals(preset == PermissionPreset.Full,launch.permitted(preset,false))
            assertEquals(preset != PermissionPreset.ReadOnly,launch.permitted(preset,true))
        }
    }
    @Test fun incompleteEffectsAndPrivateTextNeverBecomeSuccess() {
        val result = ToolResult.text("battery: 80%\nnetwork: wifi (hidden)\nstorage: 2.0GB free of 8.0GB\nother")
        assertEquals(PeerResult("done","battery: 80%\nstorage: 2.0GB free of 8.0GB"),status.summary(result,null))
        assertEquals("unknown",launch.summary(result,"another").state)
        assertEquals("done",launch.summary(result,launch.app).state)
        val scroll=launch.copy(action="screen_scroll",direction="up")
        assertEquals("unknown",scroll.summary(result.withOutcome(ActionOutcome.NoEffect),launch.app).state)
        assertEquals("done",scroll.summary(result.withOutcome(ActionOutcome.Effective),launch.app).state)
        assertEquals(PeerResult("failed","locked"),status.summary(ToolResult.error("locked","sensitive info"),null))
    }
}
