# gomobile bindings are reached through JNI by name.
-keep class go.** { *; }
-keep class tsnode.** { *; }
-dontwarn org.codehaus.mojo.animal_sniffer.**
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
