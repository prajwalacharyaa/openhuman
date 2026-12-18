# the page calls these through the JavaScript bridge
-keepclassmembers class app.mochi.next.Native {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes SourceFile,LineNumberTable
