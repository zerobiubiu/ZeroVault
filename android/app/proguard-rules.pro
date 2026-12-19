# ZeroVault R8 / ProGuard 正式发布规则（0.8.0）

# 入口组件与系统 Service
-keep class com.zerovault.app.MainApplication { *; }
-keep class com.zerovault.app.MainActivity { *; }
-keep class com.zerovault.app.autofill.** { *; }
-keep class com.zerovault.app.qr.** { *; }

# UniFFI 绑定通过 JNA 反射调用 Rust 动态库
-keep class uniffi.** { *; }
-keep class com.sun.jna.** { *; }
-dontwarn com.sun.jna.**
-dontwarn org.jetbrains.annotations.**

# AndroidX Biometric 使用 CryptoObject 反射与 Provider 接口
-keep class androidx.biometric.** { *; }
-keep interface androidx.biometric.** { *; }

# CameraX / ZXing QR 扫描组件
-keep class androidx.camera.core.** { *; }
-keep class androidx.camera.camera2.** { *; }
-keep class androidx.camera.lifecycle.** { *; }
-keep class androidx.camera.view.** { *; }
-dontwarn androidx.camera.**
-keep class com.google.zxing.qrcode.** { *; }

# OkHttp / Conscrypt
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
