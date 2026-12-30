# Native entry points and callbacks used by on-device vision.
-keep class com.google.mediapipe.** { *; }
-keep class org.opencv.** { *; }
-keep class org.tensorflow.lite.** { *; }
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @kotlinx.serialization.Serializable class com.frameguide.** { *; }
