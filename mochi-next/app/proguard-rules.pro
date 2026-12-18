# the page calls these through the JavaScript bridge
-keepclassmembers class app.mochi.next.MainActivity$Bridge {
    @android.webkit.JavascriptInterface <methods>;
}
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-keepattributes SourceFile,LineNumberTable
