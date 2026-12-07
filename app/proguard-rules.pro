# ONNX Runtime: JNI looks up these classes/members by name.
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
# Settings fragments are instantiated by name from preference XML.
-keep class org.quesel.ui.*Fragment { <init>(); }
# JNA: native code looks up these classes and the ncnn binding interface by name.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.Library { *; }
-dontwarn java.awt.**
-dontwarn com.sun.jna.**
