# BouncyCastle is only used through its lightweight API; the optional JCA/JSSE glue refers to classes missing on Android.
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**
