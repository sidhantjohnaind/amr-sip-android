package com.sipclient.amrsip.telecom

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.telecom.CallAudioState
import android.telecom.Connection
import android.telecom.DisconnectCause
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import com.sipclient.amrsip.sip.SipNative
import java.util.concurrent.ConcurrentHashMap

object SipTelecomManager {
    const val EXTRA_CALL_ID = "extra_pjsip_call_id"
    const val EXTRA_DISPLAY_NAME = "extra_display_name"
    private const val ACCOUNT_ID = "amr_sip_self_managed"

    private val connections = ConcurrentHashMap<Int, SipConnection>()
    private val pendingCalls = ConcurrentHashMap.newKeySet<Int>()

    @Volatile
    private var onRemoteAnswer: ((Int) -> Unit)? = null

    fun setOnAnswerListener(listener: ((Int) -> Unit)?) {
        onRemoteAnswer = listener
    }

    internal fun notifyAnswered(callId: Int) {
        onRemoteAnswer?.invoke(callId)
    }

    private fun getHandle(context: Context): PhoneAccountHandle =
        PhoneAccountHandle(ComponentName(context, SipConnectionService::class.java), ACCOUNT_ID)

    private fun cleanSipPart(raw: String): String =
        raw.replace(Regex("^sips?:", RegexOption.IGNORE_CASE), "")
            .substringBefore("@")
            .trim('<', '>', '"', ' ')
            .ifBlank { "unknown" }

    fun registerPhoneAccount(context: Context) {
        try {
            val tm = context.getSystemService(TelecomManager::class.java) ?: return
            val handle = getHandle(context)
            val account = PhoneAccount.builder(handle, "AMR SIP")
                .setCapabilities(PhoneAccount.CAPABILITY_SELF_MANAGED)
                .addSupportedUriScheme(PhoneAccount.SCHEME_SIP)
                .addSupportedUriScheme(PhoneAccount.SCHEME_TEL)
                .build()
            tm.registerPhoneAccount(account)
        } catch (e: Throwable) {
            SipNative.appendLog("[telecom] registerPhoneAccount failed: ${e.message}")
        }
    }

    @SuppressLint("MissingPermission")
    fun reportOutgoingCall(context: Context, callId: Int, target: String, displayName: String) {
        if (callId < 0 || connections.containsKey(callId) || !pendingCalls.add(callId)) return
        try {
            registerPhoneAccount(context)
            val tm = context.getSystemService(TelecomManager::class.java) ?: run {
                pendingCalls.remove(callId)
                return
            }
            val handle = getHandle(context)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !tm.isOutgoingCallPermitted(handle)) {
                pendingCalls.remove(callId)
                SipNative.appendLog("[telecom] Outgoing self-managed call not permitted")
                return
            }
            val uri = Uri.fromParts(PhoneAccount.SCHEME_SIP, cleanSipPart(target), null)
            val callExtras = Bundle().apply {
                putInt(EXTRA_CALL_ID, callId)
                putString(EXTRA_DISPLAY_NAME, displayName)
            }
            val extras = Bundle().apply {
                putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle)
                putParcelable(TelecomManager.EXTRA_OUTGOING_CALL_EXTRAS, callExtras)
            }
            tm.placeCall(uri, extras)
        } catch (e: Throwable) {
            pendingCalls.remove(callId)
            SipNative.appendLog("[telecom] placeCall error: ${e.message}")
        }
    }

    fun reportIncomingCall(context: Context, callId: Int, remoteUri: String, displayName: String) {
        if (callId < 0 || connections.containsKey(callId) || !pendingCalls.add(callId)) return
        try {
            registerPhoneAccount(context)
            val tm = context.getSystemService(TelecomManager::class.java) ?: run {
                pendingCalls.remove(callId)
                return
            }
            val handle = getHandle(context)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !tm.isIncomingCallPermitted(handle)) {
                pendingCalls.remove(callId)
                SipNative.appendLog("[telecom] Incoming self-managed call not permitted")
                return
            }
            val extras = Bundle().apply {
                putInt(EXTRA_CALL_ID, callId)
                putString(EXTRA_DISPLAY_NAME, displayName)
                putParcelable(
                    TelecomManager.EXTRA_INCOMING_CALL_ADDRESS,
                    Uri.fromParts(PhoneAccount.SCHEME_SIP, cleanSipPart(remoteUri), null)
                )
            }
            tm.addNewIncomingCall(handle, extras)
        } catch (e: Throwable) {
            pendingCalls.remove(callId)
            SipNative.appendLog("[telecom] addNewIncomingCall error: ${e.message}")
        }
    }

    internal fun attachConnection(callId: Int, conn: SipConnection) {
        pendingCalls.remove(callId)
        if (callId >= 0) {
            connections[callId] = conn
        }
    }

    internal fun clearPending(callId: Int) {
        pendingCalls.remove(callId)
    }

    internal fun detachConnection(callId: Int) {
        pendingCalls.remove(callId)
        connections.remove(callId)
    }

    fun onCallActive(callId: Int) {
        try {
            val conn = connections[callId] ?: return
            if (conn.state != Connection.STATE_ACTIVE) {
                conn.setActive()
            }
        } catch (_: Throwable) {
        }
    }

    fun onCallEnded(callId: Int, cause: Int = DisconnectCause.LOCAL) {
        pendingCalls.remove(callId)
        try {
            val conn = connections.remove(callId) ?: return
            if (conn.state != Connection.STATE_DISCONNECTED) {
                conn.setDisconnected(DisconnectCause(cause))
                conn.destroy()
            }
        } catch (_: Throwable) {
        }
    }

    @Suppress("DEPRECATION")
    fun setSpeakerRoute(callId: Int, speaker: Boolean): Boolean {
        val conn = connections[callId] ?: return false
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val route = if (speaker) CallAudioState.ROUTE_SPEAKER else CallAudioState.ROUTE_EARPIECE
                conn.setAudioRoute(route)
                true
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        }
    }
}
