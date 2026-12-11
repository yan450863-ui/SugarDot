package io.github.jackwener.dsh.core.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderBalanceRoutingTest {
    private val host = "https://relay.example/v1"
    private val sub2 = "/v1" + "/usage"

    @Test fun sub2ReportsWalletAndWindowQuotasSeparately() {
        val wallet = ProviderBalanceRouter { _, _ ->
            BalanceResponse(200, """{"mode":"unrestricted","isValid":true,"planName":"Wallet","balance":0,"unit":"USD"}""")
        }.query(host, BalanceRule(), "fixture")
        assertEquals(BalanceReading(BalanceType.Wallet, "0", "USD"), wallet.readings.single())

        val window = ProviderBalanceRouter { _, _ ->
            BalanceResponse(200, """{"mode":"quota_limited","isValid":true,"rate_limits":[{"window":"5h","remaining":5.25}]}""")
        }.query(host, BalanceRule(), "fixture")
        assertEquals(BalanceReading(BalanceType.Key, "5.25", "USD", "5h"), window.readings.single())

        val subscription = ProviderBalanceRouter { _, _ ->
            BalanceResponse(200, """{"mode":"unrestricted","isValid":true,"planName":"Plan","subscription":{"daily_limit_usd":12,"daily_usage_usd":2.5}}""")
        }.query(host, BalanceRule(), "fixture")
        assertEquals(BalanceReading(BalanceType.Subscription, "9.5", "USD", "1d"), subscription.readings.single())
    }

    @Test fun newApiUsesReportedUnitAndChecksThatStatusRequestHasNoCredential() {
        val calls = mutableListOf<String>()
        val result = ProviderBalanceRouter { uri, key ->
            assertEquals("relay.example", uri.host)
            calls += uri.path
            when (uri.path) {
                sub2 -> BalanceResponse(200, """{"remaining":10}""")
                "/api/usage/token" -> {
                    assertEquals("fixture", key)
                    BalanceResponse(200, """{"data":{"object":"token_usage","total_available":6000,"unlimited_quota":false}}""")
                }
                "/api/status" -> {
                    assertNull(key)
                    BalanceResponse(200, """{"data":{"quota_display_type":"USD","quota_per_unit":2000}}""")
                }
                else -> error("Unexpected route")
            }
        }.query(host, BalanceRule(), "fixture")
        assertEquals(listOf(sub2, "/api/usage/token", "/api/status"), calls)
        assertEquals(BalanceSource.NewApi, result.source)
        assertEquals(BalanceReading(BalanceType.Key, "3", "USD"), result.readings.single())
    }

    @Test fun unlimitedNewApiKeyWithoutAccountAccessDoesNotDisplayZero() {
        val result = ProviderBalanceRouter { uri, _ ->
            assertEquals("/api/usage/token", uri.path)
            BalanceResponse(200, """{"data":{"object":"token_usage","total_available":0,"unlimited_quota":true}}""")
        }.query(host, BalanceRule(), "fixture", firstChoice = BalanceSource.NewApi)
        assertTrue(result.unlimited)
        assertTrue(result.readings.isEmpty())
    }

    @Test fun automaticDetectionAcceptsOnlyTheExactSameOriginSlashRedirect() {
        val calls = mutableListOf<String>()
        val router = ProviderBalanceRouter { uri, _ ->
            calls += uri.toString()
            when (uri.path) {
                sub2 -> BalanceResponse(404)
                "/api/usage/token" -> BalanceResponse(301, location = "/api/usage/token/")
                "/api/usage/token/" -> BalanceResponse(200, """{"data":{"object":"token_usage","unlimited_quota":true}}""")
                else -> error("Unexpected route")
            }
        }
        assertEquals(BalanceSource.NewApi, router.query(host, BalanceRule(), "fixture").source)
        assertEquals("https://relay.example/api/usage/token/", calls.last())

        val redirect = ProviderBalanceRouter { uri, _ ->
            assertEquals("relay.example", uri.host)
            if (uri.path == sub2) BalanceResponse(404)
            else BalanceResponse(301, location = "https://other.example/api/usage/token/")
        }
        val failure = runCatching { redirect.query(host, BalanceRule(), "fixture") }.exceptionOrNull() as BalanceQueryException
        assertEquals(BalanceFailure.Unavailable, failure.reason)
    }

    @Test fun manualCredentialNeverCrossesOriginsWithoutExplicitSeparateKey() {
        val rule = BalanceRule(BalanceMethod.Manual, "https://other.example/balance", "$.data.0.remaining", "CNY", "0.01")
        val router = ProviderBalanceRouter { uri, key ->
            assertEquals("other.example", uri.host)
            assertEquals("query-fixture", key)
            BalanceResponse(200, """{"data":[{"remaining":1234}]}""")
        }
        val failure = runCatching { router.query(host, rule, "model-fixture") }.exceptionOrNull() as BalanceQueryException
        assertEquals(BalanceFailure.SeparateKeyRequired, failure.reason)
        assertEquals(BalanceReading(BalanceType.Manual, "12.34", "CNY"),
            router.query(host, rule.copy(separateKey = true), "query-fixture").readings.single())
    }

    @Test fun httpCleartextIsLimitedToLocalTargetsAndMagpieIsExplicit() {
        val router = ProviderBalanceRouter { uri, key ->
            assertEquals("http://192.168.5.20:3425/v1/magpie/limit", uri.toString())
            assertEquals("fixture", key)
            BalanceResponse(200, """{"key":"Phone","limited":true,"limits":[{"period":"day","tokenLimit":1000,"tokensLeft":750,"costLeft":0}]}""")
        }
        val method = BalanceRule(BalanceMethod.Magpie)
        val result = router.query("http://192.168.5.20:3425/v1", method, "fixture")
        assertEquals(BalanceReading(BalanceType.Key, "750", "tokens", "day"), result.readings.single())
        val failure = runCatching { router.query("http://relay.example/v1", method, "fixture") }.exceptionOrNull() as BalanceQueryException
        assertEquals(BalanceFailure.InvalidRule, failure.reason)
    }
}
