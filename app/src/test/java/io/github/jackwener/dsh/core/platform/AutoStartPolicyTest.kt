package io.github.jackwener.dsh.core.platform

import io.github.jackwener.dsh.feature.settings.RomKeepAlive.Vendor
import org.junit.Assert.*
import org.junit.Test

class AutoStartPolicyTest {
    @Test fun unreadableVendorGrantsFailClosed() {
        for (vendor in listOf(Vendor.Xiaomi, Vendor.Huawei, Vendor.Oppo, Vendor.Other)) {
            assertFalse(AutoStart.verifiedGrant(vendor, null))
        }
    }

    @Test fun revokedXiaomiGrantIsCheckedAgain() {
        assertTrue(AutoStart.verifiedGrant(Vendor.Xiaomi, true))
        assertFalse(AutoStart.verifiedGrant(Vendor.Xiaomi, false))
    }

    @Test fun platformOnlyDeviceHasNoSeparateVendorGate() {
        assertTrue(AutoStart.verifiedGrant(Vendor.Google, null))
    }
}
