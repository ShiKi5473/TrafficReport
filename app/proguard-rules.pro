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
