# 待办：rustkv 遗言区并发送写缺口（append_raw 无写者串行化）

状态：待办（未实现；需改 rustkv 并重编 `.so`）

## 背景

`:crash` 的遗言（面包屑）写入分两条独立路径，最终都落到 `kv-lastwords::LastWords::append_raw`：

1. **Kotlin 侧**：`Crash.appendBreadcrumb`（`crash/src/main/java/com/lokahe/crash/Crash.kt`）——CrashSink、ACT、HTTP 拦截器、FATAL 写入都经过这里；当前已用 `synchronized(breadcrumbLock)` 串行化。
2. **Rust 侧 KV hook**：`Crash.store.put/remove` 触发的面包屑（`SET <key>` / `DEL <key>`）在 Rust 内部直接调 `lw.append_raw(...)`，不经过 Kotlin 锁。

`kv-lastwords` 的 `LastWords` 声明不追求跨线程并发写：

- `crates/kv-lastwords/src/lib.rs:207-210`：
  `// 写入只来自业务线程或信号 handler（同进程串行），... 不追求跨线程并发写。`
- `crates/kv-lastwords/src/lib.rs:311-330` 测试 `concurrent_appenders_do_not_corrupt_head`
  注释明确：并发写可能互相覆盖，只保证 head 一致、drain 不 panic。

## 缺口证据

- `crates/kv-lastwords/src/lib.rs:105-146`：`append_raw` 是
  `head.load` → 写记录到 mmap → `head.store` 的普通读改写，无 CAS/无锁；
  mmap 通过 `UnsafeCell` 以 `&mut` 访问（`lib.rs:148-153`）。
  并发 writer 会拿到同一个 `old_head`，写到同一物理区间互相覆盖；两个不同 `rec_len`
  的普通 `head.store` 乱序时，`head` 还可能被旧值拉回。
- `crates/kv-ffi/src/bridge.rs:198-209`：`install_crash_lastwords` 注册的 KV
  breadcrumb hook 直接调用 `lw.append_raw(msg.as_bytes())`。
- `crates/kv-ffi/src/bridge.rs:309-311`：`append_lastwords` → `kv_crash::signal_safe_write`
  （`crates/kv-crash/src/lib.rs:58-61`）→ 同样调用 `lw.append_raw`。
- 信号 handler 也走 `append_raw`（`crates/kv-crash/src/signals.rs:35,42,54`），
  且 `append_raw` 内用 `inner.try_read()` 拿映射区，拿不到即丢记录。

## 影响

- 偶发单条面包屑丢失或被撕裂；撕裂记录被 CRC 校验丢弃。
- `head` 进度可能被乱序 store 拉回，但 `drain` 按 CRC 截断，报告仍可解析，**进程不会崩**。
- 这是既有问题（`Crash.store` + Kotlin 写路径已存在），ACT/HTTP 面包屑只是增加写方；
  当前 Kotlin `synchronized` 只能约束 Kotlin 侧写入，无法覆盖 Rust hook。

## 为什么 Kotlin 锁修不了

KV hook 的 `lw.append_raw` 在 Rust 内部执行，Kotlin 侧拿不到这次调用的边界，
无法用 Kotlin 锁包住；只能把串行化做进 `kv-lastwords` 的 `append_raw` 内部。

## 修复方案（rustkv）

- 在 `LastWords` 内加一个原子占位（如 `AtomicBool` 自旋锁 / CAS），
  使正常线程路径的「读 head → 写记录 → 存 head + 持久化 head 字节」临界区串行化。
- **信号路径不能自旋等待**：信号可能打断正在持锁的同线程，自旋会死锁。
  信号 handler 保持无锁尽力写（或 try-lock 失败即降级/丢弃，延续现有 `try_read`
  宁丢勿死锁语义）。
- 可拆成两个入口：正常 `append_raw`（阻塞/自旋串行）与信号安全
  `append_raw_signal_safe`（try-lock/尽力写），由 `kv-crash` 信号路径与
  `kv-ffi` 正常写入分别调用。
- 改完需重编 `libkv_ffi.so`（cargo-ndk + UniFFI），替换
  `AndroidMVVM/crash/src/main/jniLibs/arm64-v8a/libkv_ffi.so`；跨仓改动，
  建议单独立项验证，不与 Android 功能改动混在一起。

## 验收

1. rustkv 增加并发写测试：多线程同时写（含不同 payload 长度）后 `drain` 记录完整、
   无损坏，且不丢已写入记录（按串行化语义）。
2. 信号 handler 路径在持锁写期间触发信号不死锁（可模拟：持锁线程收到信号）。
3. 重编 `.so` 后 AndroidMVVM 真机：`Crash.store` 写入 + CrashSink + ACT/HTTP
   并发产生面包屑，崩溃报告的 timeline 无异常丢条/乱序。

## 不改动范围

- 本次 Android 侧 ACT/HTTP 面包屑已落地（开关默认关闭），只依赖 Kotlin 锁；
  不需要等此待办完成。
