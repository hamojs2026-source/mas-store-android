# MAS STORE wrapper — no custom ProGuard rules needed.
# The MASAndroid JavaScript bridge is called from the web page by name,
# so keep its methods if minification is ever enabled for release builds.
-keepclassmembers class com.mas.store.MasAndroidBridge {
    @android.webkit.JavascriptInterface <methods>;
}
