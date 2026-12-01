package com.agrotech.oviapp.android.notifications

import android.content.Context
import com.agrotech.oviapp.android.AppContainer
import com.agrotech.oviapp.auth.domain.AuthSession
import com.agrotech.oviapp.notifications.DeviceTokenApi
import com.agrotech.oviapp.notifications.DeviceTokenRegistrar
import com.agrotech.oviapp.notifications.DeviceTokenRegistrationException
import com.agrotech.oviapp.notifications.DeviceTokenRequest

/** Composición manual de notificaciones delegada al AppContainer único del proceso. */
object Notifications {
    fun currentSession(context: Context): AuthSession? =
        AppContainer.from(context).currentSession()

    fun registrar(context: Context): DeviceTokenRegistrar {
        val appContext = context.applicationContext
        // Lazy: onNewToken() y onLogout() solo tocan SharedPreferences; KeyStore y Ktor solo se abren al enviar.
        val api = object : DeviceTokenApi {
            override suspend fun register(request: DeviceTokenRequest) {
                val container = AppContainer.from(appContext)
                val account = container.currentAccountKey()
                    ?: throw DeviceTokenRegistrationException("No hay sesión para registrar el dispositivo.")
                container.registerDeviceToken(request, expectedAccountId = account)
                    ?: throw DeviceTokenRegistrationException("La sesión cambió antes de registrar el dispositivo.")
            }

            override suspend fun registerForAccount(
                request: DeviceTokenRequest,
                expectedAccountId: String,
                isGenerationCurrent: suspend () -> Boolean,
            ): String? = AppContainer.from(appContext).registerDeviceToken(
                request = request,
                expectedAccountId = expectedAccountId,
                isGenerationCurrent = isGenerationCurrent,
            )
        }
        return DeviceTokenRegistrar(
            api = api,
            store = SharedPrefsDeviceTokenStore(appContext),
            currentAccountId = { AppContainer.from(appContext).currentAccountKey() },
        )
    }
}
