package com.agrotech.oviapp.auth.domain

enum class SessionWriteAction {
    CAPTURE,
    EDIT_GENERAL,
}

sealed interface SessionAuthorizationResult {
    data class Authorized(
        val accountId: String,
        val sessionId: String,
    ) : SessionAuthorizationResult

    data class DeniedPermission(val message: String) : SessionAuthorizationResult
    data class DeniedRanchScope(val message: String) : SessionAuthorizationResult
}

/**
 * Guard compartido para escrituras offline con control RBAC y aislamiento por rancho.
 */
object SessionAuthorizationGuard {
    fun authorizeWrite(
        sessionStorage: SessionStorage,
        targetRanchId: String,
        action: SessionWriteAction,
        missingSessionMessage: String,
        deniedPermissionMessage: String,
        deniedRanchMessage: String,
    ): SessionAuthorizationResult {
        val session = sessionStorage.getSession()
        val accountId = session?.username?.takeIf { it.isNotBlank() }
            ?: return SessionAuthorizationResult.DeniedPermission(missingSessionMessage)

        val capabilities = RanchAccessPolicy.resolveCapabilities(session)
        val allowed = when (action) {
            SessionWriteAction.CAPTURE -> capabilities.canCapture
            SessionWriteAction.EDIT_GENERAL -> capabilities.canEditGeneralRecords
        }
        if (!allowed) {
            return SessionAuthorizationResult.DeniedPermission(deniedPermissionMessage)
        }
        if (!capabilities.isMultiRanchScope && session.ranchId != targetRanchId) {
            return SessionAuthorizationResult.DeniedRanchScope(deniedRanchMessage)
        }
        return SessionAuthorizationResult.Authorized(
            accountId = accountId,
            sessionId = session.sessionId,
        )
    }
}
