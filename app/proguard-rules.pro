# Vector が META-INF/xposed/java_init.list からロードするエントリクラスを保持する。
-keep class net.ryuya_dev.galaxygamemonitor.HookEntry { *; }

# DexKit の JNI 連携クラスを保持する。
-keep class org.luckypray.dexkit.** { *; }
-dontwarn org.luckypray.dexkit.**
