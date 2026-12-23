# The WebRTC AAR ships without consumer rules. Its native library looks up
# these callbacks, their declaring classes and their parameter types by name.
-keepclasseswithmembers,includedescriptorclasses class org.webrtc.** {
    @org.webrtc.CalledByNative *;
}
-keepclasseswithmembers,includedescriptorclasses class org.jni_zero.** {
    @org.jni_zero.CalledByNative *;
}

# Shizuku UserService is instantiated by name in a remote shell process.
-keep class inc.fun.joyride.ShizukuAdbService {
    public <init>();
    public <init>(android.content.Context);
    public *;
}
