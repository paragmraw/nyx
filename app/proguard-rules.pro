# Nyx release shrinker/obfuscation rules.
#
# The release build runs R8 with shrinking and resource shrinking enabled. R8 keeps manifest
# components automatically; the rules below cover the reflection/serialization surfaces that R8
# cannot see.

# --- kotlinx.serialization -------------------------------------------------------------------
# Serializers are looked up reflectively from the generated Companion and $$serializer classes.
-keepattributes *Annotation*, InnerClasses, Signature, Exceptions
-keep,includedescriptorclasses class com.nyx.**$$serializer { *; }
-keepclassmembers class com.nyx.** { *** Companion; }
-keepclasseswithmembers class com.nyx.** { kotlinx.serialization.KSerializer serializer(...); }
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-dontnote kotlinx.serialization.**

# --- Room -----------------------------------------------------------------------------------
# Room generates *Impl subclasses and resolves DAOs/entities by name at runtime.
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface *
-keepclassmembers class * { @androidx.room.* <methods>; }
-keep class * extends androidx.sqlite.db.SupportSQLiteOpenHelper

# --- Ktor / OkHttp --------------------------------------------------------------------------
-dontwarn io.ktor.**
-dontwarn org.slf4j.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# --- Glance / AppWidgets --------------------------------------------------------------------
# Widget receivers are declared in the manifest (kept automatically); this keeps the Glance
# widget classes they return by name.
-keep class com.nyx.feature.widgets.** extends androidx.glance.appwidget.GlanceAppWidget { *; }
-keep class com.nyx.feature.widgets.** extends androidx.glance.appwidget.GlanceAppWidgetReceiver { *; }

# --- Biometrics / credentials ----------------------------------------------------------------
-dontwarn androidx.biometric.**

# Keep source file/line info out of the shipped stack traces, but keep the line numbers so crash
# reports stay actionable.
-keepattributes LineNumberTable
-renamesourcefileattribute SourceFile
