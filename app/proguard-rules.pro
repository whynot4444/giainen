# 7-Zip-JBinding gọi qua JNI -> giữ nguyên lớp
-keep class net.sf.sevenzipjbinding.** { *; }
-keepclassmembers class * implements net.sf.sevenzipjbinding.** { *; }
