cmake_minimum_required(VERSION 3.22.1)
project(voicechat_webrtc_apm LANGUAGES CXX)

if(NOT DEFINED WEBRTC_ROOT)
    message(FATAL_ERROR "WEBRTC_ROOT must point to the extracted WebRTC Android package")
endif()

set(WEBRTC_LIBRARY "${WEBRTC_ROOT}/lib/${ANDROID_ABI}/libwebrtc-audio-processing-3.so")
if(NOT EXISTS "${WEBRTC_LIBRARY}")
    message(FATAL_ERROR "Missing WebRTC library: ${WEBRTC_LIBRARY}")
endif()

add_library(webrtc_audio_processing SHARED IMPORTED)
set_target_properties(webrtc_audio_processing PROPERTIES
    IMPORTED_LOCATION "${WEBRTC_LIBRARY}"
)

add_library(voicechat_webrtc_apm SHARED src/main/cpp/webrtc_apm_jni.cpp)
set_target_properties(voicechat_webrtc_apm PROPERTIES
    LIBRARY_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/out"
)
target_compile_features(voicechat_webrtc_apm PRIVATE cxx_std_20)
target_include_directories(voicechat_webrtc_apm PRIVATE
    "${WEBRTC_ROOT}/include"
    "${WEBRTC_ROOT}/include/webrtc-audio-processing-3"
)
target_compile_options(voicechat_webrtc_apm PRIVATE
    -fexceptions
    -frtti
    -fvisibility=hidden
)
target_link_libraries(voicechat_webrtc_apm PRIVATE
    webrtc_audio_processing
    log
)
