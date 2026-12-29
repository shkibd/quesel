# ONNX Runtime: JNI looks up these classes/members by name.
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
# Settings fragments are instantiated by name from preference XML.
-keep class org.quesel.ui.*Fragment { <init>(); }
# Our JNI shims look native methods up by class and method name; R8 must not rename or remove them.
-keep class org.quesel.core.ocr.NcnnJni { *; }
-keep class org.quesel.core.queselocr.QueselOcrJni { *; }
-keep class org.quesel.ml.BergamotJni { *; }
-keep interface org.quesel.ml.BergamotJni$Each { *; }
