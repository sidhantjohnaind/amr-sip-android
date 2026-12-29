package com.sipclient.amrsip.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import com.sipclient.amrsip.MainActivity
import com.sipclient.amrsip.R
import com.sipclient.amrsip.sip.SipCallState
import com.sipclient.amrsip.sip.SipNative
import com.sipclient.amrsip.tailscale.TailscaleManager
import com.sipclient.amrsip.telecom.SipTelecomManager
import com.sipclient.amrsip.ui.SipController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.json.JSONArray

class SipForegroundService : Service() {
    companion object {
        private const val STATUS_CHANNEL_ID = "amr_sip_service"
        private const val CALL_CHANNEL_ID = "amr_sip_calls"
        private const val NOTIF_ID = 1001

        const val ACTION_ANSWER_CALL = "com.sipclient.amrsip.ACTION_ANSWER_CALL"
        const val ACTION_DECLINE_CALL = "com.sipclient.amrsip.ACTION_DECLINE_CALL"
        const val ACTION_HANGUP_CALL = "com.sipclient.amrsip.ACTION_HANGUP_CALL"
        const val EXTRA_CALL_ID = "extra_call_id"

        fun start(context: Context) {
            try {
                val intent = Intent(context, SipForegroundService::class.java)
                context.startForegroundService(intent)
            } catch (e: Throwable) {
                SipNative.appendLog("[service] Cannot start foreground service: ${e.message}")
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, SipForegroundService::class.java))
            } catch (_: Throwable) {
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var lastAccountsJson: String? = null
    private var cachedEnabledAccounts: Int = 0
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastFgsInCall: Boolean? = null
    private var lastFgsMic: Boolean? = null

    override fun onCreate() {
        super.onCreate()
        createChannels()
        val initialCall = SipNative.callState.value
        val hasActiveCall = initialCall.callId >= 0
        val initMic = hasActiveCall && initialCall.stateCode != 2
        val initialNotif = if (hasActiveCall) {
            buildCallNotification(initialCall)
        } else {
            buildStatusNotification("Starting up", "Preparing lines and network")
        }
        startForegroundCompat(initialNotif, includeCall = hasActiveCall, includeMicrophone = initMic)
        if (hasActiveCall || getSharedPreferences("amr_sip_prefs", Context.MODE_PRIVATE).getBoolean("keep_alive_service", false)) {
            acquireWakeLock()
        }

        scope.launch {
            combine(
                SipNative.regStates,
                SipNative.callState,
                TailscaleManager.state
            ) { regs, call, ts ->
                Triple(regs, call, ts)
            }.collect { (regs, call, ts) ->
                val nm = getSystemService(NotificationManager::class.java)
                val prefs = getSharedPreferences("amr_sip_prefs", Context.MODE_PRIVATE)
                val sysCallEnabled = prefs.getBoolean("system_call_mode", true)

                if (call.callId >= 0 && sysCallEnabled) {
                    acquireWakeLock()
                    val callNotif = buildCallNotification(call)
                    startForegroundCompat(callNotif, includeCall = true, includeMicrophone = call.stateCode != 2)
                } else {
                    val keepAlive = prefs.getBoolean("keep_alive_service", false)
                    if (!keepAlive && call.callId < 0) {
                        releaseWakeLock()
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                        return@collect
                    }
                    acquireWakeLock()
                    val okCount = regs.values.count { it.registered }
                    val rawJson = prefs.getString("accounts_json", null)
                    if (rawJson != lastAccountsJson) {
                        lastAccountsJson = rawJson
                        cachedEnabledAccounts = countEnabledConfiguredAccounts(rawJson)
                    }
                    val totalCount = maxOf(cachedEnabledAccounts, regs.size)
                    val (title, body) = when {
                        call.callId >= 0 -> {
                            val codec = call.codec.substringBefore("/").ifEmpty { "AMR" }
                            "Call in progress" to "${call.stateText} · $codec"
                        }
                        ts.authUrl.isNotEmpty() ->
                            "Sign in required" to "Tap to open Tailscale login"
                        ts.backendState == "Starting" ->
                            "Connecting…" to "Bringing Tailscale online"
                        okCount > 0 -> {
                            val lines = if (okCount == 1) "1 line ready" else "$okCount of $totalCount lines ready"
                            val net = if (ts.isConnected) "Tailscale ${ts.ip}" else "Direct LAN"
                            "Ready for calls" to "$lines · $net"
                        }
                        ts.isConnected ->
                            "Tailscale connected" to "${ts.ip} · Waiting for SIP line"
                        else ->
                            "Offline" to "Tap to connect"
                    }
                    val statusNotif = buildStatusNotification(title, body)
                    if (lastFgsInCall != false || lastFgsMic != false) {
                        startForegroundCompat(statusNotif, includeCall = false, includeMicrophone = false)
                    } else {
                        nm.notify(NOTIF_ID, statusNotif)
                    }
                }
            }
        }
    }

    private fun acquireWakeLock() {
        try {
            val existing = wakeLock
            if (existing == null) {
                val pm = getSystemService(PowerManager::class.java) ?: return
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AmrSip:KeepAlive").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            } else if (!existing.isHeld) {
                existing.acquire()
            }
        } catch (e: Throwable) {
            SipNative.appendLog("[service] WakeLock acquire failed: ${e.message}")
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let {
                if (it.isHeld) it.release()
            }
        } catch (_: Throwable) {
        }
    }

    private fun startForegroundCompat(
        notification: Notification,
        includeCall: Boolean,
        includeMicrophone: Boolean
    ) {
        lastFgsInCall = includeCall
        lastFgsMic = includeCall && includeMicrophone
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val type = if (includeCall) {
                    var t = ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
                    val hasMicPerm = ContextCompat.checkSelfPermission(
                        this, Manifest.permission.RECORD_AUDIO
                    ) == PackageManager.PERMISSION_GRANTED
                    if (includeMicrophone && hasMicPerm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                    }
                    t
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                } else {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
                }
                startForeground(NOTIF_ID, notification, type)
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (e: Throwable) {
            SipNative.appendLog("[service] startForeground failed: ${e.message}")
            try {
                getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, notification)
            } catch (_: Throwable) {
            }
        }
    }

    private fun countEnabledConfiguredAccounts(rawJson: String?): Int {
        if (rawJson.isNullOrBlank()) return 0
        return try {
            val arr = JSONArray(rawJson)
            var count = 0
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                if (o.optBoolean("enabled", true) && o.optString("serverHost", "").isNotBlank()) {
                    count++
                }
            }
            count
        } catch (_: Throwable) {
            0
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DECLINE_CALL, ACTION_HANGUP_CALL -> {
                val callId = intent.getIntExtra(EXTRA_CALL_ID, -1)
                SipController.getInstance(applicationContext).hangupCall(callId)
            }
        }
        val keepAlive = getSharedPreferences("amr_sip_prefs", Context.MODE_PRIVATE)
            .getBoolean("keep_alive_service", false)
        return if (keepAlive) START_STICKY else START_NOT_STICKY
    }

    override fun onDestroy() {
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(
                STATUS_CHANNEL_ID,
                "AMR SIP & Tailscale Status",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = "Optional background keep-alive status"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CALL_CHANNEL_ID,
                "SIP Voice Calls",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Incoming and active SIP voice calls"
                setSound(null, null)
                enableVibration(false)
            }
        )
    }

    private fun buildStatusNotification(title: String, body: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, STATUS_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(body)
            .setSmallIcon(R.drawable.ic_stat_amr_sip)
            .setColor(0xFF22C55E.toInt())
            .setContentIntent(openIntent)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setOngoing(true)
            .build()
    }

    private fun buildCallNotification(call: SipCallState): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val caller = Regex("sips?:([^@>;\\s]+)", RegexOption.IGNORE_CASE)
            .find(call.remoteUri)?.groupValues?.getOrNull(1)
            ?: call.remoteUri.ifBlank { "SIP Call" }

        // Use PendingIntent.getActivity for Answer to comply with Android 12+ notification trampoline ban.
        val answerPI = PendingIntent.getActivity(
            this, 11,
            Intent(this, MainActivity::class.java).apply {
                action = ACTION_ANSWER_CALL
                putExtra(EXTRA_CALL_ID, call.callId)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val declinePI = PendingIntent.getService(
            this, 12,
            Intent(this, SipForegroundService::class.java).apply {
                action = ACTION_DECLINE_CALL
                putExtra(EXTRA_CALL_ID, call.callId)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val hangupPI = PendingIntent.getService(
            this, 13,
            Intent(this, SipForegroundService::class.java).apply {
                action = ACTION_HANGUP_CALL
                putExtra(EXTRA_CALL_ID, call.callId)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val base = NotificationCompat.Builder(this, CALL_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_amr_sip)
            .setColor(0xFF22C55E.toInt())
            .setContentTitle(caller)
            .setContentText(if (call.stateCode == 2) "Incoming SIP call" else call.stateText)
            .setContentIntent(openIntent)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)

        if (call.stateCode == 2) {
            base.setFullScreenIntent(openIntent, true)
                .setPriority(NotificationCompat.PRIORITY_MAX)
        }

        return try {
            val person = Person.Builder().setName(caller).setImportant(true).build()
            val style = if (call.stateCode == 2) {
                NotificationCompat.CallStyle.forIncomingCall(person, declinePI, answerPI)
            } else {
                NotificationCompat.CallStyle.forOngoingCall(person, hangupPI)
            }
            base.setStyle(style).build()
        } catch (_: Throwable) {
            if (call.stateCode == 2) {
                base.addAction(android.R.drawable.ic_menu_call, "Answer", answerPI)
                    .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Decline", declinePI)
                    .build()
            } else {
                base.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Hang Up", hangupPI)
                    .build()
            }
        }
    }
}
