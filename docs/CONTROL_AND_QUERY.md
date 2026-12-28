# Qiny 音量 / 元数据 / 通知与链路查询接口参考

本文档面向使用 Qiny 的开发者，集中说明 **USB 独占音量策略与控制**、**元数据与封面查询/通知展示**、**全链路只读查询** 的公开接口、返回值语义、线程要求与自由度边界。

涉及模块与包名：

| 模块 | 主要公开入口 | 包名 |
| --- | --- | --- |
| `:qiny-usb`（可选） | `UsbAudioOutput`、`ExclusiveVolume`、`ExclusiveVolumeScale`、`ExclusiveVolumePolicy`、`UsbAudioChainSnapshot` | `io.github.qiny.usb.pipeline` / `io.github.qiny.usb` |
| `:qiny-media`（可选） | `QinyMediaService`、`QinyMediaBridge`、`QinyNotificationConfig`、`QinyMediaMetadata`、`QinyTrackMetadataLoader`、`QinyExternalVolume` | `io.github.qiny.media` |
| `:qiny-tag`（可选） | `QinyTags`、`TagField`、`TrackTagFields`、`FileTagSource` | `io.github.qiny.tag` |

依赖关系约束：`qiny-media` 不依赖 `qiny-usb`，`qiny-usb` 也不依赖 `qiny-media`；两者通过 `QinyExternalVolume` 接口在宿主侧（或 Demo）自由拼装。

---

## 1. 快速上手：零胶水接入

```kotlin
// 1. USB 独占输出（内建硬件音量优先 + 数字回退 + 音量持久化 + 全链路状态）
val usbOutput = UsbAudioOutput(
    context = applicationContext,
    onStateChanged = { state -> /* 可选：接管/授权/等待 UI 提示 */ },
    onRouteChanged = { route -> /* 可选：共享 / 独占切换提示 */ },
)

// 2. 交给播放器
val player = QinyPlayer(
    context = this,
    QinyPlayerConfig(
        sink = usbOutput.sink,
        decoderPlugins = listOf(LosslessDecoderFactory), // 可选：qiny-native
    ),
)
usbOutput.bind(player)
usbOutput.setEnabled(true)

// 3. 媒体通知：标题/艺术家/专辑/封面自动从内嵌标签读取，不写死也不用手动查
QinyMediaService.install(
    player = { player },
    notificationConfig = { context ->
        QinyNotificationConfig(
            smallIcon = R.drawable.ic_notification, // 宿主提供小图标即可
            contentIntent = /* 可选点击跳转 PendingIntent */ null,
            autoLoadMetadata = true,          // 默认 true
            fallbackArtworkToAppIcon = false, // 默认 false：无内嵌封面时不伪造专辑封面
        )
    },
    metadata = null,             // 关键：传 null 让库自动读标签并合并队列兜底
    externalVolume = myExternalVolumeOrNull, // 见第 3.5 节：接入后机身音量键/系统音量面板直接控独占音量
)
```

---

## 2. 独占音量：策略、档位、单位与回退结论

### 2.1 三级自回退模型

1. **DAC 硬件音量（`HARDWARE`）**：接管 DAC 后读取 UAC 音量区间 `HardwareVolumeRange(min, max, res)`，预演目标档位（有用户历史设置用历史设置，否则取区间自下而上的 **25%** 并按设备步进对齐）。**先把值写进设备成功，才把软件增益切为 `null`**，不会出现「软件满幅 × 设备高音量」的爆音窗口。
2. **独占数字音量（软件衰减）**：以下任一情况自动接管 PCM 软件缩放：
   - 当前无 DAC 会话（未接入/已让出/归还中）；
   - DAC 未声明可写音量单元或读不到区间；
   - 首次写硬件音量失败；
   - 调档后写硬件音量失败（若用户期间又调了不同值，先按最新值补写一次，仍失败才回退）。
   数字音量范围为 **-80dB ~ 0dB**，默认 **-30dB**，步进 **0.5dB**。数字与硬件档位**独立保存**，互不覆盖。
3. **共享 AudioTrack 路由**：独占流建不起来或写出失败时，`OutputSinkRouter` 按原规格重配共享端继续播余量，归还 USB 接口，音量回到系统本地音量。

### 2.2 单位约定

- 所有 `*Units` 字段单位均为 **1/256 dB**（例：`-30dB = -7680 units`，`0.5dB = 128 units`）。
- 转换工具：
  - `fun formatVolumeDb(units: Int): String` → 例：`formatVolumeDb(-7680)` 返回 `"-30 dB"`，`formatVolumeDb(128)` 返回 `"0.5 dB"`。

### 2.3 `ExclusiveVolumePolicy`（策略结论枚举）

| 枚举值 | 含义 | 软件 PCM 增益状态 |
| --- | --- | --- |
| `HARDWARE` | DAC 硬件音量已成功接管 | 不叠加（`softwareGain() == null`） |
| `DIGITAL_HARDWARE_DISABLED` | 调用方主动关闭硬件音量优先 | 应用数字音量 |
| `DIGITAL_NO_SESSION` | 当前无接管中的 DAC 会话 | 应用数字音量 |
| `DIGITAL_NO_HARDWARE_RANGE` | 设备无可用音量控制区间（自动回退） | 应用数字音量 |
| `DIGITAL_HARDWARE_WRITE_FAILED` | 硬件写入失败（自动回退防炸耳） | 应用数字音量 |

> 展示「硬件音量是否生效」请读 `isHardwareControlled`（或 `policy == ExclusiveVolumePolicy.HARDWARE`），不要只看开关。

### 2.4 `ExclusiveVolumeScale` 返回字段

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `currentUnits` / `minUnits` / `maxUnits` | `Int` | 当前/最小/最大生效音量（1/256 dB） |
| `stepUnits` | `Int` | 当前生效步长（1/256 dB；连续硬件区间按约 100 档自适应） |
| `currentStep` / `minStep` / `maxStep` | `Int` | 档位序号（`minStep` 恒为 `0`）；数字模式范围 `0..160`，硬件模式随设备区间与步长变化 |
| `isHardwareControlled` | `Boolean` | 当前是否由硬件音量承担 |
| `policy` | `ExclusiveVolumePolicy` | 当前策略结论（含回退原因） |
| `fraction` | `Float`（只读计算） | 归一化进度 `0..1`，可直接喂给普通浮点 Slider |
| `label` / `minLabel` / `maxLabel` | `String`（只读计算） | 分贝显示文本，如 `"-30 dB"` |
| `labelForStep(step)` | `String` | 给定档位序号的分贝文本 |

---

## 3. `UsbAudioOutput` 控制与查询接口

### 3.1 构造期自由度参数

`UsbAudioOutput` 构造函数中与控制/策略相关的参数（其余路由/异常回调从略）：

```kotlin
UsbAudioOutput(
    context: Context,
    appVolume: (() -> Float?)? = null,               // 自定义软件音量来源；null = 用内建 ExclusiveVolume
    hardwareVolumeControlled: (() -> Boolean)? = null, // 自定义「硬件已接管」判断；null = 用内建状态
    softwareGainActive: () -> Boolean = { false },   // 响度均衡等额外软件增益是否启用（影响档位选择）
    preferHardwareVolume: Boolean = true,            // 初始是否硬件音量优先
    persistVolume: Boolean = true,                   // 是否自动持久化音量到库私有 SharedPreferences
    onVolumeScaleChanged: (ExclusiveVolumeScale) -> Unit = {}, // 主线程回调，与 volumeScaleState 同步
)
```

### 3.2 音量查询接口（同步读取，立即返回）

| 接口 | 返回类型 | 说明 |
| --- | --- | --- |
| `volumeScale()` | `ExclusiveVolumeScale` | 当前完整刻度快照 |
| `volumeScaleState` | `StateFlow<ExclusiveVolumeScale>` | 刻度与策略变化流（可直接用于 Compose `collectAsStateWithLifecycle`） |
| `minVolumeUnits` / `maxVolumeUnits` / `currentVolumeUnits` | `Int` | 最小/最大/当前音量（1/256 dB） |
| `minVolumeStep` / `maxVolumeStep` / `currentVolumeStep` | `Int` | 最小/最大/当前档位序号 |
| `isHardwareVolumePreferred` | `Boolean` | 「硬件音量优先」开关状态（偏好，不代表已成功接管硬件） |

### 3.3 音量调节接口（可在主线程调用）

| 接口签名 | 返回值 | 行为说明 |
| --- | --- | --- |
| `setVolumeStep(step: Int): Boolean` | 内存目标档位是否发生改动（同值或越界被钳制后与原值相同返回 `false`） | 按当前生效模式写入数字或硬件目标档位；越界自动钳制到 `0..maxStep`。若当前是硬件模式，立即更新内存值并切到 IO 线程串行写设备 |
| `setVolumeFraction(fraction: Float): Boolean` | 同上 | 按 `0..1` 比例换算到当前 `[minStep, maxStep]` 最近档位后调用 `setVolumeStep` |
| `adjustVolume(direction: Int): Boolean` | 同上 | 相对当前步序号加减 `direction` 档（如 `+1` / `-1`） |
| `setHardwareVolumePreferred(preferred: Boolean)` | `Unit` | 关闭时**立即**切回数字音量并释放硬件区间；开启时立即对当前 DAC 重新执行「读区间 → 预演 → 写设备 → 接管」 |
| `refreshExclusiveVolumePolicy()` | `Unit` | 手动触发一次当前 DAC 硬件区间重读与接管尝试 |

**关于异步结果与返回值的约定（重要）**：
- `setVolumeStep` 的 `Boolean` 返回值只表示**本次内存目标档位是否改变**，不等待 USB 控制传输结束（控制传输在 IO 线程串行执行，单次超时上限 1s，不阻塞 UI）。
- 若硬件写入随后失败，库会自动回退到数字音量；调用方订阅 `volumeScaleState`（或 `onVolumeScaleChanged`）即可收到更新后的 `isHardwareControlled = false`、`policy = DIGITAL_HARDWARE_WRITE_FAILED` 快照。

### 3.4 独占开关、选路与会话生命周期

| 接口 | 返回 | 说明 |
| --- | --- | --- |
| `setEnabled(enabled: Boolean)` | `Unit` | 打开/关闭独占总开关（打开发起授权/接管；关闭先拆流归还设备） |
| `bind(player: QinyPlayer)` | `Unit` | 绑定播放器（启用播放中接管/改道与链路信息采集）；重复绑定自动替换旧订阅 |
| `close()` | `Unit` | 归还设备、停止路由并释放内部协程资源（调用后不可再用） |
| `currentRoute` | `OutputRoute`（`SHARED` / `USB_EXCLUSIVE`） | 当前实际输出路由 |
| `outputSpec` | `AudioStreamSpec?` | USB 独占写出规格（非独占或未建流为 `null`） |
| `currentSession()` | `UsbExclusiveDac?` | 当前接管会话；未接管为 `null` |
| `releaseSuspendedClaim()` / `reclaimSuspendedClaim()` | `Unit` | 暂挂交还 / 起播收回独占设备（保留开关与授权） |
| `yieldForUnsupportedTrack()` / `onStreamFailed()` | `Unit` | 本曲不兼容主动让出 / 链路失效上报归还 |

### 3.5 把独占音量接入机身音量键 / 系统音量面板（`QinyExternalVolume`）

在 `qiny-media` 定义、无需 `qiny-usb` 反向依赖的通用接口：

```kotlin
interface QinyExternalVolume {
    /** 发出非 null 时 MediaSession 走远端音量（音量键、蓝牙、系统音量面板）；发出 null 时归还系统本地音量 */
    val scale: StateFlow<QinyVolumeScale?>
    fun setStep(step: Int)
    fun adjustVolume(direction: Int)
}

data class QinyVolumeScale(
    val minStep: Int,     // 自定义下限也可以非 0，桥接内部自动偏移换算
    val maxStep: Int,
    val currentStep: Int,
)
```

- 接入方式一：`QinyMediaService.install(..., externalVolume = myImpl)`。
- 接入方式二（宿主自建 Service 或运行期动态切换）：直接修改 `bridge.externalVolume = myImpl`（可随时赋回 `null` 或让 `scale` 发 `null` 归还系统）。
- 自由度说明：`QinyExternalVolume` 不只服务 USB——你也可以把任何自己的外部功放/DSP/音量控制器包装成它交给 MediaSession。

### 3.6 底层 DAC 直通接口（绕过策略自由读写）

通过 `usbOutput.currentSession()` 拿到 `UsbExclusiveDac?` 后可直接调用：

| 接口 | 返回类型 | 线程要求 / 说明 |
| --- | --- | --- |
| `hardwareVolumeRange()` | `HardwareVolumeRange?`（`min/max/res`，1/256 dB） | **必须在 IO/工作线程**（含 USB `controlTransfer`，最长 1s 超时） |
| `readHardwareVolume()` | `Int?`（设备当前硬件音量，1/256 dB；读不到为 `null`） | 必须在 IO 线程 |
| `setHardwareVolume(value: Int)` | `Boolean`（是否全部目标声道写成功） | 必须在 IO 线程；不要与库内自动写并发乱序调用 |
| `declaredCapabilities()` | `UsbExclusiveDeviceInfo?`（设备名、支持采样率、编码、声道、UAC 版本） | 首次读取可能查时钟，建议 IO 线程；库在接管同步时已缓存并放入链路快照 |
| `formats` / `clockVerification` | `List<UsbAudioOutputFormat>` / `ClockVerification` | 设备声明的播放格式列表 / 最近一次采样率核验结果 |

> 如果调用 `setHardwareVolume` 完全自管硬件音量，建议配合构造函数 `appVolume = { 1f }`、`hardwareVolumeControlled = { true }` 告知写出端「软件不再做衰减」，避免两套硬件写入互相打架。

---

## 4. 全链路查询接口（原始 → 解码 → 输出 → 设备 → 位完美）

### 4.1 两种查询方式

1. **订阅状态流**：`usbOutput.chainSnapshot: StateFlow<UsbAudioChainSnapshot>`
2. **立即主动查询**：`usbOutput.queryAudioChain(): UsbAudioChainSnapshot`
   - 同步刷新平台混音采样率与内部最新状态，返回一份不可变 `UsbAudioChainSnapshot`；
   - **不发 USB 控制请求、不阻塞**，可在任意线程调用（结果建议回主线程用于 UI）。

### 4.2 `UsbAudioChainSnapshot` 字段说明

| 字段 | 类型 | 内容 |
| --- | --- | --- |
| `source` | `UsbChainSourceInfo` | 原始/容器侧：`mediaId`、`sourceKey`、`formatLabel`（如 `FlacStreamFormat`）、`sampleRate`、`bitDepth`、`channels`、`durationUs` |
| `decoded` | `UsbChainDecodedInfo?` | 解码侧：`decoderName`、`sampleRate`、`bitDepth`、`encoding`（`PcmEncoding`）、`channels`；未开流为 `null` |
| `output` | `UsbChainOutputInfo` | 输出侧：`trackSpec`（写出端请求/协商规格）、`deviceSpec`（换算到设备后的真实规格）、`platformMixSampleRate`（系统混音速率，通常 48000）、`encoding`、`resampled`（解码速率与输出设备速率不一致即 `true`） |
| `route` | `OutputRoute` | `SHARED` 或 `USB_EXCLUSIVE` |
| `usbExclusiveRoute` | `Boolean`（计算属性） | 等价于 `route == OutputRoute.USB_EXCLUSIVE` |
| `usbEnabled` / `usbClaimed` | `Boolean` | 独占开关是否打开 / DAC 是否已被本应用接管 |
| `usbState` | `UsbExclusiveState` | `Disabled` / `AwaitingDevice` / `AwaitingPermission` / `Active(deviceName)` |
| `deviceName` | `String?` | 已接管的 DAC 名称（未接管为 `null`） |
| `deviceInfo` | `UsbExclusiveDeviceInfo?` | DAC 声明能力：`name`、`supportedSampleRates`、`supportedEncodings`、`channelCount`、`uacVersion`（IO 预读后缓存；未读到为 `null`） |
| `bitPerfect` | `BitPerfectStatus` | `verified`、`reason`（`BitPerfectReason`）、时钟核验 `clock`、负载审计 `payloadAudit`、传输丢失统计 `transportLoss` |
| `volume` | `ExclusiveVolumeScale` | 当前音量刻度与策略结论（与第 2 节一致） |
| `lastExclusiveFailure` | `String?` | 最近一次独占建流/写出/不支持失败的消息（新接管或重开开关成功前用于诊断展示） |

`BitPerfectStatus.reason`（`BitPerfectReason`）按判定优先级排列：
`NONE`（位完美成立）、`SHARED_OUTPUT`（当前走共享混音，非独占路由时统一报此项）、`STREAM_INACTIVE`、`CLOCK_UNVERIFIED`（采样率未回读核验）、`RESAMPLED`（重采样）、`SOFTWARE_VOLUME`（软件数字音量衰减/静音）、`GAIN_APPLIED`（转场/增益改写了样本）、`TRANSPORT_LOSS`、`PAYLOAD_AUDIT`。

> 注意：当硬件音量回退到数字音量且衰减值不为 1.0 时，PCM 确实被软件缩放，因此 `bitPerfect.reason` 变为 `SOFTWARE_VOLUME` 是符合事实的预期行为，不是异常。

---

## 5. 元数据与通知：查询、控制与自由度

### 5.1 界面/列表主动查询真实元数据与封面（`QinyTrackMetadataLoader`）

```kotlin
// 方式 A：按播放队列项查询
val meta: QinyMediaMetadata = QinyTrackMetadataLoader.load(
    context = context,
    item = player.state.value.currentItem!!,
    artworkSizePx = 256, // 可选：解码并居中裁成的方形封面边长（默认 64dp 对应像素）
)

// 方式 B：只给数据源地址（本地绝对路径、file:// 或 SAF content://）
val meta2: QinyMediaMetadata = QinyTrackMetadataLoader.load(
    context = context,
    sourceKey = "content://...",
    fallbackTitle = null,
    fallbackArtist = null,
)
```

- 返回值 `QinyMediaMetadata`：`title`、`artist`（为空时回退读 `ALBUM_ARTIST`）、`album`、`artwork`（`Bitmap?`，居中方形裁剪）、`durationMs`（loader 不单独读时长，通常为 `null`；通知桥接会自动用 `player.state.durationUs` 补齐）。
- 内部顺序：`qiny-tag` 内嵌标签 → 缺失字段或封面用 `MediaMetadataRetriever` 补齐 → `fallbackTitle` / `fallbackArtist` → 文件名（去扩展名）。读取与解码内部自动切到 `Dispatchers.IO`。
- 支持来源：本地路径、`file://`、`content://`（经 ContentResolver 文件描述符 + FileChannel 绝对位置读取，WAV 尾部 `ID3 ` 块无需先拷入内存）；不可定位随机读的流式 URI 自动退 `MediaMetadataRetriever`。
- **权限前提**：`content://` 必须有系统授予的读取权限（SAF 选曲回调默认带一次性/可持久化授权，应用内长按或重进时建议 `takePersistableUriPermission`；直接拼未授权的 MediaStore URI 会被系统抛 `SecurityException`，此时 loader 安全降级到兜底字段而不会崩溃）。

### 5.2 全量标签字段查询（歌词、ReplayGain、流派等）

`QinyTrackMetadataLoader` 面向展示取「标题/艺术家/专辑/封面」；如需歌词、作曲家、日期、ReplayGain 等全量字段，直接用纯 JVM 的 `qiny-tag`：

```kotlin
// 本地文件：
val snapshot = QinyTags.read(FileTagSource(file))
val title = snapshot.fields[TagField.TITLE]
val album = snapshot.fields[TagField.ALBUM]
val rg = snapshot.fields[TagField.REPLAY_GAIN_TRACK_GAIN]
val coverRawBytes: ByteArray? = snapshot.cover
val lyrics: String? = snapshot.lyrics
```

### 5.3 通知与 MediaSession 元数据的覆盖自由度

优先级规则：**宿主显式传入的非空字段 > 内嵌标签字段 > 队列项字段（`QinyMediaItem.title` / `artist`）> 文件名兜底**。按字段独立合并（例如只覆盖 `artwork` 不会把内嵌读出的 `title`/`artist` 清空）。

```kotlin
// 情况 1：完全交给库自动读取（推荐）——metadata 回调传 null 或不传
QinyMediaService.install(player = { player }, notificationConfig = { config }, metadata = null)

// 情况 2：只覆盖某几项（例如在线曲目的网络封面或指定副标题）
bridge.updateMetadata(
    metadata = QinyMediaMetadata(title = "自定义标题", artwork = myBitmap),
    mediaId = player.state.value.currentItem?.mediaId, // 默认绑定当前曲目；传 null 表示对后续所有曲目生效
)
// 撤销显式覆盖、恢复纯内嵌标签：
bridge.updateMetadata(null)

// 情况 3：完全不想要库自动读标签（所有字段自己控制）
// QinyNotificationConfig(..., autoLoadMetadata = false)
```

其他公开控制接口：

| 接口 | 说明 |
| --- | --- |
| `bridge.notification`（`Notification?`） | 最近发布的通知，或按当前状态即时构建（可用于自定义前台服务 `startForeground`） |
| `bridge.mediaSession`（`MediaSessionCompat`） | 底层媒体会话句柄，可自行扩展队列、自定义动作等 |
| `bridge.republish()` | 立即按当前状态重新发布一次会话与通知 |
| `bridge.start()` / `bridge.close()` | 启动状态收集 / 释放桥接资源（关闭会话、退出前台、清理通知） |
| `bridge.invalidateMetadataCache(mediaId: String? = null)` | 文件标签或封面被写入修改后调用：清缓存并立即重读当前项；`null` 清空全部缓存 |

### 5.4 通知配置项（`QinyNotificationConfig`）

| 参数 | 默认值 | 作用 |
| --- | --- | --- |
| `smallIcon` | 必填 | 状态栏小图标资源 id（Android 要求非透明资源才有状态栏小图标；Demo 沿用忆潮透明小图标方案） |
| `contentIntent` | `null` | 点击通知/锁屏跳转的 `PendingIntent` |
| `channelId` / `channelName` | `"qiny_playback"` / `"播放控制"` | 通知渠道（已存在不覆盖用户设置） |
| `notificationId` | `0x51494E59` | 通知与前台服务共用 id |
| `showStopAction` / `showNextPrevious` | `false` / `true` | 是否显示停止 / 上一首下一首按钮 |
| `actionIntentFactory` | `null` | 自定义 Service 时映射动作 PendingIntent |
| `autoLoadMetadata` | `true` | 是否自动异步读取内嵌标签与封面补齐字段 |
| `fallbackArtworkToAppIcon` | `false` | 无真实封面时是否用应用图标做 `largeIcon`（关闭时不设置 `largeIcon`） |

MediaSession 中写入的字段：`METADATA_KEY_MEDIA_ID`、`TITLE`、`ARTIST`、`ALBUM`、`ART` 与 `ALBUM_ART`（同一张封面位图）、`DURATION`；通知紧凑视图动作顺序为上一首、播放/暂停、下一首（停止按钮不放入紧凑视图）。

---

## 6. 线程与生命周期速查表

| 操作类别 | 线程要求 |
| --- | --- |
| `UsbAudioOutput.setVolumeStep / setVolumeFraction / adjustVolume / setHardwareVolumePreferred` | 任意线程（建议主线程）；USB 控制写自动切 IO 串行执行 |
| `UsbAudioOutput.queryAudioChain / volumeScale` 及各音量查询属性 | 任意线程，立即返回 |
| `usbOutput.currentSession()?.hardwareVolumeRange / readHardwareVolume / setHardwareVolume` | **必须工作/IO 线程**，会阻塞等设备 USB 应答（超时 1000ms） |
| `QinyTrackMetadataLoader.load(...)` | 任意协程上下文调用，内部自动在 `Dispatchers.IO` 读写与解码 |
| `QinyTags.read(FileTagSource(...))` | **必须在 IO/工作线程**（纯 JVM 阻塞式随机读） |
| `QinyMediaBridge` 各方法 / `externalVolume` 赋值 | 主线程（`QinyMediaService` 内部已用主线程协程作用域驱动） |

---

## 7. 共享输出重采样与采样率校验（0.0.4）

默认共享输出把源采样率直接交给 `AudioTrack`，由系统 AudioFlinger 重采样到主输出率。接入原生重采样器后，源采样率与主输出混音采样率不同时由应用先对齐到主输出率再以浮点轨输出（源位深原样进核、增益仍由内层施加）；源率等于主输出率或走蓝牙 / HDMI / USB 等独立通路时直通交给系统。

```kotlin
val player = QinyPlayer(
    context = this,
    QinyPlayerConfig(
        decoderPlugins = listOf(LosslessDecoderFactory),
        sharedResamplerFactory = NativePcmResamplerFactory, // io.github.qiny.nativecodec.resample；默认 null = 直通
    ),
)
```

- 重采样接口与工厂：`io.github.qiny.core.resample.PcmSampleResampler` / `PcmResamplerFactory` 在 `qiny-core`（纯 JVM，便于单测替换）；`qiny-native` 提供 `NativePcmResamplerFactory` 与原生 `PcmResampler`，旧包名 `io.github.qiny.nativecodec.resample.PcmSampleResampler` / `ResamplerFilter` 保留 `typealias` 兼容。
- `QinyPlayerState.appResampling: Boolean`：默认共享输出当前是否正由应用重采样；`UsbAudioOutput` 的共享分支内置同一装饰器（直接用 `qiny-native` 的重采样器），其链路是否重采样可看 `UsbAudioChainSnapshot.output.resampled`。
- 主输出采样率判定 `PrimaryOutputSampleRate`（`io.github.qiny.player.output`）：Android 13+ 以媒体属性对应的实际输出设备为准，读不到时回退全部已连接输出设备；独立通路设备在位时返回 `null` 直通。
- 容器采样率校验 `io.github.qiny.core.container.PlausibleSampleRate`（7350–768000 Hz）：MP4 AAC 显式采样率与 ALAC cookie 采样率失真时拦截；ALAC cookie 不可信时回退样本入口采样率，仍不可信则按损坏容器拒绝。
