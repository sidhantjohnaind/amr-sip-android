package com.sipclient.amrsip

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.core.content.ContextCompat
import com.sipclient.amrsip.service.SipForegroundService
import com.sipclient.amrsip.ui.AmrSipApp
import com.sipclient.amrsip.ui.SipController

private val AppColorScheme = darkColorScheme(
    primary = ComposeColor(0xFF3B82F6),
    onPrimary = ComposeColor.White,
    primaryContainer = ComposeColor(0xFF1E3A5F),
    onPrimaryContainer = ComposeColor(0xFFDBEAFE),
    secondary = ComposeColor(0xFF22C55E),
    onSecondary = ComposeColor.White,
    secondaryContainer = ComposeColor(0xFF1E293B),
    onSecondaryContainer = ComposeColor(0xFFE2E8F0),
    background = ComposeColor(0xFF0A0E14),
    onBackground = ComposeColor(0xFFF8FAFC),
    surface = ComposeColor(0xFF11161F),
    onSurface = ComposeColor(0xFFF8FAFC),
    surfaceVariant = ComposeColor(0xFF1A222F),
    onSurfaceVariant = ComposeColor(0xFF94A3B8),
    outline = ComposeColor(0xFF283344),
    error = ComposeColor(0xFFEF4444)
)

class MainActivity : ComponentActivity() {
    private lateinit var controller: SipController

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results[Manifest.permission.READ_CONTACTS] == true) {
            controller.loadContacts()
        }
        if (results[Manifest.permission.READ_CALL_LOG] == true) {
            controller.loadPhoneCallLogs()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.parseColor("#11161F"))
        )
        super.onCreate(savedInstanceState)
        controller = SipController.getInstance(applicationContext)
        requestAppPermissions()
        controller.loadContacts()
        controller.loadPhoneCallLogs()
        handleIntent(intent)

        setContent {
            MaterialTheme(colorScheme = AppColorScheme) {
                AmrSipApp(
                    controller = controller,
                    onRequestPermission = { perm -> requestSingleOrOpenSettings(perm) }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        controller.loadContacts()
        controller.loadPhoneCallLogs()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action == SipForegroundService.ACTION_ANSWER_CALL) {
            val callId = intent.getIntExtra(SipForegroundService.EXTRA_CALL_ID, -1)
            if (callId >= 0) {
                controller.answerCall(callId)
            }
            intent.action = null
        }
    }

    private fun requestSingleOrOpenSettings(perm: String) {
        if (ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED) {
            if (perm == Manifest.permission.READ_CONTACTS) controller.loadContacts()
            if (perm == Manifest.permission.READ_CALL_LOG) controller.loadPhoneCallLogs()
            return
        }
        val prefs = getSharedPreferences("amr_sip_prefs", MODE_PRIVATE)
        val askedSet = prefs.getStringSet("asked_permissions", emptySet()) ?: emptySet()
        val alreadyAsked = askedSet.contains(perm)
        if (!alreadyAsked || shouldShowRequestPermissionRationale(perm)) {
            prefs.edit().putStringSet("asked_permissions", askedSet + perm).apply()
            permissionLauncher.launch(arrayOf(perm))
        } else {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", packageName, null)
                    )
                )
            } catch (_: Exception) {
                permissionLauncher.launch(arrayOf(perm))
            }
        }
    }

    private fun requestAppPermissions() {
        val needed = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALL_LOG
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            needed.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            val prefs = getSharedPreferences("amr_sip_prefs", MODE_PRIVATE)
            val askedSet = prefs.getStringSet("asked_permissions", emptySet()) ?: emptySet()
            prefs.edit().putStringSet("asked_permissions", askedSet + missing).apply()
            permissionLauncher.launch(missing.toTypedArray())
        }
    }
}
