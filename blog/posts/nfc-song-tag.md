---
title: 一张 NFC 贴纸让手机自动播放指定歌曲
date: 2026-12-12
tags: Android, NFC, 项目记录
summary: 在自己的音乐 App 里加「歌曲写入 NFC 标签」：贴一下歌卡，手机自动打开 App 并播放那首歌。顺带讲清楚 NDEF、App Links 和它们在各家 ROM 上的坑。
---

需求很朴素：我想做几张「歌卡」——一张 NFC 贴纸，贴在专辑封面或者盒子上，手机一贴就自动播放对应的歌。

做完之后是这样：在 App 里进歌曲详情 → 写入 NFC 标签 → 贴一下手机背面 → 之后任何时候贴这张标签，都会打开 App 直接播那首歌。

## 一、NFC 标签里到底存什么

NFC 贴纸（常见 NTAG213/215/216）本质是一小块可写的存储，标准格式叫 **NDEF**。我们要存的东西只有一条 **URI 记录**（NDEF URI Record），也就是一个网址。

关键决定：这个网址写什么？

| 方案 | 优点 | 缺点 |
|---|---|---|
| 自定义 scheme `tgzjdvmusic://song/123` | 不需要任何验证，装了 App 就一定进 App | 没装 App 时贴卡毫无反应 |
| `https://music.tgzjdv.cn/song/123`（App Links） | 没装 App 会打开网页版，体验完整 | 需要系统「域验证」通过，否则会被浏览器抢走 |

我一开始只写了 https，结果在部分机器上贴卡直接跳浏览器 —— 因为 **App Links 的域验证没通过**。

## 二、App Links 为什么会验证失败

App Links 的机制是：App 声明一个域名（`android:autoVerify="true"`），系统安装后会去

```
https://music.tgzjdv.cn/.well-known/assetlinks.json
```

拿一份 JSON，比对里面的包名和**签名证书 SHA-256 指纹**。对上了才认为这个域名归你，之后点链接才直接进 App。

这个文件长这样：

```json
[
  {
    "relation": ["delegate_permission/common.handle_all_urls"],
    "target": {
      "namespace": "android_app",
      "package_name": "com.tgzjdv.music",
      "sha256_cert_fingerprints": ["59:8E:AF:02:...:93:96"]
    }
  }
]
```

两个常见坑：

1. **指纹要用 release 签名证书的**，不是 debug 的。用 debug 指纹的话，装 release 包就会验证失败。
2. 系统验证是**异步**的，且会缓存结果。可以用命令看状态：

```bash
adb shell pm get-app-links com.tgzjdv.music
```

输出里的 `Domain verification state: music.tgzjdv.cn: 1024` 就表示**没通过**（`verified` 才算成功）。
等不及的话可以手动触发重试：

```bash
adb shell pm verify-app-links --re-verify com.tgzjdv.music
```

## 三、最终的方案：一个标签写两条记录

既然 App Links 不可靠，那就别只依赖它 —— **一个 NDEF 消息里放两条 URI 记录**，按优先级排：

```
记录 1: tgzjdvmusic://song/61        ← 装了 App 就一定命中
记录 2: https://music.tgzjdv.cn/song/61   ← 没装 App 时由浏览器打开网页版
```

系统解析 NDEF 时会**按顺序找第一个有应用能处理的记录**，所以：

- 装了 App → 记录 1 命中，直接进 App
- 没装 App → 记录 1 没人处理，落到记录 2，浏览器打开网页版

代码上就是：

```kotlin
val message = NdefMessage(
    arrayOf(
        NdefRecord.createUri("tgzjdvmusic://song/$songId"),
        NdefRecord.createUri("https://music.tgzjdv.cn/song/$songId"),
    )
)
```

> ⚠️ 注意：`NdefRecord.createUri()` 对 **https** 链接会自动附加一条 `android.com:pkg` 记录（AAR），用来强制指定包名。所以解析 intent 时要记得从 `EXTRA_NDEF_MESSAGES` 里兜底取 URI，而不是只看 `intent.data`。

## 四、写入侧：安卓的 NFC 有几种坑

写入用 `enableReaderMode`（比前台调度更适合一次性写入）：

```kotlin
nfcAdapter.enableReaderMode(activity, { tag ->
    val ndef = Ndef.get(tag)
    if (ndef != null) {
        ndef.connect()
        ndef.writeNdefMessage(message)
    } else {
        NdefFormatable.get(tag)?.apply { connect(); format(message) }  // 空白标签
    }
    nfcAdapter.disableReaderMode(activity)   // 一次只写一张
}, FLAG_READER_NFC_A or FLAG_READER_NFC_B or FLAG_READER_NFC_F or FLAG_READER_NFC_V, null)
```

踩过的坑：

| 现象 | 原因 |
|---|---|
| `Ndef.get(tag)` 一直是 null | 用了 `FLAG_READER_SKIP_NDEF_CHECK`，系统不解析 NDEF，Tag 上就没有 Ndef 技术对象 |
| 写一半报 `TagLostException` | 手机和标签贴得不够稳，松手太早——**提示用户「贴稳 1 秒」** |
| 报容量不足 | 常见 NTAG213 只有 144 字节，两条 URI 记录（含 AAR）大概 90~110 字节，够用但要校验 |
| 写完没反应 | 只写了 NDEF 没格式化（空白标签必须 `NdefFormatable.format()`） |

## 五、打开 App 之后还要「播放」，这里最容易翻车

贴卡启动通常是**冷启动**：Activity 起来、`MediaController` 还没连上播放服务。这时候直接调播放接口会静默失败。

我的做法是：解析到 songId 后先放进一个 `StateFlow`（`DeepLinkBus`），等播放器连上（最多等 5 秒）再真正 `playSong`：

```kotlin
// 解析 intent（onCreate 与 onNewIntent 都要处理）
DeepLinkBus.push(songId)

// AppRoot 里
LaunchedEffect(Unit) {
    DeepLinkBus.pendingSongId.collect { id ->
        id ?: return@collect
        DeepLinkBus.consume()
        val song = ApiClient.songDetail(id)
        withTimeout(5000) { PlayerManager.awaitConnected() }
        PlayerManager.playSong(song)
        nav.navigate(Routes.PLAY) { launchSingleTop = true }
    }
}
```

实测：`am start -d tgzjdvmusic://song/61` 之后，`dumpsys media_session` 里能直接看到

```
state=PlaybackState {state=PLAYING(3), ...}
metadata: description=Popcorn (Radio Mix), Crazy Frog
```

## 小结

- NFC 歌卡的核心就是**一条 NDEF URI 记录**，难点不在 NFC，而在「怎么让系统把链接交给你的 App」
- **App Links 靠不住时，双记录（自定义 scheme + https）是最稳的折中**
- 冷启动要等播放器就绪，别急着调播放
- 标签成本几毛钱一张（NTAG213 足够），做出来手感意外地好

下一步我想试试把「歌单」也写成标签 —— 一条 URI 带上 `playlist/7`，贴一下就播整个歌单。
