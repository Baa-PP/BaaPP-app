package com.agrotech.oviapp.android

import android.app.Application
import com.agrotech.oviapp.android.notifications.DeviceTokenWorker
import com.agrotech.oviapp.android.notifications.Notifications
import com.agrotech.oviapp.android.notifications.WeaningNotifications
import com.agrotech.oviapp.android.sync.OfflineSyncWorker
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging

class OviApplication : Application() {
    val container: AppContainer by lazy { AppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        WeaningNotifications.createChannel(this)
        OfflineSyncWorker.enqueueOnReconnect(this)
        // Sin google-services.json Firebase no se inicializa; la app sigue funcionando sin pushes.
        if (FirebaseApp.getApps(this).isEmpty()) return
        FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
            Notifications.registrar(this).onNewToken(token)
            DeviceTokenWorker.enqueue(this)
        }
    }
}
