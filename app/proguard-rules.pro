# E-Plus Cloner R8 / ProGuard Rules
-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,RuntimeInvisibleAnnotations
-keep class dev.cloneforge.app.** { *; }
-keep class dev.cloneforge.patcher.** { *; }

# Keep AndroidX AppCompat / Material / LayoutInflater$Factory2
-keep class androidx.appcompat.** { *; }
-keep class com.google.android.material.** { *; }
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
