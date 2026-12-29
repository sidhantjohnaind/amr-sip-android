package com.sipclient.amrsip.sip

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class SipRegState(
    val registered: Boolean = false,
    val code: Int = 0,
    val reason: String = "Disconnected"
)

data class SipCallState(
    val accId: Int = -1,
    val callId: Int = -1,
    val stateCode: Int = 0, // 0=NULL, 1=CALLING, 2=INCOMING, 3=EARLY, 4=CONNECTING, 5=CONFIRMED, 6=DISCONNECTED
    val stateText: String = "IDLE",
    val remoteUri: String = "",
    val codec: String = ""
)

object SipNative {
    @Volatile
    private var libLoaded = false

    init {
        libLoaded = try {
            System.loadLibrary("amrsip")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    private val initLock = Any()

    private val _regStates = MutableStateFlow<Map<Int, SipRegState>>(emptyMap())
    val regStates: StateFlow<Map<Int, SipRegState>> = _regStates.asStateFlow()

    private val _callState = MutableStateFlow(SipCallState())
    val callState: StateFlow<SipCallState> = _callState.asStateFlow()

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private val _muteEvents = MutableStateFlow<Boolean?>(null)
    val muteEvents: StateFlow<Boolean?> = _muteEvents.asStateFlow()

    @Volatile
    private var initialized = false

    fun ensureInit(localSipPort: Int = 15061, rtpStartPort: Int = 40000, logLevel: Int = 3): Boolean {
        if (!libLoaded) {
            appendLog("[sip] Native library libamrsip.so failed to load")
            return false
        }
        synchronized(initLock) {
            if (initialized) return true
            initialized = nativeInit(localSipPort, rtpStartPort, logLevel)
            return initialized
        }
    }

    fun registerAccount(
        serverHost: String,
        serverPort: Int,
        username: String,
        password: String,
        proxyHost: String = "",
        proxyPort: Int = 0
    ): Int {
        if (!ensureInit()) return -1
        return nativeRegisterAccount(serverHost, serverPort, username, password, proxyHost, proxyPort)
    }

    fun removeAccount(accId: Int) {
        if (accId < 0) return
        synchronized(initLock) {
            if (initialized) {
                nativeRemoveAccount(accId)
                _regStates.update { it - accId }
            }
        }
    }

    fun makeCall(accId: Int, target: String): Int =
        if (accId < 0) -1 else synchronized(initLock) {
            if (initialized) nativeMakeCall(accId, target) else -1
        }

    fun answerCall(callId: Int) {
        synchronized(initLock) { if (initialized) nativeAnswerCall(callId) }
    }
    fun hangupCall(callId: Int = -1) {
        synchronized(initLock) { if (initialized) nativeHangupCall(callId) }
    }
    fun setMute(muted: Boolean) {
        synchronized(initLock) {
            if (initialized) {
                nativeSetMute(muted)
                _muteEvents.value = muted
            }
        }
    }
    fun sendDtmf(callId: Int, digit: String) {
        synchronized(initLock) { if (initialized) nativeSendDtmf(callId, digit) }
    }

    fun shutdown() {
        synchronized(initLock) {
            if (initialized) {
                nativeShutdown()
                initialized = false
                _regStates.value = emptyMap()
                _callState.value = SipCallState()
                _muteEvents.value = null
            }
        }
    }

    fun appendLog(msg: String) {
        Log.i("AmrSip", msg)
        _logs.update { (it + msg).takeLast(250) }
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    // Called from C++ JNI
    @Suppress("unused")
    fun onNativeRegState(accId: Int, registered: Boolean, code: Int, reason: String) {
        _regStates.update { it + (accId to SipRegState(registered, code, reason)) }
    }

    @Suppress("unused")
    fun onNativeCallState(
        accId: Int,
        callId: Int,
        stateCode: Int,
        stateText: String,
        remoteUri: String,
        codec: String
    ) {
        if (stateCode == 6) {
            _callState.update { cur -> if (cur.callId == callId || cur.callId < 0) SipCallState() else cur }
        } else {
            _callState.update { cur ->
                val prevCodec = if (cur.callId == callId) cur.codec else ""
                SipCallState(
                    accId = accId,
                    callId = callId,
                    stateCode = stateCode,
                    stateText = stateText,
                    remoteUri = remoteUri,
                    codec = codec.ifEmpty { prevCodec }
                )
            }
        }
    }

    @Suppress("unused")
    fun onNativeIncomingCall(accId: Int, callId: Int, remoteUri: String) {
        _callState.update { cur ->
            if (cur.callId >= 0 && cur.callId != callId) cur
            else SipCallState(
                accId = accId,
                callId = callId,
                stateCode = 2,
                stateText = "INCOMING",
                remoteUri = remoteUri,
                codec = ""
            )
        }
    }

    @Suppress("unused")
    fun onNativeLog(message: String) {
        appendLog(message)
    }

    private external fun nativeInit(localSipPort: Int, rtpStartPort: Int, logLevel: Int): Boolean
    private external fun nativeRegisterAccount(
        serverHost: String,
        serverPort: Int,
        username: String,
        password: String,
        proxyHost: String,
        proxyPort: Int
    ): Int
    private external fun nativeRemoveAccount(accId: Int)
    private external fun nativeMakeCall(accId: Int, target: String): Int
    private external fun nativeAnswerCall(callId: Int)
    private external fun nativeHangupCall(callId: Int)
    private external fun nativeSetMute(muted: Boolean)
    private external fun nativeSendDtmf(callId: Int, digit: String)
    private external fun nativeShutdown()
}
