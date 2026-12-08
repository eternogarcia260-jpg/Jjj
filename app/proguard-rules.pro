# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# GestoCam data models & Keep annotations
-keepattributes *Annotation*,InnerClasses
-keep @androidx.annotation.Keep class * { *; }

# MediaPipe Tasks Vision (JNI callbacks & protobuf descriptors)
-keep class com.google.mediapipe.** { *; }
-dontwarn com.google.mediapipe.**

# Camera2Interop & DataStore
-dontwarn androidx.camera.camera2.interop.**
-keepclassmembers class androidx.datastore.preferences.protobuf.** { *; }

# JNA (required for Vosk native bindings)
-keep class com.sun.jna.** { *; }
-dontwarn com.sun.jna.**
-keepclassmembers class * extends com.sun.jna.* {
    public *;
}

# Vosk Android offline speech recognition
-keep class org.vosk.** { *; }
-keepclassmembers class org.vosk.** {
    native <methods>;
    *int *(...);
}
-keepattributes Signature,EnclosingMethod
