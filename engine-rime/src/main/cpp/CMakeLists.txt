cmake_minimum_required(VERSION 3.22.1)
project(silentink_rime_jni LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(LIBRIME_INCLUDE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/librime/include")
set(LIBRIME_SO_PATH "${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}/librime.so")

add_library(silentink_rime_jni SHARED librime_jni.cpp)

if(EXISTS "${LIBRIME_INCLUDE_DIR}/rime_api.h" AND EXISTS "${LIBRIME_SO_PATH}")
    message(STATUS "SilentInk: Linking prebuilt librime from ${LIBRIME_SO_PATH}")
    add_library(rime SHARED IMPORTED)
    set_target_properties(rime PROPERTIES IMPORTED_LOCATION "${LIBRIME_SO_PATH}")
    target_include_directories(silentink_rime_jni PRIVATE "${LIBRIME_INCLUDE_DIR}")
    target_compile_definitions(silentink_rime_jni PRIVATE SILENTINK_HAS_LIBRIME=1)
    target_link_libraries(silentink_rime_jni PRIVATE rime)
else()
    message(STATUS "SilentInk: librime prebuilt not yet fetched; building zero-dependency JNI bridge stub.")
    target_compile_definitions(silentink_rime_jni PRIVATE SILENTINK_HAS_LIBRIME=0)
endif()
