# gomobile bindings are reached through JNI by name.
-keep class go.** { *; }
-keep class tsnode.** { *; }
-dontwarn org.codehaus.mojo.animal_sniffer.**
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Game streaming (moonlight-android, GPL-3.0): the native core calls into these by name, and BouncyCastle
# providers are looked up by reflection.

# Moonlight common
-keep class com.limelight.nvstream.jni.* {*;}

# Okio
-keep class sun.misc.Unsafe {*;}
-dontwarn java.nio.file.*
-dontwarn org.codehaus.mojo.animal_sniffer.IgnoreJRERequirement
-dontwarn okio.**

# BouncyCastle: its provider names its classes by string (asymmetric.x509.CertificateFactory and the like), so the
# whole library stays — a sub-package left out broke reading Sunshine's certificate in the release build (11-29).
-keep class org.bouncycastle.** {*;}
# Moonlight (moonlight-android) reached from the native core and by reflection: all of it.
-keep class com.limelight.** {*;}
-keep class org.bouncycastle.jcajce.provider.asymmetric.* {*;}
-keep class org.bouncycastle.jcajce.provider.asymmetric.util.* {*;}
-keep class org.bouncycastle.jcajce.provider.asymmetric.rsa.* {*;}
-keep class org.bouncycastle.jcajce.provider.digest.** {*;}
-keep class org.bouncycastle.jcajce.provider.symmetric.** {*;}
-keep class org.bouncycastle.jcajce.spec.* {*;}
-keep class org.bouncycastle.jce.** {*;}
-dontwarn javax.naming.**

# jMDNS
-dontwarn javax.jmdns.impl.DNSCache
-dontwarn org.slf4j.**
