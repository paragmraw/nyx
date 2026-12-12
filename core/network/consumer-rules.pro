# kotlinx.serialization generates serializer lookups that must remain available.
-keepclassmembers class com.example.core.network.** {
    *** Companion;
}
