package com.agrotech.oviapp.android

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Surface
import androidx.lifecycle.ViewModelProvider
import com.agrotech.oviapp.android.notifications.WeaningNotifications
import com.agrotech.oviapp.android.ui.MainApp
import com.agrotech.oviapp.android.ui.theme.OviTheme

class MainActivity : ComponentActivity() {
    private lateinit var viewModel: MainAppViewModel

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* sin permiso no se muestran avisos */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // La fábrica por defecto de ComponentActivity entrega Application y SavedStateHandle al ViewModel.
        viewModel = ViewModelProvider(this)[MainAppViewModel::class.java]

        // Solo en el primer arranque: al recrear la Activity (rotación) el aviso ya se atendió.
        if (savedInstanceState == null) {
            WeaningNotifications.alertFrom(intent)?.let(viewModel::openWeaningAlert)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        setContent {
            OviTheme {
                Surface {
                    MainApp(viewModel = viewModel)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        WeaningNotifications.alertFrom(intent)?.let { alert ->
            setIntent(intent)
            viewModel.openWeaningAlert(alert)
        }
    }
}
