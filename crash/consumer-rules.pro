# rustkv UniFFI 绑定的 R8 keep 规则（随 :crash 库自动合并进宿主 app）
#
# JNA 用反射把 Kotlin 接口映射到 native 函数符号，混淆会切断映射；
# UniFFI 生成的 uniffi.kv_ffi.* 同理（内部用 UniffiRustCallStatus/序列化器反射）。

-keep class com.sun.jna.** { *; }
-dontwarn com.sun.jna.**

-keep class uniffi.kv_ffi.** { *; }
-dontwarn uniffi.kv_ffi.**
