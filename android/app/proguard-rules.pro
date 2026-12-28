# Flint release shrinking rules.

# The Rust engine is reached through JNI by name; keep the JNI bridge class and its
# native methods so R8 can't rename or strip them.
-keep class dev.flint.browser.jni.FlintCore { *; }
-keepclasseswithmembernames class dev.flint.browser.** { native <methods>; }

# WebViewJavascriptBridge-style reflection isn't used, but keep JS-interface classes
# that pages may invoke.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Kotlin coroutines / stdlib are shipped by the AndroidX deps; no extra rules needed.
-dontwarn kotlinx.**