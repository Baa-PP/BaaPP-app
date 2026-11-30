package com.agrotech.oviapp.android

import com.agrotech.oviapp.auth.data.KtorAuthService

object AppConfig {
    val apiBaseUrl: String by lazy { normalizeApiBaseUrl(BuildConfig.API_BASE_URL) }

    internal fun normalizeApiBaseUrl(raw: String): String {
        val candidate = raw.trim()
            .ifBlank { KtorAuthService.DEFAULT_BASE_URL }
            .trimEnd('/')
        val normalized = if (candidate.endsWith("/api/v1")) candidate else "$candidate/api/v1"
        KtorAuthService.enforceHttps(normalized)
        return normalized
    }
}
