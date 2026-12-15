cmake_minimum_required(VERSION 3.22.1)

# 1. 保留 React Native 0.88 New Architecture 应用级默认入口（libappmodules.so）
project(appmodules)
include(${REACT_ANDROID_DIR}/cmake-utils/ReactNative-application.cmake)

# 2. 编译 ZeroVault 自主 RFC 9106 多线程 C/JNI Argon2 原生库（libzerovault_argon2.so）
add_library(zerovault_argon2 SHARED
    argon2_jni.c
)

target_compile_options(zerovault_argon2 PRIVATE
    -O3
    -Wall
    -Wextra
    -fvisibility=hidden
)

find_library(log-lib log)

target_link_libraries(zerovault_argon2
    ${log-lib}
)
