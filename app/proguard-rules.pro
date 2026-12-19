# E-Plus Cloner R8 / ProGuard Rules (obfuscate LicenseManager while keeping AndroidX & manifest components)
-dontoptimize
-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,RuntimeInvisibleAnnotations

-keep public class dev.cloneforge.app.ActivationActivity { *; }
-keep public class dev.cloneforge.app.MainActivity { *; }
-keep public class dev.cloneforge.app.CloneForgeApp { *; }
-keep public class dev.cloneforge.app.CloneService { *; }
-keep public class dev.cloneforge.app.InstallStatusReceiver { *; }
-keep public class dev.cloneforge.app.security.EPlusSyncProvider { *; }
-keep public class dev.cloneforge.app.security.EPlusClipBridgeActivity { *; }
-keep public class dev.cloneforge.app.ui.NeonLogoView { *; }
-keep class dev.cloneforge.patcher.** { *; }

# Keep AndroidX & Material (prevents AbstractMethodError on LayoutInflater$Factory2)
-keep class androidx.** { *; }
-dontwarn androidx.**
-keep class com.google.android.material.** { *; }
-dontwarn com.google.android.material.**
-keepclassmembers class * implements android.view.LayoutInflater$Factory2 { *; }
-keepclassmembers class * implements android.view.LayoutInflater$Factory { *; }

# APK patching, signing & crypto libraries (heavy reflection / SPI)
-keep class com.reandroid.** { *; }
-dontwarn com.reandroid.**
-keep class com.android.apksig.** { *; }
-dontwarn com.android.apksig.**
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**

# Shizuku IPC
-keep class rikka.shizuku.** { *; }
-dontwarn rikka.shizuku.**
-keep class moe.shizuku.** { *; }
-dontwarn moe.shizuku.**

-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
