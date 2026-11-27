# Strip verbose/debug logging from release builds (see docs/SECURITY.md §1).
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}

# protobuf-javalite reads generated message fields by name via reflection; keep them.
-keep class * extends com.google.protobuf.GeneratedMessageLite { <fields>; }

# libsignal's native code looks up Java methods by their full signatures, which name
# libsignal types (e.g. IdentityKeyStore.saveIdentity returns IdentityKeyStore$IdentityChange).
# libsignal's bundled rules miss IdentityChange, so R8 renamed it and every handshake failed
# in release builds with a RuntimeException. Keep that enum whole and all libsignal class names.
-keep enum org.signal.libsignal.protocol.state.IdentityKeyStore$IdentityChange { *; }
-keepnames class org.signal.libsignal.** { *; }
