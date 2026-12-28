# 待办：接入系统退出信息（ApplicationExitInfo）

状态：待办（未实现）

## 背景与目标

`:crash` 目前覆盖 Java 未捕获异常（实时 + pending）、rustkv 信号/panic（下次启动恢复）、主线程 ANR watchdog（实时）。缺口是进程内路径覆盖不到的系统退出：

- 主线程未阻塞的系统 ANR（后台 service / broadcast 超时等）
- LMK / 系统强杀（SIGKILL）
- `Crash.init` 之前或进程早期的崩溃（handler 未安装）
- 系统 ANR 被强杀后 watchdog 上报未成功的情况

目标：下次启动时通过 Android SDK `ActivityManager.getHistoricalProcessExitReasons`（API 30+）读取上一进程退出原因与 trace，合成与 rustkv 相同四段结构的报告，复用现有 pending + upload 链路。

## 结论

- **只改 `:crash` 模块**，不动 rustkv（Rust/so），不动服务端（rovortex）。
- 依据：
  - rustkv `crates/kv-crash/src/signals.rs` 已注册 `SIGSEGV/SIGABRT/SIGBUS/SIGFPE/SIGILL/SIGTRAP` + panic hook。
  - rustkv `crates/kv-ffi/src/bridge.rs` 已有 `lastwords_snapshot`（只读）与 `take_crash_report`（以 `SIG/P/FATAL` 为门槛，无真实崩溃时也会清空 ring）。
  - rovortex `crates/gateway_api/src/routes/crash.rs` 只校验 `payload.crash_event` 非空数组，其余段容错读取。
  - `ApplicationExitInfo` 是 Android SDK API，无需 native 侧配合。

## 具体方案

### 1. 新增 `ExitInfoCollector.kt`

位置：`crash/src/main/java/com/lokahe/crash/ExitInfoCollector.kt`

- API 30 以下直接 no-op（`crash` 模块 minSdk 26）。
- 调用 `activityManager.getHistoricalProcessExitReasons(packageName, 0, 10)`。
- 仅保留 `processName == 当前进程` 的记录。
- 读取字段：`reason`、`status`、`description`、`importance`、`timestamp`、`traceInputStream`。
- `traceInputStream` 是系统 ANR trace / native tombstone 文本，**截断上限 64KB**（与 `AnrWatchdog.MAX_EVENT_TEXT` 一致；整个 payload 需远低于 axum 默认 2MB 请求体限制和 Postgres 行大小）。
- trace 不写 mmap（遗言区仍是 128KiB 环形区，不受影响）。

### 2. 时间戳账本（SharedPreferences）

rustkv 恢复的报告没有死亡时间戳，`ApplicationExitInfo` 只有 `timestamp`，因此用本地账本做对齐。**不要用 `Crash.store`**，否则每次写入都产生 `SET` 面包屑污染遗言。

| key | 写入时机 | 含义 |
|---|---|---|
| `session_start_ms` | `Crash.init` | 先读旧值作为 `prevSessionStart`，再写入当前 `System.currentTimeMillis()` |
| `java_fatal_ms` | `writeFatalAndReport` 写 FATAL 后、上传前 | 上一进程最近一次 Java FATAL 时间 |
| `watchdog_anr_ms` | `AnrWatchdog.onTrip` 触发时 | 上一进程 watchdog 已上报 ANR 时间 |
| `handled_exit_ms` | 每条退出记录 `savePending` 成功后 | 退出信息 watermark |

多进程时按 `processName` 区分 key；当前仅主进程生效。

### 3. 启动流程（`recoverAndFlush` 后台线程）

```
uploadPending()
snapshot = timelineSnapshot()             // 必须在 takeCrashReport 清 ring 之前
recoveredReport = kv.takeCrashReport(...) // 原有恢复
recoveredCrash = recoveredReport != null
ExitInfoCollector.collect(snapshot, recoveredCrash)  // 合成报告 → savePending
uploadPending()
```

### 4. 去重与对齐规则

只处理 `timestamp > handled_exit_ms` 的记录，按时间升序：

| reason | 已由进程内路径上报的判定 | 命中处理 |
|---|---|---|
| `REASON_CRASH`(4) | `java_fatal_ms > 0 && exit.ts >= java_fatal_ms && exit.ts - java_fatal_ms <= 120s` | 跳过 |
| `REASON_CRASH_NATIVE`(5) / `REASON_SIGNALED`(2) | `recoveredCrash && exit.ts ∈ (prevSessionStart - 60s, now]` | 跳过 |
| `REASON_ANR`(6) | `watchdog_anr_ms > 0 && exit.ts >= watchdog_anr_ms && exit.ts - watchdog_anr_ms <= 120s` | 跳过 |
| `REASON_LOW_MEMORY`(3) / `REASON_INITIALIZATION_FAILURE`(7) 等 | 无进程内对应上报 | 用退出信息合成报告 |

注意：

- Java 实时上报时 `takeCrashReport` 已清空 ring，下次启动 `recoveredCrash == false`，所以 Java 去重必须靠 `java_fatal_ms`，不能靠 `recoveredCrash`。
- `recoveredCrash` 只用于 native 场景（SIG 记录保留到下次启动恢复）。
- 时钟回拨兜底：窗口判断留 ±60s 容差；若 `recoveredCrash == true` 但窗口内没有匹配记录，则将 `< now` 且 `> handled_exit_ms` 的最近一条崩溃类记录视为对应记录跳过。
- `prevSessionStart == 0`（首次启动或上个进程在 `Crash.init` 前就死了）：不做窗口匹配，只按 reason 专属标记 + watermark。
- 处理完一条并成功 `savePending` 后才推进 `handled_exit_ms`。

### 5. 合成报告格式

复用 `buildAnrReport` 的四段结构：

```json
{
  "crash_event": [{ "seq": 0, "text": "EXIT reason=ANR(6) status=... importance=... ts=... desc=...\n<trace>" }],
  "timeline": [{ "seq": 0, "text": "..." }],
  "final_state": [],
  "app": [{ "key": "name", "value": "..." }]
}
```

- `timeline` 来自清 ring 前的 `lastwordsSnapshot`。
- `final_state` 可选，后续可从 `Crash.store.keys()` 快照。
- `app` 复用现有 `appInfo()`。
- 走现有 `savePending` + `upload`（429/网络失败保留，400/2xx 删除）。

## 验收

- 真机 API 30+：`adb shell dumpsys activity exit-info com.lokahe.androidmvvm` 对照日志/服务端记录。
- 场景：
  1. 系统 ANR 被强杀（未触发 watchdog 或 watchdog 上报失败）→ 下次启动出现 EXIT 报告。
  2. 普通 Java 崩溃 → 只出现 FATAL 报告，不出现重复 EXIT 报告。
  3. native SIGSEGV → 只出现 rustkv SIG 恢复报告，不出现重复 EXIT 报告。
  4. 反复启动 → 同一条退出记录不重复上报（watermark 生效）。
- 边界：API < 30 无崩溃；trace 超 64KB 被截断；时钟回拨不导致重复/遗漏。
