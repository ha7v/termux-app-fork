# 偏好重载竞态与终端重排边界修复

起点：`dev@fdee18c4`。独立验收记录及原始日志保存在本机持久目录 `/home/lyra/src/terminal/termux-accept-fdee18c4.lB9k9TFA`，本文件记录可随仓库交接的原因、修复边界和回归入口。

## 第一批：等待初始偏好加载，再发起重载

### 根因

设置页生命周期用例偶发将刚写入的日志级别 `3` 读成默认值 `1`。`MODE_PRIVATE` 和 `MODE_MULTI_PROCESS` 在 Android `ContextImpl` 中按包名和文件路径命中同一个 `SharedPreferencesImpl`，并不是两份隔离的内存视图；后者只在重新取得对象时发起磁盘变更检测。各 AppSharedPreferences 构造函数连续以两种模式打开同一文件，初次异步加载未结束便可能启动第二次加载。

Android 9 的 `loadFromDisk()` 只在入口锁内检查 `mLoaded`，随后在锁外读取快照，最后重新持锁发布。两个线程都通过入口后，后发布的旧快照可以覆盖较早发布、且已被 Editor 更新的 `mMap`。`commit()` 等待磁盘写入，不会等待另一个已开始的加载线程。这是现有平台路径的真实竞态，不能仅归为 Robolectric 噪声。

用两道 CountDownLatch 暂停两个冷加载：都观察到文件不存在，让第一个完成、提交 `3` 成功、读取到 `3`，最后放行第二个，读取便回到 `1`。这不依赖固定 sleep，也没有更改返回值或放松产品断言。诊断源与结果在持久验收目录的 `PreferencesRaceProbe.java`、`cold-race.log`。

上游依据：

- [Android 9 ContextImpl 缓存及多进程重载](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-9.0.0_r1/core/java/android/app/ContextImpl.java)
- [Android 9 SharedPreferencesImpl 加载与提交](https://github.com/aosp-mirror/platform_frameworks_base/blob/android-9.0.0_r1/core/java/android/app/SharedPreferencesImpl.java)

### 修复

`SharedPreferenceUtils.getPrivateAndMultiProcessSharedPreferences()` 先通过公开的 `getAll()` 等待当前初始加载/重载完成，再请求 MODE_MULTI_PROCESS。此入口串行执行，避免两个调用者同时越过等待点再重复启动重载。返回后原生 SharedPreferences 读写仍负责等待刚发起的单次加载。没有额外缓存、私有 Android API、预置值、重试或定时等待；文件名、模式、提交策略、跨进程刷新保持既有语义。

测试模拟插件明确使用 target SDK 28，避免缺省的 0 意外启用 pre-Honeycomb 的 MODE_PRIVATE 每次打开也重载的兼容分支。单独修正 target SDK 不足以解决两种模式连续打开的根本问题。

### 验证

- 新的受控用例 `SharedPreferenceLoadingTest.reloadWaitsForInitialLoadBeforeOpeningTheSameFileAgain`：暂停真实框架初始加载，只有公开读/编辑才放行，在重载前检查初始加载已经完成。旧实现稳定失败，修复后通过。仅测试影子使用反射和代理，生产代码只使用公开 API。
- `reopeningStillReloadsExternalChangesIntoTheSharedInstance`：模拟外部进程改写独立的测试文件，重新打开仍刷新同一对象。修复后重复 10 次通过。
- 原 `debugPreferencesKeepWorkingAfterActivityRecreation` 用例未删除任何断言，修复后重复 100 次通过。
- 定向 Gradle app 设置测试通过。批次完成后执行四模块 Debug/Release 全量测试与 lint，最终结果见本文后续记录。
