# kotlinx.serialization generates serializer lookups that must remain available.
-keepclassmembers class com.nyx.core.network.** {
    *** Companion;
}
