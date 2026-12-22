# Project-specific R8 rules (reviewed in M14, ADR 0019).
#
# Tink, protobuf (shaded by Tink), SQLCipher, Room, Media3 and Coil ship their
# own consumer keep rules; the release build was verified on the device
# without extra keep rules (ADR 0009, ADR 0019).

# D5: no android.util.Log call survives in the release build, including calls
# made by libraries. Removing a call also drops the evaluation of its
# arguments when they have no other side effect.
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static int wtf(...);
    public static int println(...);
    public static java.lang.String getStackTraceString(java.lang.Throwable);
}
# Guards like `if (Log.isLoggable(...))` fold to false, so their bodies go too.
-assumevalues class android.util.Log {
    public static boolean isLoggable(java.lang.String, int) return false;
}
# Media3 formats the throwable (android.util.Log.getStackTraceString, whose
# result is used) before handing the message to its logger: its own wrapper is
# removed at the call sites, so the formatting goes with it.
-assumenosideeffects class androidx.media3.common.util.Log {
    public static void d(...);
    public static void i(...);
    public static void w(...);
    public static void e(...);
    public static java.lang.String getThrowableString(java.lang.Throwable);
}
