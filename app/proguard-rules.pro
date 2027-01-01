-keepclasseswithmembernames class dev.zeroinput.engine.rime.NativeRimeBridge {
    native <methods>;
}

-keepclasseswithmembernames class dev.zeroinput.ime.localmodel.LlamaTextRuntime {
    native <methods>;
}

-keepclasseswithmembernames class dev.zeroinput.ime.localmodel.SenseVoiceFeatures {
    native <methods>;
}

-keep class dev.zeroinput.engine.rime.NativeRimeUpdate { *; }
-keep class dev.zeroinput.engine.rime.NativeCandidatePage { *; }

-keep class dev.zeroinput.ime.ZeroInputService { *; }
-keep class dev.zeroinput.ime.auth.SecureClipboardUnlockActivity { *; }

-keepclasseswithmembernames class dev.zeroinput.ime.localmodel.NcnnDictation {
    native <methods>;
}

-keep class dev.zeroinput.ime.localmodel.SpeechReader {
    native <methods>;
    private boolean cancelled();
}
