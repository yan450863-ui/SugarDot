package io.github.jackwener.dsh.core.ecosystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JianPersonalModuleLinkTest {
    @Test fun onlyInternalLinksToLocalModuleIdsCanOpen() {
        assertEquals("user.calculator_1", jianModuleLinkId("sugardot-module://open/user.calculator_1"))
        for (malformed in listOf(
            "https://open/user.calculator_1", "sugardot-module://save/user.calculator_1",
            "sugardot-module://open/user.calculator_1?operation=install",
            "sugardot-module://open/user.calculator_1/../x", "sugardot-module://open/user.%2f",
            "sugardot-module://open/User.calculator", "sugardot-module://open/",
        )) assertNull(malformed, jianModuleLinkId(malformed))
    }
}
