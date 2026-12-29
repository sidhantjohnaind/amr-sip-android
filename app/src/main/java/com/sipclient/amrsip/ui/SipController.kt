package com.sipclient.amrsip.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.CallLog
import android.provider.ContactsContract
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.telecom.DisconnectCause
import android.util.Base64
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.sipclient.amrsip.service.SipForegroundService
import com.sipclient.amrsip.sip.SipNative
import com.sipclient.amrsip.tailscale.TailscaleManager
import com.sipclient.amrsip.telecom.SipTelecomManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class SipAccount(
    val id: String = UUID.randomUUID().toString(),
    val label: String = "Primary",
    val serverHost: String = "",
    val serverPort: Int = 5061,
    val username: String = "100",
    val password: String = "1234",
    val useTailscale: Boolean = true,
    val enabled: Boolean = true,
    val priority: Int = 1,
    val pjsipAccId: Int = -1
)

enum class TailscaleAuthMode {
    DEVICE_LOGIN,
    AUTH_KEY
}

data class TailscaleConfig(
    val hostname: String = "amr-sip-android",
    val authMode: TailscaleAuthMode = TailscaleAuthMode.DEVICE_LOGIN,
    val authKey: String = ""
)

data class ContactEntry(
    val name: String,
    val number: String,
    val starred: Boolean = false,
    val photoUri: String = ""
)

data class CallLogEntry(
    val id: String = UUID.randomUUID().toString(),
    val number: String,
    val displayName: String,
    val direction: String, // "OUTGOING", "INCOMING", "MISSED"
    val timestampMs: Long,
    val durationSec: Int,
    val accountLabel: String,
    val codec: String,
    val source: String = "SIP" // "SIP" or "Phone"
)

class SipController private constructor(private val context: Context) {
    companion object {
        @Volatile
        private var instance: SipController? = null

        fun getInstance(context: Context): SipController {
            return instance ?: synchronized(this) {
                instance ?: SipController(context.applicationContext).also { instance = it }
            }
        }
    }

    private val prefs = context.getSharedPreferences("amr_sip_prefs", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val regMutex = Mutex()
    private val tsMutex = Mutex()
    private val audioLock = Any()
    private val favLock = Any()
    private val callGeneration = AtomicInteger(0)
    private val callInFlight = AtomicBoolean(false)

    private val _accounts = MutableStateFlow(loadAccounts())
    val accounts: StateFlow<List<SipAccount>> = _accounts.asStateFlow()

    private val _activeAccountId = MutableStateFlow(
        prefs.getString("activeAccountId", "") ?: ""
    )
    val activeAccountId: StateFlow<String> = _activeAccountId.asStateFlow()

    @Volatile
    private var manualSelectedAccountId: String = ""

    private val _tsConfig = MutableStateFlow(loadTsConfig())
    val tsConfig: StateFlow<TailscaleConfig> = _tsConfig.asStateFlow()

    private val _contacts = MutableStateFlow<List<ContactEntry>>(emptyList())
    val contacts: StateFlow<List<ContactEntry>> = _contacts.asStateFlow()

    private val _favoriteNumbers = MutableStateFlow(loadFavoriteNumbers())
    val favoriteNumbers: StateFlow<Set<String>> = _favoriteNumbers.asStateFlow()

    private val _hasContactsPermission = MutableStateFlow(checkPerm(Manifest.permission.READ_CONTACTS))
    val hasContactsPermission: StateFlow<Boolean> = _hasContactsPermission.asStateFlow()

    private val _hasCallLogPermission = MutableStateFlow(checkPerm(Manifest.permission.READ_CALL_LOG))
    val hasCallLogPermission: StateFlow<Boolean> = _hasCallLogPermission.asStateFlow()

    private val sipOnlyLogs = MutableStateFlow(loadSipCallLogs())
    private val phoneOnlyLogs = MutableStateFlow<List<CallLogEntry>>(emptyList())

    private val _callLogs = MutableStateFlow(sipOnlyLogs.value)
    val callLogs: StateFlow<List<CallLogEntry>> = _callLogs.asStateFlow()

    private val _muted = MutableStateFlow(false)
    val muted: StateFlow<Boolean> = _muted.asStateFlow()

    private val _speaker = MutableStateFlow(false)
    val speaker: StateFlow<Boolean> = _speaker.asStateFlow()

    private val _systemCallMode = MutableStateFlow(prefs.getBoolean("system_call_mode", true))
    val systemCallMode: StateFlow<Boolean> = _systemCallMode.asStateFlow()

    private val _autoFailover = MutableStateFlow(prefs.getBoolean("auto_failover_priority", true))
    val autoFailover: StateFlow<Boolean> = _autoFailover.asStateFlow()

    private val _keepAliveService = MutableStateFlow(prefs.getBoolean("keep_alive_service", false))
    val keepAliveService: StateFlow<Boolean> = _keepAliveService.asStateFlow()

    private var activeFocusRequest: AudioFocusRequest? = null
    private var activeRingtone: Ringtone? = null
    private var ringbackToneGen: ToneGenerator? = null

    private var trackedCallId: Int = -1
    private var trackedDirection: String = "OUTGOING"
    private var trackedNumber: String = ""
    private var trackedAccountLabel: String = ""
    private var trackedCodec: String = ""
    private var trackedConfirmedAtMs: Long = 0L
    private var trackedStartedAtMs: Long = 0L
    @Volatile
    private var lastHangupWasLocal: Boolean = false

    init {
        if (_activeAccountId.value.isBlank() && _accounts.value.isNotEmpty()) {
            setActiveAccountInternal(_accounts.value.first().id)
        }
        if (_systemCallMode.value) {
            SipTelecomManager.registerPhoneAccount(context)
        }
        SipTelecomManager.setOnAnswerListener { callId ->
            stopRinging()
            if (_systemCallMode.value) {
                requestCallAudioFocus()
            }
            setAudioModeInCall(true)
            SipNative.appendLog("[telecom] Answered callId=$callId")
        }
        observeCallHistory()
        observePriorityFailover()
        observeMuteEvents()
        observeTailscaleAutoConnect()
    }

    private fun observeTailscaleAutoConnect() {
        scope.launch {
            var wasConnected = false
            TailscaleManager.state.collect { ts ->
                val nowConnected = ts.isConnected
                if (nowConnected && !wasConnected) {
                    val pendingTs = _accounts.value.filter {
                        it.enabled && it.useTailscale && it.serverHost.isNotBlank() && it.pjsipAccId < 0
                    }
                    if (pendingTs.isNotEmpty()) {
                        SipNative.appendLog("[tsnet] Connected (${ts.ip}); registering ${pendingTs.size} Tailscale account(s)")
                        regMutex.withLock {
                            if (!SipNative.ensureInit(localSipPort = 15061, rtpStartPort = 40000, logLevel = 3)) {
                                SipNative.appendLog("[tsnet] PJSIP init failed; cannot register Tailscale accounts")
                                return@withLock
                            }
                            pendingTs.forEach { acc ->
                                val latest = _accounts.value.find { it.id == acc.id } ?: return@forEach
                                if (latest.enabled && latest.useTailscale && latest.serverHost.isNotBlank() && latest.pjsipAccId < 0) {
                                    registerOneInternal(latest)
                                }
                            }
                        }
                    }
                }
                wasConnected = nowConnected
            }
        }
    }

    private fun observeMuteEvents() {
        scope.launch {
            SipNative.muteEvents.collect { isMuted ->
                if (isMuted != null) {
                    _muted.value = isMuted
                }
            }
        }
    }

    fun setSystemCallMode(enabled: Boolean) {
        _systemCallMode.value = enabled
        prefs.edit().putBoolean("system_call_mode", enabled).apply()
        if (enabled) {
            SipTelecomManager.registerPhoneAccount(context)
        }
    }

    fun setAutoFailover(enabled: Boolean) {
        _autoFailover.value = enabled
        if (enabled) {
            manualSelectedAccountId = ""
        }
        prefs.edit().putBoolean("auto_failover_priority", enabled).apply()
    }

    fun setKeepAliveService(enabled: Boolean) {
        _keepAliveService.value = enabled
        prefs.edit().putBoolean("keep_alive_service", enabled).apply()
        if (enabled) {
            SipForegroundService.start(context)
        } else if (SipNative.callState.value.callId < 0) {
            SipForegroundService.stop(context)
        }
    }

    private fun observePriorityFailover() {
        scope.launch {
            combine(_accounts, SipNative.regStates, _autoFailover) { accs, regs, failover ->
                Triple(accs, regs, failover)
            }.collect { (accs, regs, failover) ->
                if (!failover || accs.isEmpty()) return@collect
                val sortedEnabled = accs.filter { it.enabled }.sortedBy { it.priority }
                val bestRegistered = sortedEnabled.firstOrNull {
                    it.pjsipAccId >= 0 && regs[it.pjsipAccId]?.registered == true
                } ?: return@collect

                val currentActive = accs.find { it.id == _activeAccountId.value }
                val currentIsReg = currentActive != null &&
                    currentActive.enabled &&
                    currentActive.pjsipAccId >= 0 &&
                    regs[currentActive.pjsipAccId]?.registered == true

                // Respect a user's manual selection while that account stays registered.
                if (currentIsReg && manualSelectedAccountId == currentActive?.id) {
                    return@collect
                }
                if (!currentIsReg && manualSelectedAccountId == currentActive?.id) {
                    manualSelectedAccountId = ""
                }

                // Switch if current active is unreachable/unregistered, OR if a higher-priority account recovered.
                if (!currentIsReg || bestRegistered.priority < currentActive.priority) {
                    if (_activeAccountId.value != bestRegistered.id) {
                        setActiveAccountInternal(bestRegistered.id)
                        SipNative.appendLog(
                            "[failover] Active account -> #${bestRegistered.priority} '${bestRegistered.label}'"
                        )
                    }
                }
            }
        }
    }

    private fun checkPerm(perm: String): Boolean =
        ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED

    private fun loadFavoriteNumbers(): Set<String> =
        prefs.getStringSet("favorite_numbers", emptySet())?.toSet() ?: emptySet()

    private fun loadDismissedSysFavorites(): Set<String> =
        prefs.getStringSet("dismissed_sys_favorites", emptySet())?.toSet() ?: emptySet()

    private fun normalizePhone(raw: String): String =
        raw.replace("[\\s()-]+".toRegex(), "").trim()

    fun toggleFavorite(number: String) {
        val norm = normalizePhone(number)
        if (norm.isBlank()) return
        val next = synchronized(favLock) {
            val s = _favoriteNumbers.value.toMutableSet()
            val dismissed = loadDismissedSysFavorites().toMutableSet()
            if (!s.add(norm)) {
                s.remove(norm)
                dismissed.add(norm)
            } else {
                dismissed.remove(norm)
            }
            val immutable = s.toSet()
            _favoriteNumbers.value = immutable
            prefs.edit()
                .putStringSet("favorite_numbers", immutable)
                .putStringSet("dismissed_sys_favorites", dismissed)
                .apply()
            immutable
        }
        _contacts.update { list ->
            list.map {
                if (normalizePhone(it.number) == norm) it.copy(starred = next.contains(norm)) else it
            }
        }
    }

    private fun mergeCallLogs() {
        _callLogs.value = (sipOnlyLogs.value + phoneOnlyLogs.value)
            .sortedByDescending { it.timestampMs }
            .take(150)
    }

    private fun finalizeTrackedCall(endedId: Int, localHangup: Boolean, resetRelays: Boolean) {
        stopRinging()
        stopRingback()
        val now = System.currentTimeMillis()
        val durSec = if (trackedConfirmedAtMs > 0L) ((now - trackedConfirmedAtMs) / 1000L).toInt() else 0
        val finalDir = if (trackedDirection == "INCOMING" && trackedConfirmedAtMs == 0L) "MISSED" else trackedDirection
        val cause = when {
            finalDir == "MISSED" && !localHangup -> DisconnectCause.MISSED
            localHangup -> DisconnectCause.LOCAL
            else -> DisconnectCause.REMOTE
        }
        if (_systemCallMode.value) {
            SipTelecomManager.onCallEnded(endedId, cause)
        }
        if (resetRelays) {
            TailscaleManager.resetCallRelays()
        }
        val display = resolveContactName(trackedNumber)
        val entry = CallLogEntry(
            number = trackedNumber.ifBlank { "Unknown" },
            displayName = display,
            direction = finalDir,
            timestampMs = trackedStartedAtMs,
            durationSec = durSec,
            accountLabel = trackedAccountLabel,
            codec = trackedCodec,
            source = "SIP"
        )
        val updated = (listOf(entry) + sipOnlyLogs.value).take(100)
        sipOnlyLogs.value = updated
        saveSipCallLogs(updated)
        mergeCallLogs()
        trackedCallId = -1
        trackedConfirmedAtMs = 0L
        trackedCodec = ""
    }

    private fun observeCallHistory() {
        scope.launch {
            SipNative.callState.collect { st ->
                if (st.callId >= 0) {
                    if (trackedCallId != st.callId) {
                        if (trackedCallId >= 0) {
                            finalizeTrackedCall(trackedCallId, localHangup = false, resetRelays = false)
                        }
                        callGeneration.incrementAndGet()
                        lastHangupWasLocal = false
                        trackedCallId = st.callId
                        trackedStartedAtMs = System.currentTimeMillis()
                        trackedConfirmedAtMs = 0L
                        trackedDirection = if (st.stateCode == 2) "INCOMING" else "OUTGOING"
                        trackedNumber = extractNumberFromUri(st.remoteUri)
                        trackedAccountLabel = _accounts.value.find { it.pjsipAccId == st.accId }?.label ?: "SIP"
                        trackedCodec = st.codec

                        val displayName = resolveContactName(trackedNumber).ifBlank { trackedNumber }
                        if (_systemCallMode.value) {
                            SipForegroundService.start(context)
                            requestCallAudioFocus()
                            if (st.stateCode == 2) {
                                audioManager.mode = AudioManager.MODE_RINGTONE
                                startRinging()
                                SipTelecomManager.reportIncomingCall(context, st.callId, trackedNumber, displayName)
                            } else {
                                setAudioModeInCall(true)
                                SipTelecomManager.reportOutgoingCall(context, st.callId, trackedNumber, displayName)
                            }
                        }
                    }
                    if (st.codec.isNotEmpty()) {
                        trackedCodec = st.codec
                        stopRingback()
                    }
                    // Outgoing ringback tone while dialing / 180 Ringing (before RTP media becomes active)
                    if (trackedDirection == "OUTGOING" &&
                        (st.stateCode == 1 || st.stateCode == 3 || st.stateCode == 4) &&
                        st.codec.isEmpty()
                    ) {
                        startRingback()
                    }
                    if (st.stateCode == 5 && trackedConfirmedAtMs == 0L) {
                        trackedConfirmedAtMs = System.currentTimeMillis()
                        stopRinging()
                        stopRingback()
                        setAudioModeInCall(true)
                        if (_systemCallMode.value) {
                            SipTelecomManager.onCallActive(st.callId)
                        }
                    }
                } else if (trackedCallId >= 0) {
                    val endedId = trackedCallId
                    val wasLocal = lastHangupWasLocal
                    lastHangupWasLocal = false
                    finalizeTrackedCall(endedId, localHangup = wasLocal, resetRelays = true)
                    playClosingToneAndResetAudio(callGeneration.get())
                }
            }
        }
    }

    private fun extractNumberFromUri(uri: String): String {
        val m = Regex("sips?:([^@>;\\s]+)", RegexOption.IGNORE_CASE).find(uri)
        return m?.groupValues?.getOrNull(1) ?: uri
    }

    private fun resolveContactName(number: String): String {
        if (number.isBlank()) return ""
        val norm = number.filter { it.isDigit() }.takeLast(10)
        if (norm.isEmpty()) return ""
        return _contacts.value.firstOrNull {
            it.number.filter { ch -> ch.isDigit() }.takeLast(10) == norm
        }?.name ?: ""
    }

    fun loadContacts() {
        val granted = checkPerm(Manifest.permission.READ_CONTACTS)
        _hasContactsPermission.value = granted
        if (!granted) return

        scope.launch {
            val sysFavs = mutableSetOf<String>()
            val list = mutableListOf<ContactEntry>()
            val seen = HashSet<String>()
            try {
                context.contentResolver.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    arrayOf(
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER,
                        ContactsContract.CommonDataKinds.Phone.STARRED,
                        ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
                        ContactsContract.CommonDataKinds.Phone.PHOTO_URI
                    ),
                    null,
                    null,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
                )?.use { cursor ->
                    val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                    val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                    val starIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.STARRED)
                    val thumbIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI)
                    val photoIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.PHOTO_URI)
                    while (cursor.moveToNext()) {
                        val name = if (nameIdx >= 0) cursor.getString(nameIdx) ?: "" else ""
                        val rawNum = if (numIdx >= 0) cursor.getString(numIdx) ?: "" else ""
                        val num = normalizePhone(rawNum)
                        val sysStar = starIdx >= 0 && cursor.getInt(starIdx) == 1
                        val thumb = if (thumbIdx >= 0) cursor.getString(thumbIdx).orEmpty() else ""
                        val full = if (photoIdx >= 0) cursor.getString(photoIdx).orEmpty() else ""
                        if (num.isNotBlank() && seen.add("$name|$num")) {
                            if (sysStar) sysFavs.add(num)
                            list.add(
                                ContactEntry(
                                    name = name.ifBlank { num },
                                    number = num,
                                    starred = false,
                                    photoUri = thumb.ifBlank { full }
                                )
                            )
                        }
                    }
                }
            } catch (_: Exception) {
            }
            val mergedFavs = synchronized(favLock) {
                val dismissed = loadDismissedSysFavorites()
                val combined = _favoriteNumbers.value + (sysFavs - dismissed)
                _favoriteNumbers.value = combined
                prefs.edit().putStringSet("favorite_numbers", combined).apply()
                combined
            }
            _contacts.value = list.map { it.copy(starred = mergedFavs.contains(normalizePhone(it.number))) }
        }
    }

    fun loadPhoneCallLogs() {
        val granted = checkPerm(Manifest.permission.READ_CALL_LOG)
        _hasCallLogPermission.value = granted
        if (!granted) return

        scope.launch {
            val list = mutableListOf<CallLogEntry>()
            try {
                context.contentResolver.query(
                    CallLog.Calls.CONTENT_URI,
                    arrayOf(
                        CallLog.Calls.NUMBER,
                        CallLog.Calls.CACHED_NAME,
                        CallLog.Calls.TYPE,
                        CallLog.Calls.DATE,
                        CallLog.Calls.DURATION
                    ),
                    null,
                    null,
                    CallLog.Calls.DATE + " DESC"
                )?.use { cursor ->
                    val numIdx = cursor.getColumnIndex(CallLog.Calls.NUMBER)
                    val nameIdx = cursor.getColumnIndex(CallLog.Calls.CACHED_NAME)
                    val typeIdx = cursor.getColumnIndex(CallLog.Calls.TYPE)
                    val dateIdx = cursor.getColumnIndex(CallLog.Calls.DATE)
                    val durIdx = cursor.getColumnIndex(CallLog.Calls.DURATION)
                    var count = 0
                    while (cursor.moveToNext() && count < 100) {
                        val num = if (numIdx >= 0) cursor.getString(numIdx) ?: "" else ""
                        val cachedName = if (nameIdx >= 0) cursor.getString(nameIdx) ?: "" else ""
                        val type = if (typeIdx >= 0) cursor.getInt(typeIdx) else CallLog.Calls.OUTGOING_TYPE
                        val date = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L
                        val dur = if (durIdx >= 0) cursor.getInt(durIdx) else 0
                        val dir = when (type) {
                            CallLog.Calls.INCOMING_TYPE -> "INCOMING"
                            CallLog.Calls.MISSED_TYPE, CallLog.Calls.REJECTED_TYPE -> "MISSED"
                            else -> "OUTGOING"
                        }
                        if (num.isNotBlank()) {
                            list.add(
                                CallLogEntry(
                                    id = "phone_${date}_$count",
                                    number = num,
                                    displayName = cachedName.ifBlank { resolveContactName(num) },
                                    direction = dir,
                                    timestampMs = date,
                                    durationSec = dur,
                                    accountLabel = "Phone",
                                    codec = "",
                                    source = "Phone"
                                )
                            )
                            count++
                        }
                    }
                }
            } catch (_: Exception) {
            }
            phoneOnlyLogs.value = list
            mergeCallLogs()
        }
    }

    fun clearCallLogs() {
        sipOnlyLogs.value = emptyList()
        prefs.edit().remove("call_logs_json").apply()
        mergeCallLogs()
    }

    private fun loadSipCallLogs(): List<CallLogEntry> {
        val raw = prefs.getString("call_logs_json", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                CallLogEntry(
                    id = o.optString("id", UUID.randomUUID().toString()),
                    number = o.optString("number", ""),
                    displayName = o.optString("displayName", ""),
                    direction = o.optString("direction", "OUTGOING"),
                    timestampMs = o.optLong("timestampMs", 0L),
                    durationSec = o.optInt("durationSec", 0),
                    accountLabel = o.optString("accountLabel", ""),
                    codec = o.optString("codec", ""),
                    source = "SIP"
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveSipCallLogs(list: List<CallLogEntry>) {
        val arr = JSONArray()
        list.forEach { e ->
            arr.put(
                JSONObject().apply {
                    put("id", e.id)
                    put("number", e.number)
                    put("displayName", e.displayName)
                    put("direction", e.direction)
                    put("timestampMs", e.timestampMs)
                    put("durationSec", e.durationSec)
                    put("accountLabel", e.accountLabel)
                    put("codec", e.codec)
                }
            )
        }
        prefs.edit().putString("call_logs_json", arr.toString()).apply()
    }

    private fun loadTsConfig(): TailscaleConfig {
        val rawAuthKey = prefs.getString("tsAuthKey", "") ?: ""
        val authKey = decryptSecret(rawAuthKey)
        val savedMode = prefs.getString("tsAuthMode", null)
        val authMode = when (savedMode) {
            TailscaleAuthMode.DEVICE_LOGIN.name -> TailscaleAuthMode.DEVICE_LOGIN
            TailscaleAuthMode.AUTH_KEY.name -> TailscaleAuthMode.AUTH_KEY
            else -> if (authKey.isNotBlank()) TailscaleAuthMode.AUTH_KEY else TailscaleAuthMode.DEVICE_LOGIN
        }
        return TailscaleConfig(
            hostname = prefs.getString("tsHostname", "amr-sip-android") ?: "amr-sip-android",
            authMode = authMode,
            authKey = authKey
        )
    }

    private fun loadAccounts(): List<SipAccount> {
        val raw = prefs.getString("accounts_json", null)
        if (!raw.isNullOrBlank()) {
            return try {
                val arr = JSONArray(raw)
                List(arr.length()) { i ->
                    val o = arr.getJSONObject(i)
                    SipAccount(
                        id = o.optString("id", UUID.randomUUID().toString()),
                        label = o.optString("label", "Account ${i + 1}"),
                        serverHost = o.optString("serverHost", ""),
                        serverPort = o.optInt("serverPort", 5061).coerceIn(1, 65535),
                        username = o.optString("username", "100"),
                        password = decryptSecret(o.optString("password", "1234")),
                        useTailscale = o.optBoolean("useTailscale", true),
                        enabled = o.optBoolean("enabled", true),
                        priority = o.optInt("priority", i + 1).coerceAtLeast(1)
                    )
                }.sortedBy { it.priority }
            } catch (_: Exception) {
                emptyList()
            }
        }
        val legacyHost = prefs.getString("serverHost", "") ?: ""
        if (legacyHost.isNotBlank()) {
            return listOf(
                SipAccount(
                    label = "JioFiber B2BUA",
                    serverHost = legacyHost,
                    serverPort = prefs.getInt("serverPort", 5061).coerceIn(1, 65535),
                    username = prefs.getString("username", "100") ?: "100",
                    password = decryptSecret(prefs.getString("password", "1234") ?: "1234"),
                    useTailscale = prefs.getBoolean("useTailscale", true),
                    enabled = true,
                    priority = 1
                )
            )
        }
        return listOf(SipAccount(label = "JioFiber Home", priority = 1))
    }

    private fun saveAccounts(list: List<SipAccount>) {
        val arr = JSONArray()
        list.forEach { acc ->
            arr.put(
                JSONObject().apply {
                    put("id", acc.id)
                    put("label", acc.label)
                    put("serverHost", acc.serverHost)
                    put("serverPort", acc.serverPort)
                    put("username", acc.username)
                    put("password", encryptSecret(acc.password))
                    put("useTailscale", acc.useTailscale)
                    put("enabled", acc.enabled)
                    put("priority", acc.priority)
                }
            )
        }
        prefs.edit().putString("accounts_json", arr.toString()).apply()
    }

    private fun normalizePriorities(list: List<SipAccount>): List<SipAccount> =
        list.mapIndexed { idx, acc -> acc.copy(priority = idx + 1) }

    fun moveAccountPriority(accountId: String, delta: Int) {
        val sorted = _accounts.value.sortedBy { it.priority }.toMutableList()
        val idx = sorted.indexOfFirst { it.id == accountId }
        if (idx < 0) return
        val newIdx = (idx + delta).coerceIn(0, sorted.lastIndex)
        if (newIdx == idx) return
        val item = sorted.removeAt(idx)
        sorted.add(newIdx, item)
        val normalized = normalizePriorities(sorted)
        _accounts.value = normalized
        saveAccounts(normalized)
    }

    fun updateTailscaleConfig(cfg: TailscaleConfig) {
        _tsConfig.value = cfg
        prefs.edit()
            .putString("tsHostname", cfg.hostname)
            .putString("tsAuthMode", cfg.authMode.name)
            .putString("tsAuthKey", encryptSecret(cfg.authKey))
            .apply()
    }

    private fun getOrCreateKeystoreKey(): SecretKey? {
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val alias = "amr_sip_secrets_v1"
            (ks.getKey(alias, null) as? SecretKey) ?: run {
                val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                kg.init(
                    KeyGenParameterSpec.Builder(
                        alias,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build()
                )
                kg.generateKey()
            }
        } catch (e: Throwable) {
            SipNative.appendLog("[crypto] Keystore error: ${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }

    private fun encryptSecret(plain: String): String {
        if (plain.isEmpty() || plain.startsWith("enc:")) return plain
        val key = getOrCreateKeystoreKey() ?: run {
            SipNative.appendLog("[crypto] No Keystore key; storing secret unencrypted")
            return plain
        }
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            "enc:" + Base64.encodeToString(iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(ct, Base64.NO_WRAP)
        } catch (e: Throwable) {
            SipNative.appendLog("[crypto] Encrypt failed: ${e.javaClass.simpleName}: ${e.message}")
            plain
        }
    }

    private fun decryptSecret(stored: String): String {
        if (!stored.startsWith("enc:")) return stored
        val parts = stored.removePrefix("enc:").split(":", limit = 2)
        if (parts.size != 2) {
            SipNative.appendLog("[crypto] Corrupt encrypted secret format")
            return ""
        }
        val key = getOrCreateKeystoreKey() ?: return ""
        return try {
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ct = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (e: Throwable) {
            SipNative.appendLog("[crypto] Decrypt failed: ${e.javaClass.simpleName}: ${e.message}")
            ""
        }
    }

    fun setActiveAccount(accountId: String) {
        manualSelectedAccountId = accountId
        setActiveAccountInternal(accountId)
    }

    private fun setActiveAccountInternal(accountId: String) {
        _activeAccountId.value = accountId
        prefs.edit().putString("activeAccountId", accountId).apply()
    }

    fun addOrUpdateAccount(account: SipAccount) {
        val sanitized = account.copy(
            serverHost = account.serverHost.trim(),
            serverPort = account.serverPort.coerceIn(1, 65535),
            username = account.username.trim(),
            priority = account.priority.coerceAtLeast(1)
        )
        val current = _accounts.value.sortedBy { it.priority }.toMutableList()
        val existingIdx = current.indexOfFirst { it.id == sanitized.id }
        val targetEntry = if (existingIdx >= 0) {
            val prevAccId = current[existingIdx].pjsipAccId
            current.removeAt(existingIdx)
            sanitized.copy(pjsipAccId = prevAccId)
        } else {
            sanitized
        }
        val insertIdx = (targetEntry.priority - 1).coerceIn(0, current.size)
        current.add(insertIdx, targetEntry)
        val normalized = normalizePriorities(current)
        _accounts.value = normalized
        saveAccounts(normalized)
        if (_activeAccountId.value.isBlank()) {
            setActiveAccountInternal(targetEntry.id)
        }
        if (targetEntry.enabled && targetEntry.serverHost.isNotBlank()) {
            connectSingleAccount(targetEntry.id)
        }
    }

    fun deleteAccount(accountId: String) {
        val current = _accounts.value
        val target = current.find { it.id == accountId }
        if (target != null && target.pjsipAccId >= 0) {
            scope.launch {
                regMutex.withLock {
                    SipNative.removeAccount(target.pjsipAccId)
                }
            }
        }
        val remaining = normalizePriorities(current.filterNot { it.id == accountId }.sortedBy { it.priority })
        _accounts.value = remaining
        saveAccounts(remaining)
        if (_activeAccountId.value == accountId) {
            manualSelectedAccountId = ""
            setActiveAccountInternal(remaining.firstOrNull()?.id ?: "")
        }
    }

    fun toggleAccountEnabled(accountId: String, enabled: Boolean) {
        val updated = _accounts.value.map {
            if (it.id == accountId) it.copy(enabled = enabled) else it
        }
        _accounts.value = updated
        saveAccounts(updated)
        if (enabled) {
            connectSingleAccount(accountId)
        } else {
            val acc = updated.find { it.id == accountId }
            if (acc != null && acc.pjsipAccId >= 0) {
                scope.launch {
                    regMutex.withLock {
                        SipNative.removeAccount(acc.pjsipAccId)
                        setPjsipAccId(accountId, -1)
                    }
                }
            }
        }
    }

    fun startTailscale() {
        val cfg = _tsConfig.value
        if (_keepAliveService.value) {
            SipForegroundService.start(context)
        }
        val effectiveAuthKey = if (cfg.authMode == TailscaleAuthMode.AUTH_KEY) cfg.authKey else ""
        scope.launch {
            tsMutex.withLock {
                unregisterTailscaleAccounts()
                TailscaleManager.start(context, cfg.hostname.trim().ifBlank { "amr-sip-android" }, effectiveAuthKey)
            }
        }
    }

    fun stopTailscale() {
        scope.launch {
            tsMutex.withLock {
                unregisterTailscaleAccounts()
                TailscaleManager.stop()
            }
        }
    }

    fun resetTailscaleDevice() {
        scope.launch {
            tsMutex.withLock {
                unregisterTailscaleAccounts()
                TailscaleManager.resetDevice(context)
            }
        }
    }

    private suspend fun unregisterTailscaleAccounts() {
        regMutex.withLock {
            val tsAccs = _accounts.value.filter { it.useTailscale && it.pjsipAccId >= 0 }
            tsAccs.forEach { acc ->
                SipNative.removeAccount(acc.pjsipAccId)
                setPjsipAccId(acc.id, -1)
            }
        }
    }

    fun connectAllEnabled() {
        val list = _accounts.value.filter { it.enabled && it.serverHost.isNotBlank() }
        if (list.isEmpty()) {
            SipNative.appendLog("[ui] No enabled accounts with a server host configured")
            return
        }
        if (_keepAliveService.value) {
            SipForegroundService.start(context)
        }
        scope.launch {
            regMutex.withLock {
                if (!SipNative.ensureInit(localSipPort = 15061, rtpStartPort = 40000, logLevel = 3)) {
                    SipNative.appendLog("[ui] PJSIP init failed; cannot connect accounts")
                    return@withLock
                }
                list.forEach { acc ->
                    val latest = _accounts.value.find { it.id == acc.id } ?: return@forEach
                    if (latest.enabled && latest.serverHost.isNotBlank()) {
                        registerOneInternal(latest)
                    }
                }
            }
        }
    }

    private fun connectSingleAccount(accountId: String) {
        val acc = _accounts.value.find { it.id == accountId } ?: return
        if (!acc.enabled || acc.serverHost.isBlank()) return
        if (_keepAliveService.value) {
            SipForegroundService.start(context)
        }
        scope.launch {
            regMutex.withLock {
                val latest = _accounts.value.find { it.id == accountId } ?: return@withLock
                if (!latest.enabled || latest.serverHost.isBlank()) return@withLock
                if (!SipNative.ensureInit(localSipPort = 15061, rtpStartPort = 40000, logLevel = 3)) {
                    SipNative.appendLog("[ui] PJSIP init failed; cannot connect '${latest.label}'")
                    return@withLock
                }
                registerOneInternal(latest)
            }
        }
    }

    private fun registerOneInternal(acc: SipAccount) {
        if (acc.pjsipAccId >= 0) {
            SipNative.removeAccount(acc.pjsipAccId)
            setPjsipAccId(acc.id, -1)
        }
        var proxyHost = ""
        var proxyPort = 0
        if (acc.useTailscale) {
            if (!TailscaleManager.state.value.isConnected) {
                SipNative.appendLog("[ui] '${acc.label}': Tailscale ON but not connected yet")
                return
            }
            val relayPort = TailscaleManager.startSipRelay(acc.serverHost.trim(), acc.serverPort, 15061)
            if (relayPort <= 0) {
                SipNative.appendLog("[ui] '${acc.label}': Failed to start Tailscale relay")
                return
            }
            proxyHost = "127.0.0.1"
            proxyPort = relayPort
        }
        val newAccId = SipNative.registerAccount(
            serverHost = acc.serverHost.trim(),
            serverPort = acc.serverPort,
            username = acc.username.trim(),
            password = acc.password,
            proxyHost = proxyHost,
            proxyPort = proxyPort
        )
        setPjsipAccId(acc.id, newAccId)
    }

    private fun setPjsipAccId(accountId: String, pjsipAccId: Int) {
        _accounts.update { list ->
            list.map { if (it.id == accountId) it.copy(pjsipAccId = pjsipAccId) else it }
        }
    }

    fun disconnectAll() {
        scope.launch {
            regMutex.withLock {
                SipNative.shutdown()
                TailscaleManager.stopSipRelay()
                _accounts.update { list -> list.map { it.copy(pjsipAccId = -1) } }
            }
        }
        SipForegroundService.stop(context)
    }

    fun makeCall(target: String): Boolean {
        val raw = target.trim()
        if (raw.isBlank()) return false
        if (SipNative.callState.value.callId >= 0 || !callInFlight.compareAndSet(false, true)) {
            return false
        }
        val cleaned = if (raw.startsWith("sip:", ignoreCase = true) || raw.startsWith("sips:", ignoreCase = true)) {
            raw
        } else {
            raw.replace("[\\s()-]+".toRegex(), "")
        }
        val regs = SipNative.regStates.value
        val sortedEnabled = _accounts.value.filter { it.enabled }.sortedBy { it.priority }
        val active = _accounts.value.find { it.id == _activeAccountId.value }
        val activeRegistered = active != null && active.pjsipAccId >= 0 && regs[active.pjsipAccId]?.registered == true

        val targetAcc = when {
            activeRegistered -> active!!
            _autoFailover.value -> sortedEnabled.firstOrNull {
                it.pjsipAccId >= 0 && regs[it.pjsipAccId]?.registered == true
            } ?: sortedEnabled.firstOrNull { it.pjsipAccId >= 0 }
            else -> if (active != null && active.pjsipAccId >= 0) active else null
        }
        if (targetAcc == null) {
            callInFlight.set(false)
            val msg = if (active?.serverHost.isNullOrBlank()) {
                "Configure a SIP server in Settings ⚙️ first"
            } else {
                "All SIP accounts are offline — tap Connect"
            }
            SipNative.appendLog("[ui] $msg")
            showToast(msg)
            return false
        }
        if (active != null && targetAcc.id != active.id) {
            setActiveAccountInternal(targetAcc.id)
            showToast("Failover to #${targetAcc.priority} ${targetAcc.label}")
        }
        scope.launch {
            try {
                // Enter VoIP communication mode before PJSIP opens the OpenSL ES stream.
                setAudioModeInCall(true)
                val callId = SipNative.makeCall(targetAcc.pjsipAccId, cleaned)
                if (callId < 0) {
                    if (SipNative.callState.value.callId < 0) {
                        setAudioModeInCall(false)
                    }
                    SipNative.appendLog("[ui] Failed to place call to $cleaned")
                    showToast("Call failed for $cleaned")
                }
            } finally {
                callInFlight.set(false)
            }
        }
        return true
    }

    private fun showToast(msg: String) {
        scope.launch(Dispatchers.Main) {
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }

    fun answerCall(callId: Int) {
        stopRinging()
        if (_systemCallMode.value) {
            requestCallAudioFocus()
        }
        setAudioModeInCall(true)
        scope.launch {
            SipNative.answerCall(callId)
            if (_systemCallMode.value) {
                SipTelecomManager.onCallActive(callId)
            }
        }
    }

    fun hangupCall(callId: Int) {
        lastHangupWasLocal = true
        stopRinging()
        stopRingback()
        scope.launch {
            SipNative.hangupCall(callId)
            if (_systemCallMode.value) {
                SipTelecomManager.onCallEnded(callId, DisconnectCause.LOCAL)
            }
        }
        _muted.value = false
        _speaker.value = false
        if (trackedCallId < 0) {
            abandonCallAudioFocus()
            setAudioModeInCall(false)
        }
    }

    fun toggleMute() {
        val next = !_muted.value
        _muted.value = next
        SipNative.setMute(next)
    }

    fun toggleSpeaker() {
        val next = !_speaker.value
        _speaker.value = next
        if (_systemCallMode.value && trackedCallId >= 0) {
            SipTelecomManager.setSpeakerRoute(trackedCallId, next)
        }
        // Always apply routing from our own PID (the MODE_IN_COMMUNICATION owner),
        // because Android 12+ AudioDeviceBroker ignores Telecom's setSpeakerphoneOn().
        applySpeakerRoute(next)
    }

    private fun applySpeakerRoute(speakerOn: Boolean) {
        synchronized(audioLock) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    if (speakerOn) {
                        val spk = audioManager.availableCommunicationDevices
                            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                        if (spk != null) {
                            val ok = audioManager.setCommunicationDevice(spk)
                            SipNative.appendLog("[audio] setCommunicationDevice(SPEAKER) ok=$ok")
                        } else {
                            @Suppress("DEPRECATION")
                            audioManager.isSpeakerphoneOn = true
                        }
                    } else {
                        val ear = audioManager.availableCommunicationDevices
                            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
                        if (ear != null) {
                            val ok = audioManager.setCommunicationDevice(ear)
                            SipNative.appendLog("[audio] setCommunicationDevice(EARPIECE) ok=$ok")
                        } else {
                            audioManager.clearCommunicationDevice()
                        }
                    }
                } else {
                    @Suppress("DEPRECATION")
                    audioManager.isSpeakerphoneOn = speakerOn
                }
            } catch (e: Throwable) {
                SipNative.appendLog("[audio] Speaker route error: ${e.message}")
            }
        }
    }

    fun sendDtmf(callId: Int, digit: String) {
        scope.launch { SipNative.sendDtmf(callId, digit) }
    }

    private fun requestCallAudioFocus() {
        synchronized(audioLock) {
            if (activeFocusRequest != null) return
            try {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(attrs)
                    .setWillPauseWhenDucked(true)
                    .setOnAudioFocusChangeListener { }
                    .build()
                activeFocusRequest = req
                audioManager.requestAudioFocus(req)
            } catch (_: Throwable) {
            }
        }
    }

    private fun abandonCallAudioFocus() {
        synchronized(audioLock) {
            try {
                activeFocusRequest?.let { req ->
                    audioManager.abandonAudioFocusRequest(req)
                    activeFocusRequest = null
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun startRingback() {
        synchronized(audioLock) {
            if (ringbackToneGen != null) return
            try {
                val tg = ToneGenerator(AudioManager.STREAM_VOICE_CALL, 85)
                tg.startTone(ToneGenerator.TONE_SUP_RINGTONE)
                ringbackToneGen = tg
            } catch (_: Exception) {
            }
        }
    }

    private fun stopRingback() {
        synchronized(audioLock) {
            try {
                ringbackToneGen?.stopTone()
                ringbackToneGen?.release()
            } catch (_: Exception) {
            }
            ringbackToneGen = null
        }
    }

    private fun playClosingToneAndResetAudio(gen: Int) {
        scope.launch {
            var tg: ToneGenerator? = null
            try {
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                tg = ToneGenerator(AudioManager.STREAM_VOICE_CALL, 85)
                tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 320)
                delay(360)
            } catch (_: Throwable) {
            } finally {
                try {
                    tg?.stopTone()
                    tg?.release()
                } catch (_: Throwable) {
                }
                // Do not clobber audio focus/mode if a new call started during the closing tone.
                if (callGeneration.get() == gen && SipNative.callState.value.callId < 0) {
                    abandonCallAudioFocus()
                    setAudioModeInCall(false)
                }
            }
        }
    }

    private fun startRinging() {
        val ringerMode = audioManager.ringerMode
        if (ringerMode == AudioManager.RINGER_MODE_NORMAL) {
            synchronized(audioLock) {
                try {
                    if (activeRingtone == null) {
                        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                        val rt = RingtoneManager.getRingtone(context, uri)
                        rt?.audioAttributes = AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            rt?.isLooping = true
                        }
                        activeRingtone = rt
                    }
                    activeRingtone?.play()
                } catch (_: Exception) {
                }
            }
        }
        if (ringerMode == AudioManager.RINGER_MODE_NORMAL || ringerMode == AudioManager.RINGER_MODE_VIBRATE) {
            try {
                val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
                } else {
                    @Suppress("DEPRECATION")
                    context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                }
                vib.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 600), 0))
            } catch (_: Exception) {
            }
        }
    }

    private fun stopRinging() {
        synchronized(audioLock) {
            try {
                activeRingtone?.stop()
            } catch (_: Exception) {
            }
            // Recreate Ringtone on next incoming call to avoid silent replay on some OEMs (One UI).
            activeRingtone = null
        }
        try {
            val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            vib.cancel()
        } catch (_: Exception) {
        }
    }

    private fun setAudioModeInCall(inCall: Boolean) {
        synchronized(audioLock) {
            audioManager.mode = if (inCall) AudioManager.MODE_IN_COMMUNICATION else AudioManager.MODE_NORMAL
            if (inCall) {
                if (audioManager.isMicrophoneMute) {
                    SipNative.appendLog("[audio] Clearing system microphone mute")
                    audioManager.isMicrophoneMute = false
                }
            } else {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    try {
                        audioManager.clearCommunicationDevice()
                    } catch (_: Throwable) {
                    }
                }
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = false
            }
        }
    }
}
