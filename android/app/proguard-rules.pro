# ZeroVault R8 / ProGuard 正式发布混淆与保留规则

# 1. 保留 React Native 原生模块桥接包、@ReactMethod 与 JNI 签名
-keep class com.zerovault.app.ZeroVaultPackage { *; }
-keep class com.zerovault.app.MainApplication { *; }
-keep class com.zerovault.app.MainActivity { *; }
-keepclassmembers class com.zerovault.app.** {
    @com.facebook.react.bridge.ReactMethod <methods>;
}
-keep class com.zerovault.app.crypto.NativeArgon2 {
    native <methods>;
}

# 2. 保留 Android 系统组件（AutofillService、认证页与二维码扫描页）
-keep class com.zerovault.app.autofill.ZeroVaultAutofillService { *; }
-keep class com.zerovault.app.autofill.AutofillAuthActivity { *; }
-keep class com.zerovault.app.qr.QrScannerActivity { *; }

# 5. 保留 CameraX 与 ZXing QR 核心类
-keep class androidx.camera.** { *; }
-dontwarn androidx.camera.**
-keep class com.google.zxing.qrcode.** { *; }

# 3. 保留 BouncyCastle 与 OkHttp 反射/加密提供者必需类
-keep class org.bouncycastle.crypto.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**

# 4. 保留 AndroidX Autofill Inline UI 绑定类
-keep class androidx.autofill.inline.** { *; }
