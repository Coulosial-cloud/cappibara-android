-keep class com.msb.browser.model.** { *; }
-keep class com.msb.browser.bridge.** { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
