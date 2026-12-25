# WakeNudge R8 rules. Most libraries ship consumer rules; keep this file minimal.

# kotlinx.serialization: keep generated serializers for backup/restore + mission params.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class com.riyadm.wakenudge.** {
    *** Companion;
}
-keepclasseswithmembers class com.riyadm.wakenudge.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.riyadm.wakenudge.**$$serializer { *; }

# Stack traces in diagnostics exports stay readable.
-keepattributes SourceFile, LineNumberTable
-renamesourcefileattribute SourceFile

# WorkManager 2.7.x (pulled in by Glance, which runs every widget session as a worker) creates its InputMerger by
# reflection, and its own rule (-keep class * extends androidx.work.InputMerger) names no members. R8 no longer keeps a
# no-argument constructor for such a rule, so without this every widget stayed on its loading spinner in release builds.
-keep class * extends androidx.work.InputMerger { void <init>(); }
-keepclassmembers class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Glance creates a widget button's ActionCallback by name with its no-argument constructor when the button is tapped, and
# its own rule (-keep public class * extends ...ActionCallback) names no members either. Without this the constructors
# were removed, and Skip next, Undo skip and the alarm list's switches did nothing in release builds.
-keep class * extends androidx.glance.appwidget.action.ActionCallback { public <init>(); }

# Glance finds the placed copies of a widget by the class name of its GlanceAppWidget. R8 may merge two such classes that
# look alike (it merged NextAlarmWidget and WorldClockWidget), and then a redraw of one kind of widget draws over the
# other kind. Kept with their names, which also stay the same from one release to the next.
-keep class * extends androidx.glance.appwidget.GlanceAppWidget { public <init>(); }

# Room creates the independent sleep sounds settings database by name.
-keep class com.riyadm.wakenudge.engine.sounds.SleepSoundsDatabase_Impl { public <init>(); }

# MediaPipe Tasks (pose landmarker for the push-up / squat missions): the native layer reaches its Java and generated
# protobuf classes by name, and protobuf-lite builds its messages reflectively, so keep both packages intact in the
# minified release build.
-keep class com.google.mediapipe.** { *; }
-keep class com.google.protobuf.** { *; }
-dontwarn com.google.mediapipe.**
# Flogger (used by MediaPipe's Graph static initializer) finds its backend platform class by name through reflection;
# R8 renamed/stripped it, so Graph failed to initialize in release builds (ExceptionInInitializerError / NoClassDefFoundError).
-keep class com.google.common.flogger.** { *; }
-dontwarn com.google.common.flogger.**
