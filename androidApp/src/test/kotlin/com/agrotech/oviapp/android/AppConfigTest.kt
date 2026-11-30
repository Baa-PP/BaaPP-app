package com.agrotech.oviapp.android

import com.agrotech.oviapp.auth.data.KtorAuthService
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AppConfigTest {

    @Test
    fun normalizeApiBaseUrlFallsBackToDefaultAndNormalizesApiV1Suffix() {
        assertEquals(KtorAuthService.DEFAULT_BASE_URL, AppConfig.normalizeApiBaseUrl(""))
        assertEquals(KtorAuthService.DEFAULT_BASE_URL, AppConfig.normalizeApiBaseUrl("   "))
        assertEquals(
            "https://staging.baapp.mx/api/v1",
            AppConfig.normalizeApiBaseUrl("https://staging.baapp.mx/")
        )
        assertEquals(
            "https://staging.baapp.mx/api/v1",
            AppConfig.normalizeApiBaseUrl("  https://staging.baapp.mx/api/v1/ ")
        )
    }

    @Test
    fun normalizeApiBaseUrlRejectsInsecureHttpUrl() {
        assertFailsWith<SecurityException> {
            AppConfig.normalizeApiBaseUrl("http://staging.baapp.mx")
        }
    }
}
