package io.github.jackwener.dsh.core.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderBalanceTest {
    @Test fun officialAmountsKeepCurrencyAndDecimalPrecision() {
        val response = parseDeepSeekBalance("""{"is_available":true,"balance_infos":[{"currency":"CNY","total_balance":"12.345600","granted_balance":"2.0000","topped_up_balance":"10.3456"},{"currency":"USD","total_balance":"0.00000001","granted_balance":"0","topped_up_balance":"0.00000001"}]}""")
        assertTrue(response.available)
        assertEquals(ProviderBalanceAmount("CNY", "12.3456", "2", "10.3456"), response.amounts[0])
        assertEquals("0.00000001", response.amounts[1].total)
    }

    @Test fun unavailableAccountCanReportARealZeroBalance() {
        val response = parseDeepSeekBalance("""{"is_available":false,"balance_infos":[{"currency":"CNY","total_balance":"0","granted_balance":"0","topped_up_balance":"0"}]}""")
        assertFalse(response.available)
        assertEquals("0", response.amounts.single().total)
    }

    @Test fun missingOrMalformedAmountsAreRejected() {
        val valid = """{"is_available":true,"balance_infos":[{"currency":"CNY","total_balance":"12","granted_balance":"2","topped_up_balance":"10"}]}"""
        listOf("{}", "[]", valid.replace("12", "NaN"), valid.replace("12", "1e99999999"),
            valid.replace("CNY", "unexpected"), valid.replace("\"granted_balance\":\"2\",", "")).forEach { input ->
            assertTrue(input, runCatching { parseDeepSeekBalance(input) }.isFailure)
        }
    }
}
