# TGZJDV's Music · Windows 桌面客户端

WinUI 3（Windows App SDK 1.6）+ .NET 8 写的 Windows 桌面音乐客户端，对接线上后端 `https://api.tgzjdv.cn/api`。
界面中文、深色主题，配色抄 Android 版 `ui/theme/Theme.kt`（AppPrimary `#0EA5E9` / AppSurface `#121212` / AppSurface2 `#1E1E1E` / AppSurface3 `#2A2A2A` / AppText `#F5F5F5` / AppMuted `#A0A0A0`）。

---

## 构建

```powershell
cd G:\website\desktop
dotnet build -c Debug
```

首次构建会自动 `dotnet restore`（需要能访问 nuget.org）。

### 输出

```
G:\website\desktop\bin\Debug\net8.0-windows10.0.19041.0\win-x64\FamousMusic.exe
```

整个 `win-x64` 目录就是一个可分发单元（Windows App SDK 运行时已经随包复制进去）。

---

## 运行

**方式一：双击**

```
G:\website\desktop\bin\Debug\net8.0-windows10.0.19041.0\win-x64\FamousMusic.exe
```

**方式二：命令行**

```powershell
& "G:\website\desktop\bin\Debug\net8.0-windows10.0.19041.0\win-x64\FamousMusic.exe"
```

**方式三：开发期**

```powershell
cd G:\website\desktop
dotnet run -c Debug
```

### 运行时依赖

- Windows 10 1809（17763）或更高，x64。
- .NET 8 桌面运行时：**本构建是框架依赖**，需要机器装 `Microsoft.NETCore.App 8.0`。
  想做成完全免安装的单文件包，可另跑 `dotnet publish -c Release -r win-x64 --self-contained true`。
- **不需要**预装 Windows App Runtime —— 已设 `WindowsAppSDKSelfContained=true`，
  运行时会随 `win-x64` 目录一起分发。**不要**把这个属性改回 false：本机只注册了
  WindowsAppRuntime 1.3/1.4/1.5/1.7/1.8，没有 1.6，改回去会导致 exe 启动即弹
  “This application could not be started”。

---

## 目录结构

```
desktop/
├── FamousMusic.Desktop.csproj   手写工程文件（无 WinUI 模板，注意关键 MSBuild 属性，见文件内注释）
├── app.manifest                 PerMonitorV2 DPI 感知 + Win10/11 supportedOS
├── App.xaml / App.xaml.cs       应用入口；只保留最小 XamlControlsResources
├── MainWindow.xaml.cs           全部主界面布局（纯 C# 构建：左侧导航 + 内容区 + 底部播放条）
├── UiKit.cs                     主题色与控件工厂（歌曲卡片、歌曲行、胶囊按钮、封面占位）
├── WrapPanel.cs                 流式布局面板（WinUI 没有内置 WrapPanel），用于封面网格
├── Format.cs                    时长/相对时间格式化（对齐 Android util/Format.kt）
├── Data/
│   ├── Models.cs                全部 DTO，字段名严格照抄 Android Models.kt
│   └── ApiClient.cs             后端 API 客户端（端点、参数、错误处理对照 ApiClient.kt）
├── Models/SongItem.cs           UI 展示模型（封面 BitmapImage 惰性创建）
├── Services/
│   ├── Session.cs               登录会话，token 持久化到 %LOCALAPPDATA%\FamousMusic\session.json
│   └── PlayerService.cs         播放服务，包装 Windows.Media.Playback.MediaPlayer
└── Pages/
    ├── PageBase.cs              页面基类
    ├── DiscoverPage.cs          发现页（歌曲网格，自动翻页取全）
    ├── SearchPage.cs            搜索页（关键词搜索，自动翻页取全）
    ├── GenresPage.cs            分类页（曲风胶囊 + 歌曲列表）
    ├── PlaylistsPage.cs         歌单页（我的歌单 / 歌单详情 / 新建歌单）
    └── MePage.cs                我的页（登录 / 退出 / 我的收藏）
```

---

## 实现的功能

### 发现页
- 歌曲网格：封面 + 标题 + 歌手，悬停显示播放按钮，点击卡片区域播放
- 顶部「播放全部 / 随机播放 / 刷新」
- 首屏先拉第一页（50 首）快速出内容，再按 `page` 自动翻页补齐，状态栏显示「共 N 首 · 已加载 N 首」
- 后端 `/songs` 的 `limit` 被夹在 50，所以必须翻页才能拿到全部

### 搜索页
- 搜索框 + 搜索按钮，回车即搜
- 结果列表：序号 + 封面 + 标题 + 歌手·曲风 + 时长 + 播放按钮，点击整行播放
- 搜索同样走自动翻页，结果完整不截断；连续搜索会取消上一次请求

### 分类页
- 曲风胶囊（按歌曲数降序，带数量），点击切换
- 该分类下歌曲列表 + 「播放全部」

### 歌单页
- 「我的歌单」列表（名称 / 歌曲数 / 归属 / 创建时间）
- 点进歌单查看详情歌曲列表、播放全部
- 新建歌单（对话框输入名称，实时调后端）

### 我的页
- 邮箱 + 密码登录，token + 用户信息持久化到本地，下次启动免登录
- 登录态展示头像首字母、用户名、邮箱、头衔、管理员标记
- 退出登录（清本地凭据）
- 「我的收藏」歌曲列表 + 播放全部

### 播放
- 播放 / 暂停、上一首 / 下一首、单曲循环
- 进度条可拖动（按下时暂停刷新，松开后 seek 到目标位置）
- 进度条实时走时（250ms 刷新），显示当前位置 / 总时长
- 音量滑杆
- 底部播放条显示当前封面、标题、歌手
- 播放队列：从当前列表/网格上下文播放，上一首/下一首在队列内循环
- 「上一首」在播放超过 3 秒时先回到本曲开头（与 Android 版一致）
- 音频源直接用 `Windows.Media.Playback.MediaPlayer` + `MediaSource.CreateFromUri(streamUrl)`；
  `GET /songs/{id}/stream` 是 307 跳转到 OSS 预签名地址，MediaPlayer 会自动跟随

### 界面
- 左侧导航：发现 / 正在播放 / 搜索 / 分类 / 歌单 / 我的，选中项主色高亮（管理员额外显示 标签工具 / 导入歌曲）
- 底部播放条常驻（毛玻璃 + 悬浮圆角），左侧曲目区可点开播放页
- 深色主题（`RequestedTheme="Dark"`），Mica(BaseAlt) 背景，不支持时回退 Acrylic；
  内容区叠了一层主色极淡的氛围渐变，卡片统一玻璃底 + 细描边
- 中文界面，错误统一用 InfoBar 展示后端返回的 `{error}` 文案

---

## 2026-11 新增能力（歌词体系 / 管理员工具 / 视觉）

### 正在播放页（`Pages/NowPlayingPage`）
- 大封面 + 播放控制 + 进度 + 循环三态 + 工具区
- **歌词**：`Controls/LyricsView` 渲染，同屏多行（当前行放大高亮、上下行半透明）、长行两行内换行、
  当前行自动居中滚动，手动滚动 4 秒后恢复跟随
- **逐字歌词**：按 `docs/client-contracts.md` 1.1 解析 Enhanced LRC（行 `[mm:ss.xx]` + 字 `<mm:ss.xx>`），
  已唱片段主色、当前片段加粗；无字标签回退逐行；字标签解析失败整行退化逐行
- **歌词来源切换**：`GET /songs/:id/lyric-candidates` → 来源徽章 + 逐字/逐行 + 专辑 + 行数，
  点一条立即预览（横幅「预览中」+「返回当前歌词」）；**管理员**可「保存到服务器」
  （`POST /admin/songs/:id/lyric`）。旧后端没有 `candidates[].type` 时按文本含 `<数字:数字` 兜底判断
- **睡眠定时器**（`Services/SleepTimerService`）：15/30/45/60/90 分钟 + 播完当前曲目停止，
  生效时显示「⏳ 还剩 mm:ss」可取消；到点只 `Pause()`，不清播放队列

### 歌曲标签工具（管理员，`Pages/AdminTagsPage`）
- 管理端歌曲列表（`GET /admin/songs`，分页 + 关键词）
- 本地文件解析：`POST /admin/songs/:id/fetch-tags` → 勾选标题/歌手/流派/封面 → `PATCH .../tags`
- 网易云：`POST /admin/songs/:id/fetch-online-tags` → 单选候选 → `POST .../apply-online-tags`
- **应用前效果预览**：封面左右对比 + 字段前后对照表，勾选变化实时刷新，按钮带改动项数

### 联网导入歌曲（管理员，`Pages/ImportSongPage`）
- 搜索 → 预览（音源三态 `ok/unavailable/error`，error 带重试）→ 试听（独立 `MediaPlayer`，最多 30 秒）
- 保存改客户端直传：`prepare` → 流式下载（进度/可取消）→ 预签名 PUT 直传 OSS（进度）→ `commit`；
  `prepare` 不存在（404）自动回退旧 `save`；临时文件始终清理

### 打包（`publish.ps1`，不部署）
```powershell
cd G:\website\desktop
.\publish.ps1                 # dotnet publish + 自动分卷到 frontend/public/downloads
.\publish.ps1 -MaxVolumeMB 20 # 单卷更小（默认 24MiB，留给 Cloudflare Pages 25MiB 限制）
```
self-contained 发布压缩后约 60~70MB，按文件切分成多卷 `FamousMusic-<版本>-win-x64-partN.zip`，
脚本会打印每卷体积与 SHA256，并给出下载页 `file` / `extraFiles` 配置清单。

---

## 未实现 / 与 Android 版的差距

| 功能 | 状态 | 说明 |
|---|---|---|
| 歌词显示 / 逐字 / 来源切换 / 管理员保存 | 已实现 | 见上「正在播放页」 |
| 睡眠定时器 | 已实现 | 见上 |
| 标签工具 / 联网导入 | 已实现 | 仅管理员可见（导航项按 `is_admin` 显隐） |
| 动画封面 | 未做 | 手机端有旋转/呼吸效果，桌面端暂用静态封面 |
| 液态玻璃质感 | 部分实现 | WinUI 无对应库，用 Mica / Acrylic + 自绘玻璃底代替 |
| 歌曲上传 | 未做 | `Services/UploadService.cs` 已封装完整链路（presign → OSS → complete），缺 UI |
| 注册 / 找回密码 | 未做 | 需邮箱验证码流程（`/auth/send-code`、`/auth/register`、`/auth/reset-password`） |
| 歌曲详情页 / 评论 | 未做 | `/songs/{id}`、`/comments/song/{id}` 可用 |
| 收藏开关按钮 | 未做 | 能看收藏列表，但列表/播放条上没有「加心」按钮（`POST/DELETE /songs/{id}/favorite` 已在 `ApiClient` 里） |
| 歌单里加歌 / 删歌 / 删歌单 | 未做 | API 客户端已封装 `AddSong` 相关端点，UI 没接 |
| 均衡器 | 未做 | Android 版用系统 AudioEffect，Windows 端需 WASAPI/APO，成本高 |
| 桌面歌词 / 迷你模式 | 未做 | — |
| 全局媒体键 / SMTC | 未做 | 可用 `SystemMediaTransportControls` 补 |
| 自动更新 | 未做 | — |

---

## 技术备注（踩坑记录）

1. **没有 WinUI 项目模板**：`dotnet new list` 里没有 winui/winui3，VS 模板目录也是空的。所以 csproj 是手写的。

2. **`AppxMSBuildToolsPath` 必须显式指定**：`dotnet build` 用的 .NET SDK 不带 AppxPackage 的
   MSBuild 任务（`Microsoft.Build.Packaging.Pri.Tasks.dll` 只随 VS 提供）。不指定会报
   `MSB4062: 未能从程序集 ...\AppxPackage\Microsoft.Build.Packaging.Pri.Tasks.dll 加载任务 ExpandPriContent`。
   注意 `AppxMSBuildToolsPath` **结尾必须带反斜杠** —— WindowsAppSDK 的 targets 里是字符串拼接，
   少了反斜杠会拼出 `...\AppxPackageMicrosoft.Build.AppxPackage.dll`。

3. **`WindowsAppSDKSelfContained=true` 且必须显式给 RID**：否则报
   `WindowsAppSDKSelfContained requires a supported Windows architecture.`
   需要 `<PlatformTarget>x64</PlatformTarget>` + `<RuntimeIdentifier>win-x64</RuntimeIdentifier>`。

4. **XamlCompiler 会静默崩溃（现已定位真因）**：XamlCompiler.exe 直接 exit 1，
   且不给任何错误信息（`output.json` 里也只有 perf marker、无 ErrorCode）。
   两个触发源，按概率排序：

   a) **XAML 里有非法 XML 注释**（最常见，且完全静默）。XML 规范禁止注释体出现 `--`，
      例如 `<!-- ---- 左：当前曲目 ---- -->` 就是非法的。XamlCompiler 对此不报错、只 exit 1。
      **排查第一步永远是 XML 良构性检查**，比翻 output.json 有效得多：
      ```powershell
      Get-ChildItem -Recurse -Include *.xaml | ? { $_.FullName -notmatch '\\(bin|obj)\\' } | % {
        try { [xml]$x = Get-Content $_.FullName -Raw; "OK $($_.Name)" }
        catch { "INVALID $($_.Name): $($_.Exception.Message)" } }
      ```
   b) `_logs/` 等子目录里的 .xaml 草稿会被 SDK 默认 glob 收进编译，csproj 里用
      `<Page Remove="_logs\**" />` 排掉（已保留）。

5. **UI 是声明式 XAML**：`MainWindow.xaml` + `Pages/*.xaml`（每页一个 UserControl）+
   `Styles/Theme.xaml`（调色板/字体/按钮样式）+ `Styles/Templates.xaml`（共享 DataTemplate）。
   code-behind 只写事件与数据填充，不再手工 new 控件。

   注意两个 WinUI 细节：
   - 页面 code-behind 继承 `PageBase : UserControl`，所以 XAML 根元素必须写
     `<local:PageBase xmlns:local="using:FamousMusic.Desktop.Pages">`，
     写 `<UserControl>` 会因**分部类基类不一致**报 CS0263。
   - `Application.RequestedTheme` **不能在 `OnLaunched` 里赋值**（抛 COMException 0x80131515），
     深色主题要写在 `App.xaml` 的 `RequestedTheme="Dark"` 属性上。
   - `AutoSuggestBox` 会自己消费 Enter，回车搜索要挂 `QuerySubmitted`，挂 `KeyDown` 收不到。

6. **API 字段名全部照抄 Kotlin**：`cover_key` / `audio_key` / `lyrics_key` / `uploader_id` /
   `uploader_name` / `created_at` / `avatar_key` / `is_admin` 等，用 `[JsonPropertyName]` 显式映射。
   封面 URL = `{BASE}/songs/{id}/cover`（`cover_key` 为空时无封面），
   音频 URL = `{BASE}/songs/{id}/stream`（307 → OSS 预签名）。
