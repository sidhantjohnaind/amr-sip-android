package com.sipclient.amrsip.telecom

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.telecom.CallAudioState
import android.telecom.Connection
import android.telecom.ConnectionRequest
import android.telecom.ConnectionService
import android.telecom.DisconnectCause
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import com.sipclient.amrsip.MainActivity
import com.sipclient.amrsip.sip.SipNative
import com.sipclient.amrsip.ui.SipController

class SipConnectionService : ConnectionService() {

    override fun onCreateOutgoingConnection(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest?
    ): Connection {
        val extras = request?.extras
        val callId = extras?.getInt(SipTelecomManager.EXTRA_CALL_ID, -1) ?: -1
        val name = extras?.getString(SipTelecomManager.EXTRA_DISPLAY_NAME) ?: "SIP Call"
        val conn = SipConnection(applicationContext, callId).apply {
            setAddress(request?.address ?: Uri.fromParts("sip", name, null), TelecomManager.PRESENTATION_ALLOWED)
            setCallerDisplayName(name, TelecomManager.PRESENTATION_ALLOWED)
            setDialing()
        }
        SipTelecomManager.attachConnection(callId, conn)
        return conn
    }

    override fun onCreateIncomingConnection(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest?
    ): Connection {
        val extras = request?.extras
        val callId = extras?.getInt(SipTelecomManager.EXTRA_CALL_ID, -1) ?: -1
        val name = extras?.getString(SipTelecomManager.EXTRA_DISPLAY_NAME) ?: "Incoming SIP Call"
        val addr = request?.address ?: Uri.fromParts("sip", name, null)
        val conn = SipConnection(applicationContext, callId).apply {
            setAddress(addr, TelecomManager.PRESENTATION_ALLOWED)
            setCallerDisplayName(name, TelecomManager.PRESENTATION_ALLOWED)
            setRinging()
        }
        SipTelecomManager.attachConnection(callId, conn)
        return conn
    }

    override fun onCreateIncomingConnectionFailed(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest?
    ) {
        val callId = request?.extras?.getInt(SipTelecomManager.EXTRA_CALL_ID, -1) ?: -1
        SipTelecomManager.clearPending(callId)
        SipNative.appendLog("[telecom] onCreateIncomingConnectionFailed callId=$callId")
    }

    override fun onCreateOutgoingConnectionFailed(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest?
    ) {
        val callId = request?.extras?.getInt(SipTelecomManager.EXTRA_CALL_ID, -1) ?: -1
        SipTelecomManager.clearPending(callId)
        SipNative.appendLog("[telecom] onCreateOutgoingConnectionFailed callId=$callId")
    }
}

class SipConnection(
    private val appContext: android.content.Context,
    private val callId: Int
) : Connection() {

    private var lastTelecomMuted: Boolean? = null

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            connectionProperties = PROPERTY_SELF_MANAGED
        }
        audioModeIsVoip = true
        connectionCapabilities = CAPABILITY_MUTE
    }

    override fun onShowIncomingCallUi() {
        val intent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        try {
            appContext.startActivity(intent)
        } catch (_: Exception) {
        }
    }

    override fun onAnswer() {
        SipTelecomManager.notifyAnswered(callId)
        SipNative.answerCall(callId)
        setActive()
    }

    override fun onReject() {
        SipTelecomManager.detachConnection(callId)
        setDisconnected(DisconnectCause(DisconnectCause.REJECTED))
        destroy()
        SipController.getInstance(appContext).hangupCall(callId)
    }

    override fun onDisconnect() {
        SipTelecomManager.detachConnection(callId)
        setDisconnected(DisconnectCause(DisconnectCause.LOCAL))
        destroy()
        SipController.getInstance(appContext).hangupCall(callId)
    }

    override fun onAbort() {
        SipTelecomManager.detachConnection(callId)
        setDisconnected(DisconnectCause(DisconnectCause.CANCELED))
        destroy()
        SipController.getInstance(appContext).hangupCall(callId)
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onCallAudioStateChanged(state: CallAudioState?) {
        if (state != null) {
            SipNative.appendLog("[telecom] audioState muted=${state.isMuted} route=${state.route}")
            if (state.isMuted != lastTelecomMuted) {
                lastTelecomMuted = state.isMuted
                SipNative.setMute(state.isMuted)
            }
        }
    }
}
