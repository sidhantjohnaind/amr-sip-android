#include <jni.h>
#include <android/log.h>
#include <pjsua-lib/pjsua.h>
#include <pj/string.h>
#include <atomic>
#include <map>
#include <mutex>
#include <string>
#include <cstring>

#define TAG "AmrSipJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

struct AccountTarget {
    std::string host;
    int port;
};

static JavaVM* g_jvm = nullptr;
static std::mutex g_cb_mutex;
static jobject g_callback = nullptr;
static jmethodID g_onRegState = nullptr;
static jmethodID g_onCallState = nullptr;
static jmethodID g_onIncomingCall = nullptr;
static jmethodID g_onLog = nullptr;

static std::mutex g_mutex;
static bool g_initialized = false;
static pjsua_transport_id g_udp_tp = PJSUA_INVALID_ID;
static int g_rtp_start_port = 40000;
static int g_next_rtp_offset = 0;
static std::atomic<bool> g_muted{false};
static std::atomic<pjsua_call_id> g_active_call{PJSUA_INVALID_ID};
static std::map<pjsua_acc_id, AccountTarget> g_accounts;

class JniEnvGuard {
public:
    JniEnvGuard() : env_(nullptr), attached_(false) {
        if (!g_jvm) return;
        int status = g_jvm->GetEnv(reinterpret_cast<void**>(&env_), JNI_VERSION_1_6);
        if (status == JNI_EDETACHED) {
            if (g_jvm->AttachCurrentThread(&env_, nullptr) == JNI_OK) {
                attached_ = true;
            }
        }
    }
    ~JniEnvGuard() {
        if (attached_ && g_jvm) {
            g_jvm->DetachCurrentThread();
        }
    }
    JNIEnv* get() const { return env_; }
private:
    JNIEnv* env_;
    bool attached_;
};

static void clearPendingException(JNIEnv* env) {
    if (env && env->ExceptionCheck()) {
        env->ExceptionDescribe();
        env->ExceptionClear();
    }
}

static bool ensurePjThread() {
    if (pj_thread_is_registered()) return true;
    static thread_local pj_thread_desc desc;
    static thread_local pj_thread_t* thread = nullptr;
    return pj_thread_register("jni_caller", desc, &thread) == PJ_SUCCESS;
}

static std::string sanitizeUtf8(const std::string& in) {
    std::string out;
    out.reserve(in.size());
    size_t i = 0;
    while (i < in.size()) {
        unsigned char c = static_cast<unsigned char>(in[i]);
        if (c == 0) {
            out.push_back('?');
            ++i;
        } else if (c < 0x80) {
            out.push_back(static_cast<char>(c));
            ++i;
        } else if ((c & 0xE0) == 0xC0 && i + 1 < in.size() &&
                   (static_cast<unsigned char>(in[i + 1]) & 0xC0) == 0x80 &&
                   c >= 0xC2) {
            out.append(in, i, 2);
            i += 2;
        } else if ((c & 0xF0) == 0xE0 && i + 2 < in.size() &&
                   (static_cast<unsigned char>(in[i + 1]) & 0xC0) == 0x80 &&
                   (static_cast<unsigned char>(in[i + 2]) & 0xC0) == 0x80) {
            out.append(in, i, 3);
            i += 3;
        } else if ((c & 0xF8) == 0xF0 && i + 3 < in.size() &&
                   c <= 0xF4 &&
                   (static_cast<unsigned char>(in[i + 1]) & 0xC0) == 0x80 &&
                   (static_cast<unsigned char>(in[i + 2]) & 0xC0) == 0x80 &&
                   (static_cast<unsigned char>(in[i + 3]) & 0xC0) == 0x80) {
            out.push_back('?');
            i += 4;
        } else {
            out.push_back('?');
            ++i;
        }
    }
    return out;
}

static jstring newSafeJString(JNIEnv* env, const std::string& s) {
    std::string safe = sanitizeUtf8(s);
    return env->NewStringUTF(safe.c_str());
}

static std::string pjStatusStr(pj_status_t st) {
    char buf[128] = {0};
    pj_strerror(st, buf, sizeof(buf));
    return std::string(buf);
}

static std::string redactSipAuth(const std::string& s) {
    auto pos = s.find("Authorization:");
    if (pos == std::string::npos) pos = s.find("Proxy-Authorization:");
    if (pos == std::string::npos) return s;
    auto lineEnd = s.find('\n', pos);
    if (lineEnd == std::string::npos) {
        return s.substr(0, pos) + "Authorization: <redacted>";
    }
    return s.substr(0, pos) + "Authorization: <redacted>" + s.substr(lineEnd);
}

static void emitLog(const std::string& msg) {
    std::lock_guard<std::mutex> lock(g_cb_mutex);
    if (!g_callback || !g_onLog) return;
    JniEnvGuard guard;
    JNIEnv* env = guard.get();
    if (!env) return;
    jstring jmsg = newSafeJString(env, msg);
    if (!jmsg) {
        clearPendingException(env);
        return;
    }
    env->CallVoidMethod(g_callback, g_onLog, jmsg);
    clearPendingException(env);
    env->DeleteLocalRef(jmsg);
}

static void pjLogCb(int level, const char* data, int len) {
    (void)level;
    if (!data || len <= 0) return;
    std::string s(data, static_cast<size_t>(len));
    while (!s.empty() && (s.back() == '\n' || s.back() == '\r')) {
        s.pop_back();
    }
    s = redactSipAuth(s);
    LOGI("%s", sanitizeUtf8(s).c_str());
    emitLog(s);
}

static std::string pjStrToStd(const pj_str_t& s) {
    if (!s.ptr || s.slen <= 0) return "";
    return std::string(s.ptr, static_cast<size_t>(s.slen));
}

static std::string getCallCodecName(pjsua_call_id call_id) {
    pjsua_stream_info si;
    if (pjsua_call_get_stream_info(call_id, 0, &si) == PJ_SUCCESS &&
        si.type == PJMEDIA_TYPE_AUDIO) {
        return pjStrToStd(si.info.aud.fmt.encoding_name) + "/" +
               std::to_string(si.info.aud.fmt.clock_rate);
    }
    return "";
}

static void onRegState2(pjsua_acc_id acc_id, pjsua_reg_info* info) {
    bool registered = false;
    int code = 0;
    std::string reason = "Unknown";
    if (info && info->cbparam) {
        code = info->cbparam->code;
        reason = pjStrToStd(info->cbparam->reason);
        registered = (info->cbparam->status == PJ_SUCCESS && code >= 200 && code < 300 &&
                      info->cbparam->expiration > 0);
    }
    std::lock_guard<std::mutex> lock(g_cb_mutex);
    if (!g_callback || !g_onRegState) return;
    JniEnvGuard guard;
    JNIEnv* env = guard.get();
    if (!env) return;
    jstring jreason = newSafeJString(env, reason);
    if (!jreason) {
        clearPendingException(env);
        return;
    }
    env->CallVoidMethod(g_callback, g_onRegState, static_cast<jint>(acc_id),
                        static_cast<jboolean>(registered), static_cast<jint>(code), jreason);
    clearPendingException(env);
    env->DeleteLocalRef(jreason);
}

static void dispatchCallState(pjsua_acc_id acc_id, pjsua_call_id call_id, int state_code,
                              const std::string& stateText, const std::string& remoteUri,
                              const std::string& codec) {
    std::lock_guard<std::mutex> lock(g_cb_mutex);
    if (!g_callback || !g_onCallState) return;
    JniEnvGuard guard;
    JNIEnv* env = guard.get();
    if (!env) return;
    jstring jstate = newSafeJString(env, stateText);
    jstring jremote = newSafeJString(env, remoteUri);
    jstring jcodec = newSafeJString(env, codec);
    if (jstate && jremote && jcodec) {
        env->CallVoidMethod(g_callback, g_onCallState, static_cast<jint>(acc_id),
                            static_cast<jint>(call_id), static_cast<jint>(state_code),
                            jstate, jremote, jcodec);
        clearPendingException(env);
    } else {
        clearPendingException(env);
    }
    if (jstate) env->DeleteLocalRef(jstate);
    if (jremote) env->DeleteLocalRef(jremote);
    if (jcodec) env->DeleteLocalRef(jcodec);
}

static void logCallStats(pjsua_call_id call_id, const char* when) {
    pjsua_call_info ci;
    if (pjsua_call_get_info(call_id, &ci) != PJ_SUCCESS) return;
    pjsua_stream_stat st;
    if (pjsua_call_get_stream_stat(call_id, 0, &st) == PJ_SUCCESS) {
        unsigned mic_tx = 0, mic_rx = 0, call_tx = 0, call_rx = 0;
        if (ci.conf_slot >= 0) {
            pjsua_conf_get_signal_level(0, &mic_tx, &mic_rx);
            pjsua_conf_get_signal_level(ci.conf_slot, &call_tx, &call_rx);
        }
        int cap_dev = -99, play_dev = -99;
        pjsua_get_snd_dev(&cap_dev, &play_dev);
        emitLog(std::string("[sip] STATS(") + when + ") dir=" + std::to_string(ci.media_cnt > 0 ? (int)ci.media[0].dir : -1) +
                " tx_pkt=" + std::to_string(st.rtcp.tx.pkt) +
                " tx_bytes=" + std::to_string(st.rtcp.tx.bytes) +
                " rx_pkt=" + std::to_string(st.rtcp.rx.pkt) +
                " rx_bytes=" + std::to_string(st.rtcp.rx.bytes) +
                " muted=" + std::to_string(g_muted.load() ? 1 : 0) +
                " mic_lvl=" + std::to_string(mic_tx) + "/" + std::to_string(mic_rx) +
                " slot_lvl=" + std::to_string(call_tx) + "/" + std::to_string(call_rx) +
                " snd=" + std::to_string(cap_dev) + "/" + std::to_string(play_dev));
    }
}

static void onCallState(pjsua_call_id call_id, pjsip_event* e) {
    (void)e;
    pjsua_call_info ci;
    if (pjsua_call_get_info(call_id, &ci) != PJ_SUCCESS) return;

    std::string stateText = pjStrToStd(ci.state_text);
    std::string remoteUri = pjStrToStd(ci.remote_info);
    std::string codec = (ci.state == PJSIP_INV_STATE_CONFIRMED) ? getCallCodecName(call_id) : "";

    pjsua_call_id cur = g_active_call.load();
    if (ci.state == PJSIP_INV_STATE_DISCONNECTED) {
        logCallStats(call_id, "DISCONNECTED");
        if (cur == call_id) {
            g_active_call.store(PJSUA_INVALID_ID);
            g_muted.store(false);
        } else {
            // Secondary / busy call disconnected; do not clear active call UI.
            return;
        }
    } else if (cur == PJSUA_INVALID_ID || cur == call_id) {
        g_active_call.store(call_id);
    } else {
        // Ignore state updates for a rejected secondary call.
        return;
    }

    dispatchCallState(ci.acc_id, call_id, static_cast<int>(ci.state), stateText, remoteUri, codec);
}

static void onIncomingCall(pjsua_acc_id acc_id, pjsua_call_id call_id, pjsip_rx_data* rdata) {
    (void)rdata;
    pjsua_call_info ci;
    if (pjsua_call_get_info(call_id, &ci) != PJ_SUCCESS) return;

    pjsua_call_id expected = PJSUA_INVALID_ID;
    if (!g_active_call.compare_exchange_strong(expected, call_id)) {
        // Already in a call: reject secondary call with 486 Busy Here instead of clobbering UI/audio.
        pjsua_call_answer(call_id, 486, nullptr, nullptr);
        emitLog("[sip] Rejected second incoming call with 486 Busy Here");
        return;
    }

    pjsua_call_answer(call_id, 180, nullptr, nullptr);

    std::string remoteUri = pjStrToStd(ci.remote_info);
    std::lock_guard<std::mutex> lock(g_cb_mutex);
    if (!g_callback || !g_onIncomingCall) return;
    JniEnvGuard guard;
    JNIEnv* env = guard.get();
    if (!env) return;
    jstring jremote = newSafeJString(env, remoteUri);
    if (!jremote) {
        clearPendingException(env);
        return;
    }
    env->CallVoidMethod(g_callback, g_onIncomingCall, static_cast<jint>(acc_id),
                        static_cast<jint>(call_id), jremote);
    clearPendingException(env);
    env->DeleteLocalRef(jremote);
}

static void clearCallbacksLocked(JNIEnv* env) {
    std::lock_guard<std::mutex> cbLock(g_cb_mutex);
    if (g_callback && env) {
        env->DeleteGlobalRef(g_callback);
    }
    g_callback = nullptr;
    g_onRegState = nullptr;
    g_onCallState = nullptr;
    g_onIncomingCall = nullptr;
    g_onLog = nullptr;
}

static void onCallMediaState(pjsua_call_id call_id) {
    pjsua_call_info ci;
    if (pjsua_call_get_info(call_id, &ci) != PJ_SUCCESS) return;
    if (ci.conf_slot < 0) return;

    if (ci.media_status == PJSUA_CALL_MEDIA_ACTIVE) {
        pj_status_t st_rx = pjsua_conf_connect(ci.conf_slot, 0);
        pj_status_t st_tx = PJ_SUCCESS;
        if (!g_muted.load()) {
            st_tx = pjsua_conf_connect(0, ci.conf_slot);
            pjsua_conf_adjust_tx_level(0, 1.0f);
            pjsua_conf_adjust_rx_level(ci.conf_slot, 1.0f);
        }
        std::string codec = getCallCodecName(call_id);
        emitLog("[sip] Media active slot=" + std::to_string(ci.conf_slot) +
                " codec=" + codec +
                " rx_st=" + std::to_string(st_rx) +
                " tx_st=" + std::to_string(st_tx) +
                " muted=" + std::to_string(g_muted.load() ? 1 : 0));
        logCallStats(call_id, "MEDIA_ACTIVE");

        if (g_active_call.load() == call_id) {
            dispatchCallState(ci.acc_id, call_id, static_cast<int>(ci.state),
                              pjStrToStd(ci.state_text), pjStrToStd(ci.remote_info), codec);
        }
    } else if (ci.media_status == PJSUA_CALL_MEDIA_LOCAL_HOLD ||
               ci.media_status == PJSUA_CALL_MEDIA_REMOTE_HOLD) {
        pjsua_conf_disconnect(ci.conf_slot, 0);
        pjsua_conf_disconnect(0, ci.conf_slot);
    }
}

static void configureAmrCodecPriority() {
    pjsua_codec_info codecs[32];
    unsigned count = 32;
    if (pjsua_enum_codecs(codecs, &count) != PJ_SUCCESS) return;

    for (unsigned i = 0; i < count; ++i) {
        std::string id = pjStrToStd(codecs[i].codec_id);
        pj_uint8_t prio = 0;
        if (id.find("AMR-WB") != std::string::npos) {
            prio = PJMEDIA_CODEC_PRIO_HIGHEST;
        } else if (id.find("AMR/8000") != std::string::npos) {
            prio = PJMEDIA_CODEC_PRIO_HIGHEST - 1;
        } else if (id.find("PCMA/8000") != std::string::npos) {
            prio = PJMEDIA_CODEC_PRIO_NORMAL;
        } else if (id.find("PCMU/8000") != std::string::npos) {
            prio = PJMEDIA_CODEC_PRIO_NORMAL - 1;
        }
        pjsua_codec_set_priority(&codecs[i].codec_id, prio);
        emitLog("[sip] Codec " + id + " priority=" + std::to_string(prio));
    }
}

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_sipclient_amrsip_sip_SipNative_nativeInit(
    JNIEnv* env, jobject thiz, jint localSipPort, jint rtpStartPort, jint logLevel) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_jvm) env->GetJavaVM(&g_jvm);
    if (g_initialized) return JNI_TRUE;

    {
        std::lock_guard<std::mutex> cbLock(g_cb_mutex);
        if (g_callback) {
            env->DeleteGlobalRef(g_callback);
            g_callback = nullptr;
        }
        g_callback = env->NewGlobalRef(thiz);
        jclass cls = env->GetObjectClass(thiz);
        g_onRegState = env->GetMethodID(cls, "onNativeRegState", "(IZILjava/lang/String;)V");
        g_onCallState = env->GetMethodID(cls, "onNativeCallState", "(IIILjava/lang/String;Ljava/lang/String;Ljava/lang/String;)V");
        g_onIncomingCall = env->GetMethodID(cls, "onNativeIncomingCall", "(IILjava/lang/String;)V");
        g_onLog = env->GetMethodID(cls, "onNativeLog", "(Ljava/lang/String;)V");
        env->DeleteLocalRef(cls);
    }

    if (pjsua_create() != PJ_SUCCESS) {
        LOGE("pjsua_create failed");
        clearCallbacksLocked(env);
        return JNI_FALSE;
    }

    pjsua_config cfg;
    pjsua_config_default(&cfg);
    cfg.max_calls = 8;
    cfg.cb.on_reg_state2 = &onRegState2;
    cfg.cb.on_call_state = &onCallState;
    cfg.cb.on_incoming_call = &onIncomingCall;
    cfg.cb.on_call_media_state = &onCallMediaState;

    pjsua_logging_config log_cfg;
    pjsua_logging_config_default(&log_cfg);
    log_cfg.level = static_cast<unsigned>(logLevel);
    log_cfg.console_level = static_cast<unsigned>(logLevel);
    log_cfg.cb = &pjLogCb;

    pjsua_media_config med_cfg;
    pjsua_media_config_default(&med_cfg);
    med_cfg.clock_rate = 8000;
    // Match 8 kHz AMR-NB/G.711 natively (avoids resampling issues and matched working RX path).
    med_cfg.snd_clock_rate = 8000;
    // Disable PJSIP's fallback half-duplex echo_suppress (no Speex/WebRTC AEC compiled in);
    // OpenSL ES SL_ANDROID_RECORDING_PRESET_VOICE_COMMUNICATION provides Android HAL AEC.
    med_cfg.ec_tail_len = 0;
    med_cfg.no_vad = PJ_TRUE;

    if (pjsua_init(&cfg, &log_cfg, &med_cfg) != PJ_SUCCESS) {
        pjsua_destroy();
        clearCallbacksLocked(env);
        return JNI_FALSE;
    }

    pjsua_transport_config tp_cfg;
    pjsua_transport_config_default(&tp_cfg);
    tp_cfg.port = static_cast<unsigned>(localSipPort);

    if (pjsua_transport_create(PJSIP_TRANSPORT_UDP, &tp_cfg, &g_udp_tp) != PJ_SUCCESS) {
        pjsua_destroy();
        g_udp_tp = PJSUA_INVALID_ID;
        clearCallbacksLocked(env);
        return JNI_FALSE;
    }

    g_rtp_start_port = rtpStartPort;
    g_next_rtp_offset = 0;
    g_muted.store(false);
    g_active_call.store(PJSUA_INVALID_ID);

    if (pjsua_start() != PJ_SUCCESS) {
        pjsua_destroy();
        g_udp_tp = PJSUA_INVALID_ID;
        clearCallbacksLocked(env);
        return JNI_FALSE;
    }

    configureAmrCodecPriority();
    g_initialized = true;
    emitLog("[sip] PJSIP + OpenCORE AMR-NB initialized on port " + std::to_string(localSipPort));
    return JNI_TRUE;
}

JNIEXPORT jint JNICALL
Java_com_sipclient_amrsip_sip_SipNative_nativeRegisterAccount(
    JNIEnv* env, jobject thiz,
    jstring jServerHost, jint serverPort,
    jstring jUsername, jstring jPassword,
    jstring jProxyHost, jint proxyPort) {
    (void)thiz;
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_initialized) return -1;
    if (!ensurePjThread()) return -1;
    if (serverPort < 1 || serverPort > 65535) return -1;

    const char* cHost = env->GetStringUTFChars(jServerHost, nullptr);
    const char* cUser = env->GetStringUTFChars(jUsername, nullptr);
    const char* cPass = env->GetStringUTFChars(jPassword, nullptr);
    const char* cProxy = env->GetStringUTFChars(jProxyHost, nullptr);

    std::string host = cHost ? cHost : "";
    std::string user = cUser ? cUser : "100";
    std::string pass = cPass ? cPass : "1234";
    std::string proxy = cProxy ? cProxy : "";

    env->ReleaseStringUTFChars(jServerHost, cHost);
    env->ReleaseStringUTFChars(jUsername, cUser);
    env->ReleaseStringUTFChars(jPassword, cPass);
    env->ReleaseStringUTFChars(jProxyHost, cProxy);

    if (host.empty()) return -1;
    std::string uriHost = (host.find(':') != std::string::npos && host.front() != '[')
        ? ("[" + host + "]")
        : host;

    std::string idUri = "sip:" + user + "@" + uriHost + ":" + std::to_string(serverPort);
    std::string regUri = "sip:" + uriHost + ":" + std::to_string(serverPort);
    std::string proxyUri = (proxy.empty() || proxyPort < 1 || proxyPort > 65535)
        ? ""
        : ("sip:" + proxy + ":" + std::to_string(proxyPort) + ";lr");

    pjsua_acc_config acc_cfg;
    pjsua_acc_config_default(&acc_cfg);
    acc_cfg.id = pj_str(const_cast<char*>(idUri.c_str()));
    acc_cfg.reg_uri = pj_str(const_cast<char*>(regUri.c_str()));
    acc_cfg.cred_count = 1;
    acc_cfg.cred_info[0].realm = pj_str(const_cast<char*>("*"));
    acc_cfg.cred_info[0].scheme = pj_str(const_cast<char*>("digest"));
    acc_cfg.cred_info[0].username = pj_str(const_cast<char*>(user.c_str()));
    acc_cfg.cred_info[0].data_type = PJSIP_CRED_DATA_PLAIN_PASSWD;
    acc_cfg.cred_info[0].data = pj_str(const_cast<char*>(pass.c_str()));
    acc_cfg.reg_timeout = 120;
    // Keep NAT / Wi-Fi / Tailscale UDP bindings alive for incoming calls.
    acc_cfg.ka_interval = 15;

    // Assign a distinct RTP port range per account to prevent parallel account collisions.
    int rtpPort = g_rtp_start_port + (g_next_rtp_offset % 1000);
    g_next_rtp_offset += 20;
    acc_cfg.rtp_cfg.port = static_cast<unsigned>(rtpPort);

    if (!proxyUri.empty()) {
        acc_cfg.proxy_cnt = 1;
        acc_cfg.proxy[0] = pj_str(const_cast<char*>(proxyUri.c_str()));
        acc_cfg.allow_contact_rewrite = PJ_FALSE;
    }

    pjsua_acc_id acc_id = PJSUA_INVALID_ID;
    pj_status_t st = pjsua_acc_add(&acc_cfg, PJ_FALSE, &acc_id);
    if (st != PJ_SUCCESS) {
        emitLog("[sip] pjsua_acc_add failed for " + idUri + ": " + pjStatusStr(st));
        return -1;
    }
    g_accounts[acc_id] = AccountTarget{uriHost, serverPort};
    emitLog("[sip] Added account #" + std::to_string(acc_id) + " -> " + idUri + " (RTP " + std::to_string(rtpPort) + ")");
    return static_cast<jint>(acc_id);
}

JNIEXPORT void JNICALL
Java_com_sipclient_amrsip_sip_SipNative_nativeRemoveAccount(JNIEnv* env, jobject thiz, jint accId) {
    (void)env; (void)thiz;
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_initialized || accId < 0) return;
    if (!ensurePjThread()) return;
    auto id = static_cast<pjsua_acc_id>(accId);
    if (pjsua_acc_is_valid(id)) {
        emitLog("[sip] Removing account #" + std::to_string(accId));
        pjsua_acc_del(id);
        emitLog("[sip] Removed account #" + std::to_string(accId));
    }
    g_accounts.erase(id);
}

JNIEXPORT jint JNICALL
Java_com_sipclient_amrsip_sip_SipNative_nativeMakeCall(
    JNIEnv* env, jobject thiz, jint accId, jstring jTarget) {
    (void)thiz;
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_initialized || accId < 0) return -1;
    if (!ensurePjThread()) return -1;

    auto id = static_cast<pjsua_acc_id>(accId);
    auto it = g_accounts.find(id);
    if (it == g_accounts.end()) return -1;

    const char* cTarget = env->GetStringUTFChars(jTarget, nullptr);
    std::string target = cTarget ? cTarget : "";
    env->ReleaseStringUTFChars(jTarget, cTarget);
    if (target.empty()) return -1;

    std::string uri = target;
    if (uri.rfind("sip:", 0) != 0 && uri.rfind("SIP:", 0) != 0 &&
        uri.rfind("sips:", 0) != 0 && uri.rfind("SIPS:", 0) != 0) {
        uri = "sip:" + target + "@" + it->second.host + ":" + std::to_string(it->second.port);
    }

    pj_str_t pjUri = pj_str(const_cast<char*>(uri.c_str()));
    pjsua_call_id call_id = PJSUA_INVALID_ID;
    pj_status_t st = pjsua_call_make_call(id, &pjUri, nullptr, nullptr, nullptr, &call_id);
    if (st != PJ_SUCCESS) {
        emitLog("[sip] pjsua_call_make_call failed for " + uri + ": " + pjStatusStr(st));
        return -1;
    }
    // Only claim g_active_call if onCallState hasn't already marked this call disconnected.
    pjsua_call_info ci;
    if (pjsua_call_get_info(call_id, &ci) == PJ_SUCCESS && ci.state != PJSIP_INV_STATE_DISCONNECTED) {
        pjsua_call_id expected = PJSUA_INVALID_ID;
        g_active_call.compare_exchange_strong(expected, call_id);
    }
    return static_cast<jint>(call_id);
}

JNIEXPORT void JNICALL
Java_com_sipclient_amrsip_sip_SipNative_nativeAnswerCall(JNIEnv* env, jobject thiz, jint callId) {
    (void)env; (void)thiz;
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_initialized || callId < 0) return;
    if (!ensurePjThread()) return;
    pjsua_call_answer(static_cast<pjsua_call_id>(callId), 200, nullptr, nullptr);
}

JNIEXPORT void JNICALL
Java_com_sipclient_amrsip_sip_SipNative_nativeHangupCall(JNIEnv* env, jobject thiz, jint callId) {
    (void)env; (void)thiz;
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_initialized) return;
    if (!ensurePjThread()) return;
    if (callId >= 0) {
        logCallStats(static_cast<pjsua_call_id>(callId), "HANGUP");
        pjsua_call_hangup(static_cast<pjsua_call_id>(callId), 0, nullptr, nullptr);
    } else {
        pjsua_call_hangup_all();
    }
}

JNIEXPORT void JNICALL
Java_com_sipclient_amrsip_sip_SipNative_nativeSetMute(JNIEnv* env, jobject thiz, jboolean muted) {
    (void)env; (void)thiz;
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_initialized) return;
    if (!ensurePjThread()) return;
    bool m = (muted == JNI_TRUE);
    g_muted.store(m);
    pjsua_call_id active = g_active_call.load();
    if (active != PJSUA_INVALID_ID) {
        pjsua_call_info ci;
        if (pjsua_call_get_info(active, &ci) == PJ_SUCCESS &&
            ci.media_status == PJSUA_CALL_MEDIA_ACTIVE &&
            ci.conf_slot >= 0) {
            if (m) {
                pjsua_conf_disconnect(0, ci.conf_slot);
            } else {
                pjsua_conf_connect(0, ci.conf_slot);
            }
        }
    }
}

JNIEXPORT void JNICALL
Java_com_sipclient_amrsip_sip_SipNative_nativeSendDtmf(JNIEnv* env, jobject thiz, jint callId, jstring jDigit) {
    (void)thiz;
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_initialized || callId < 0) return;
    if (!ensurePjThread()) return;
    const char* cDigit = env->GetStringUTFChars(jDigit, nullptr);
    std::string d = cDigit ? cDigit : "";
    env->ReleaseStringUTFChars(jDigit, cDigit);
    if (!d.empty()) {
        pj_str_t pjD = pj_str(const_cast<char*>(d.c_str()));
        pjsua_call_dial_dtmf(static_cast<pjsua_call_id>(callId), &pjD);
    }
}

JNIEXPORT void JNICALL
Java_com_sipclient_amrsip_sip_SipNative_nativeShutdown(JNIEnv* env, jobject thiz) {
    (void)thiz;
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_initialized) return;
    bool registered = ensurePjThread();
    // Clear callbacks under g_cb_mutex before destroying PJSIP so detached callbacks cannot UAF g_callback.
    clearCallbacksLocked(env);
    if (registered) {
        pjsua_call_hangup_all();
        pjsua_destroy();
    }
    g_accounts.clear();
    g_initialized = false;
    g_udp_tp = PJSUA_INVALID_ID;
    g_muted.store(false);
    g_active_call.store(PJSUA_INVALID_ID);
    g_next_rtp_offset = 0;
}

} // extern "C"
