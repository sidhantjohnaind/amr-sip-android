cmake_minimum_required(VERSION 3.22.1)
project(amrsip LANGUAGES C CXX)

get_filename_component(ROOT_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../.." ABSOLUTE)
set(PJ_DIR "${ROOT_DIR}/third_party/pjproject-2.15.1")
set(OC_DIR "${ROOT_DIR}/third_party/opencore-amr")
set(AMR_BASE "${OC_DIR}/opencore/codecs_v2/audio/gsm_amr")

# ----------------------------------------------------------------------------
# 1. OpenCORE AMR-NB static library (exact source list from sipserver)
# ----------------------------------------------------------------------------
set(OC_DEC_SRCS
    agc.cpp amrdecode.cpp a_refl.cpp b_cn_cod.cpp bgnscd.cpp
    c_g_aver.cpp d1035pf.cpp d2_11pf.cpp d2_9pf.cpp d3_14pf.cpp
    d4_17pf.cpp d8_31pf.cpp dec_amr.cpp dec_gain.cpp
    dec_input_format_tab.cpp dec_lag3.cpp dec_lag6.cpp d_gain_c.cpp
    d_gain_p.cpp d_plsf_3.cpp d_plsf_5.cpp d_plsf.cpp dtx_dec.cpp
    ec_gains.cpp ex_ctrl.cpp if2_to_ets.cpp int_lsf.cpp lsp_avg.cpp
    ph_disp.cpp post_pro.cpp preemph.cpp pstfilt.cpp qgain475_tab.cpp
    sp_dec.cpp wmf_to_ets.cpp
)
set(OC_ENC_SRCS
    amrencode.cpp autocorr.cpp c1035pf.cpp c2_11pf.cpp c2_9pf.cpp
    c3_14pf.cpp c4_17pf.cpp c8_31pf.cpp calc_cor.cpp calc_en.cpp
    cbsearch.cpp cl_ltp.cpp cod_amr.cpp convolve.cpp cor_h.cpp
    cor_h_x2.cpp cor_h_x.cpp corrwght_tab.cpp div_32.cpp dtx_enc.cpp
    enc_lag3.cpp enc_lag6.cpp enc_output_format_tab.cpp ets_to_if2.cpp
    ets_to_wmf.cpp g_adapt.cpp gain_q.cpp g_code.cpp g_pitch.cpp
    hp_max.cpp inter_36.cpp inter_36_tab.cpp l_abs.cpp lag_wind.cpp
    lag_wind_tab.cpp l_comp.cpp levinson.cpp l_extract.cpp lflg_upd.cpp
    l_negate.cpp lpc.cpp ol_ltp.cpp pitch_fr.cpp pitch_ol.cpp
    p_ol_wgh.cpp pre_big.cpp pre_proc.cpp prm2bits.cpp qgain475.cpp
    qgain795.cpp q_gain_c.cpp q_gain_p.cpp qua_gain.cpp s10_8pf.cpp
    set_sign.cpp sid_sync.cpp sp_enc.cpp spreproc.cpp spstproc.cpp
    ton_stab.cpp vad1.cpp
)
set(OC_COM_SRCS
    add.cpp az_lsp.cpp bitno_tab.cpp bitreorder_tab.cpp c2_9pf_tab.cpp
    div_s.cpp extract_h.cpp extract_l.cpp gains_tbl.cpp gc_pred.cpp
    get_const_tbls.cpp gmed_n.cpp gray_tbl.cpp grid_tbl.cpp int_lpc.cpp
    inv_sqrt.cpp inv_sqrt_tbl.cpp l_deposit_h.cpp l_deposit_l.cpp
    log2.cpp log2_norm.cpp log2_tbl.cpp lsfwt.cpp l_shr_r.cpp
    lsp_az.cpp lsp.cpp lsp_lsf.cpp lsp_lsf_tbl.cpp lsp_tab.cpp
    mult_r.cpp negate.cpp norm_l.cpp norm_s.cpp overflow_tbl.cpp
    ph_disp_tab.cpp pow2.cpp pow2_tbl.cpp pred_lt.cpp q_plsf_3.cpp
    q_plsf_3_tbl.cpp q_plsf_5.cpp q_plsf_5_tbl.cpp q_plsf.cpp
    qua_gain_tbl.cpp reorder.cpp residu.cpp round.cpp set_zero.cpp
    shr.cpp shr_r.cpp sqrt_l.cpp sqrt_l_tbl.cpp sub.cpp
    syn_filt.cpp weight_a.cpp window_tab.cpp
)

set(OC_ALL_SRCS "${OC_DIR}/amrnb/wrapper.cpp")
foreach(F ${OC_DEC_SRCS})
    list(APPEND OC_ALL_SRCS "${AMR_BASE}/amr_nb/dec/src/${F}")
endforeach()
foreach(F ${OC_ENC_SRCS})
    list(APPEND OC_ALL_SRCS "${AMR_BASE}/amr_nb/enc/src/${F}")
endforeach()
foreach(F ${OC_COM_SRCS})
    list(APPEND OC_ALL_SRCS "${AMR_BASE}/amr_nb/common/src/${F}")
endforeach()

add_library(opencore_amrnb STATIC ${OC_ALL_SRCS})

target_include_directories(opencore_amrnb PRIVATE
    "${OC_DIR}/oscl"
    "${AMR_BASE}/amr_nb/dec/src"
    "${AMR_BASE}/amr_nb/common/include"
    "${AMR_BASE}/amr_nb/dec/include"
    "${AMR_BASE}/common/dec/include"
    "${AMR_BASE}/amr_nb/enc/src"
    "${OC_DIR}/amrnb"
)

target_compile_options(opencore_amrnb PRIVATE -O2 -w -std=c++11)

# ----------------------------------------------------------------------------
# 2. PJSIP 2.15.1 static library (Android + OpenSL ES + OpenCORE AMR-NB)
# ----------------------------------------------------------------------------
set(PJ_SUBDIRS
    "${PJ_DIR}/pjlib/src/pj"
    "${PJ_DIR}/pjlib-util/src/pjlib-util"
    "${PJ_DIR}/pjnath/src/pjnath"
    "${PJ_DIR}/pjmedia/src/pjmedia"
    "${PJ_DIR}/pjmedia/src/pjmedia-codec"
    "${PJ_DIR}/pjmedia/src/pjmedia-audiodev"
    "${PJ_DIR}/pjsip/src/pjsip"
    "${PJ_DIR}/pjsip/src/pjsip-ua"
    "${PJ_DIR}/pjsip/src/pjsip-simple"
    "${PJ_DIR}/pjsip/src/pjsua-lib"
    "${PJ_DIR}/third_party/resample/src"
)

set(PJ_SOURCES "")
foreach(DIR ${PJ_SUBDIRS})
    file(GLOB DIR_SRCS "${DIR}/*.c")
    list(APPEND PJ_SOURCES ${DIR_SRCS})
endforeach()

set(PJ_EXCLUDES
    "pjlib_test\\.c$" "main\\.c$" "main_mobile\\.c$" "mips_test\\.c$"
    "g7221\\.c$" "g7221_test\\.c$" "ipp_sample\\.c$" "silkg7221\\.c$" "sbc\\.c$"
    "plc_test\\.c$" "resample_test\\.c$" "rtpdump\\.c$" "sdp_test\\.c$"
    "sip_rtp_test\\.c$" "sound_test\\.c$" "tonegen_test\\.c$" "vid_port_test\\.c$"
    "ioqueue_select\\.c$" "ioqueue_dummy\\.c$" "ioqueue_common_abs\\.c$"
    "ioqueue_kqueue\\.c$" "ioqueue_winnt\\.c$"
    "_win32\\.c$" "_win32_directx\\.c$" "_wince\\.c$"
    "os_core_win32\\.c$" "os_timestamp_win32\\.c$" "os_error_win32\\.c$" "guid_win32\\.c$"
    "ip_helper_winphone8\\.c$" "ip_helper_win32\\.c$"
    "os_time_bsd\\.c$" "os_time_darwin\\.c$" "os_core_bsd\\.c$" "os_core_darwin\\.c$"
    "os_core_rtems\\.c$" "os_core_symbian\\.c$" "os_core_vxworks\\.c$"
    "guid_darwin\\.c$" "guid_bsd\\.c$" "guid_uuid\\.c$" "guid_simple\\.c$"
    "extra-exports\\.c$" "log_writer_printk\\.c$" "pool_policy_kmalloc\\.c$"
    "sock_qos_wm\\.c$" "ssl_sock_imp_common\\.c$" "unittest\\.c$"
    "transport_srtp_sdes\\.c$" "transport_srtp_dtls\\.c$" "transport_srtp\\.c$"
    "libresample_dll\\.c$" "g722\\.c$" "gsm\\.c$" "ilbc\\.c$"
    "speex_codec\\.c$" "echo_speex\\.c$" "os_rwmutex\\.c$"
    "scanner_cis_uint\\.c$" "scanner_cis_bitwise\\.c$"
    "android_jni_dev\\.c$" "null_dev\\.c$" "alsa_dev\\.c$" "pa_dev\\.c$"
    "wmme_dev\\.c$" "coreaudio_dev\\.c$" "bb10_dev\\.c$"
    "/test_" "/sample_"
)

foreach(PAT ${PJ_EXCLUDES})
    list(FILTER PJ_SOURCES EXCLUDE REGEX "${PAT}")
endforeach()

add_library(pjsip_android STATIC ${PJ_SOURCES})

target_include_directories(pjsip_android PUBLIC
    "${PJ_DIR}"
    "${PJ_DIR}/pjlib/include"
    "${PJ_DIR}/pjlib-util/include"
    "${PJ_DIR}/pjnath/include"
    "${PJ_DIR}/pjmedia/include"
    "${PJ_DIR}/pjsip/include"
    "${PJ_DIR}/third_party/resample/include"
    "${OC_DIR}/include"
)

target_compile_definitions(pjsip_android PUBLIC
    PJ_ANDROID=1
    PJ_LINUX=1
    PJ_IS_LITTLE_ENDIAN=1
    PJ_IS_BIG_ENDIAN=0
    PJ_HAS_IPV6=1
    _GNU_SOURCE
    PJ_HAS_NETINET_TCP_H=1
    PJ_HAS_LIMITS_H=1
    PJ_SOCK_HAS_INET_PTON=1
    PJ_SOCK_HAS_INET_NTOP=1
    PJ_SOCK_HAS_INET_ATON=1
    PJMEDIA_AUDIO_DEV_HAS_OPENSL=1
    PJMEDIA_AUDIO_DEV_HAS_ANDROID_JNI=0
    PJMEDIA_AUDIO_DEV_HAS_NULL_AUDIO=0
    PJMEDIA_AUDIO_DEV_HAS_WMME=0
    PJMEDIA_AUDIO_DEV_HAS_ALSA=0
    PJMEDIA_AUDIO_DEV_HAS_PORTAUDIO=0
    PJMEDIA_HAS_G711_CODEC=1
    PJMEDIA_HAS_G722_CODEC=0
    PJMEDIA_HAS_GSM_CODEC=0
    PJMEDIA_HAS_SPEEX_CODEC=0
    PJMEDIA_HAS_SPEEX_AEC=0
    PJMEDIA_HAS_WEBRTC_AEC=0
    PJMEDIA_HAS_WEBRTC_AEC3=0
    PJMEDIA_HAS_ILBC_CODEC=0
    PJMEDIA_HAS_SRTP=0
    PJMEDIA_HAS_OPENCORE_AMRNB_CODEC=1
    PJMEDIA_HAS_OPENCORE_AMRWB_CODEC=0
)

if(NOT ANDROID_ABI STREQUAL "arm64-v8a")
    target_compile_definitions(pjsip_android PUBLIC PJ_M_NAME="${ANDROID_ABI}")
endif()

target_compile_options(pjsip_android PRIVATE -O2 -w)

# ----------------------------------------------------------------------------
# 3. JNI SIP + AMR Client Engine
# ----------------------------------------------------------------------------
add_library(amrsip SHARED
    sip_jni.cpp
)

target_link_libraries(amrsip
    pjsip_android
    opencore_amrnb
    OpenSLES
    android
    log
)
