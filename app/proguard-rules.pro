# Minify is off. If it is ever turned on, keep the methods the web pages call.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keep class com.k2fsa.sherpa.onnx.** { *; }
