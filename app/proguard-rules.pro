# JavaScript köprüsü küçültmede silinmesin
-keepclassmembers class com.midyatcepte.app.Bridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes JavascriptInterface
