-dontobfuscate

# zstd-jni (PythonRuntime.unpackRuntime): its native library calls back into these classes by name.
-keep class com.github.luben.zstd.** { *; }
