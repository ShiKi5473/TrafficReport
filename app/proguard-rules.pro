# Keep Room database & entities
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-dontwarn androidx.room.paging.**

# Keep persisted domain enum names used in Room SQLite columns
-keepclassmembers enum tw.taichung.trafficreport.data.model.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Keep JS interface annotations if used
-keepattributes *Annotation*
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# ML Kit registrars are created by reflection through their no-arg constructor.
# The rule bundled with firebase-components omits <init>(), and R8 strict full mode (AGP 9+)
# no longer keeps it implicitly, so TextRecognition.getClient() crashes on startup without this.
-keep class * implements com.google.firebase.components.ComponentRegistrar {
    void <init>();
}
