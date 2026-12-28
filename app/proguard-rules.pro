# PDFBox-Android
-keep class com.tom_roush.** { *; }
-dontwarn com.tom_roush.**
# Pdfium
-keep class io.legere.pdfiumandroid.** { *; }
# UniFFI + JNA (Mattar Core native engine)
-keep class uniffi.mattar_ffi.** { *; }
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class * extends com.sun.jna.Structure { *; }
-dontwarn java.awt.**
-dontwarn org.bouncycastle.**
# Keep R8 shrinking/obfuscation enabled while disabling bytecode optimization to avoid
# ART VerifyError on inlined synchronized blocks inside Compose coroutine invokeSuspend frames
# (seen in FloatingActionButtonElevation$animateElevation$2$1$1$1 on API 36 with AGP 9.1.1).
-dontoptimize
