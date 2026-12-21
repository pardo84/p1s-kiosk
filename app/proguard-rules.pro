# Paho MQTT
-keep class org.eclipse.paho.** { *; }
-dontwarn org.eclipse.paho.**
# Commons-net FTP
-keep class org.apache.commons.net.** { *; }
-dontwarn org.apache.commons.net.**
# Puente JS<->nativo
-keepclassmembers class com.kiosco.p1s.WebBridge { public *; }
