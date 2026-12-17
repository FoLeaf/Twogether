-keep class com.amap.api.** { *; }
-keep class com.autonavi.** { *; }
-keep class com.amap.apis.** { *; }

# Optional components of the bundled location engine. LiveLocation uses Android LocationManager.
-dontwarn com.amap.ams.gnss.GnssSoftLocator
-dontwarn net.jafama.FastMath
