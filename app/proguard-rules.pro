# ==============================================================================
# GalaxyGameMonitor R8 最適化ルール
# ==============================================================================

# 積極的なインライン化・アクセス最適化・内部パッケージ集約を有効化
-optimizationpasses 5
-allowaccessmodification
-repackageclasses 'o'

# Vector (libxposed API 102) のエントリーポイントとライフサイクルメソッドを保持
-keep class net.ryuya_dev.galaxygamemonitor.HookEntry {
    public <init>();
    public void onModuleLoaded(io.github.libxposed.api.XposedModuleInterface$ModuleLoadedParam);
    public void onPackageReady(io.github.libxposed.api.XposedModuleInterface$PackageReadyParam);
    public boolean onHotReloading(io.github.libxposed.api.XposedModuleInterface$HotReloadingParam);
    public void onHotReloaded(io.github.libxposed.api.XposedModuleInterface$HotReloadedParam);
}

# AndroidManifest 登録コンポーネント
-keep class net.ryuya_dev.galaxygamemonitor.MainActivity { *; }
-keep class net.ryuya_dev.galaxygamemonitor.DisplaySettingsProvider { *; }
-keep class net.ryuya_dev.galaxygamemonitor.LicenseDocumentsActivity { *; }

# DexKit JNI (libdexkit.so) から直接参照される native メソッドを保持
-keep class org.luckypray.dexkit.** {
    native <methods>;
}

# ホストアプリ側 ClassLoader / DexKit へ文字列で渡すライブラリクラス名の R8 書き換えを防止
-keep class androidx.appcompat.app.AppCompatActivity

# compileOnly 依存に対する警告抑止
-dontwarn io.github.libxposed.**
-dontwarn org.luckypray.dexkit.**
