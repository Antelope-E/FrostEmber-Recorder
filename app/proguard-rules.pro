# Hardened R8 Full Mode ProGuard Rules for FrostEmber

# Flatten package hierarchy & strip source metadata
-repackageclasses 'o'
-allowaccessmodification
-renamesourcefileattribute SourceFile
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault,LineNumberTable

# Strip verbose/debug/info logs in Release builds (preserve Log.w / Log.e)
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# Keep Android components declared in AndroidManifest.xml
-keep public class com.antelopee.frostember.MainActivity
-keep public class com.antelopee.frostember.ProjectionTrampolineActivity
-keep public class com.antelopee.frostember.service.FrostEmberRecorderService
-keep public class com.antelopee.frostember.service.OverlayManagerService

# Keep enum names & values() / valueOf() for DataStore enumValueOf<T>() deserialization
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keep enum com.antelopee.frostember.data.** { *; }

# Keep Jetpack DataStore Preferences & Protobuf lite
-keepclassmembers class * extends androidx.datastore.preferences.protobuf.GeneratedMessageLite {
    <fields>;
}

# Keep Kotlin Coroutines & Reflection metadata needed by Compose / DataStore
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}
