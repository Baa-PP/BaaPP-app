package com.agrotech.oviapp.android.notifications

import android.content.Context
import com.agrotech.oviapp.android.AppContainer
import com.agrotech.oviapp.auth.domain.AuthSession
import com.agrotech.oviapp.notifications.DeviceTokenApi
import com.agrotech.oviapp.notifications.DeviceTokenRegistrar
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
                AppContainer.from(appContext).registerDeviceToken(request)
            }
        }
        return DeviceTokenRegistrar(api = api, store = SharedPrefsDeviceTokenStore(appContext))
    }
}
