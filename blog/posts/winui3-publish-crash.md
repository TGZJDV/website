---
title: WinUI 3 发布的 exe 一启动就闪退，查到最后是 publish 少拷了三个文件
date: 2026-12-12
tags: Windows, WinUI3, 踩坑
summary: 自包含发布的 WinUI 3 程序在用户机器上双击就退出，事件日志里只有 Microsoft.UI.Xaml.dll 的 0xc000027b。真凶：dotnet publish 没有把应用自己的 .pri 和 .xbf 拷进输出目录。
---

症状很典型：程序在自己机器上跑得好好的，打包发给别人，双击 → 进程出现半秒就没了。没有报错框，什么都没有。

用户那边的事件日志里只有一条：

```
出错应用程序名称： FamousMusic.exe
出错模块名称： Microsoft.UI.Xaml.dll，版本 3.1.6.0
异常代码： 0xc000027b
```

`0xc000027b` 是 STATUS_STOWED_EXCEPTION —— WinRT 里未处理的异常（XAML 层抛出来的），但光看它完全不知道哪里错了。

## 第一步：让程序自己把错误写下来

`Application.UnhandledException` 里把异常记到文件。**关键：一定要单独记 `Message`**，因为 `XamlParseException` 的具体信息（哪个资源、第几行）只在 `Message` 里，`ToString()` 只有堆栈：

```csharp
UnhandledException += (_, e) =>
{
    var dir = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "FamousMusic");
    Directory.CreateDirectory(dir);

    var sb = new StringBuilder();
    var cur = e.Exception; var depth = 0;
    while (cur != null && depth++ < 6)
    {
        sb.AppendLine($"--- level {depth} ({cur.GetType().FullName}) ---");
        sb.AppendLine($"Message: {cur.Message}");
        sb.AppendLine($"HResult: 0x{cur.HResult:X8}");
        sb.AppendLine(cur.StackTrace ?? "(no stack)");
        cur = cur.InnerException;
    }
    File.AppendAllText(Path.Combine(dir, "crash.log"), sb.ToString());
};
```

再加上 `MainWindow` 的构造也包一层 try/catch，因为 XAML 解析发生在构造函数里：

```
[2026-12-11 21:59:38] Microsoft.UI.Xaml.Markup.XamlParseException: XAML parsing failed.
   at ... Microsoft.UI.Xaml.Application.LoadComponent(...)
   at FamousMusic.Desktop.MainWindow.InitializeComponent()
   at FamousMusic.Desktop.MainWindow..ctor()
```

## 第二步：对比「能跑的输出」和「不能跑的输出」

同一份代码，`dotnet build` 的输出目录能跑，`dotnet publish` 的输出目录就闪退。于是直接比文件列表：

```
bin\Release\...\win-x64\      FamousMusic.pri   ✅ 1301 KB
                              App.xbf           ✅
                              MainWindow.xbf    ✅

bin\Release\...\win-x64\publish\   FamousMusic.pri   ❌ 没有
                                   App.xbf           ❌ 没有
                                   MainWindow.xbf    ❌ 没有
```

**真凶找到了**：`dotnet publish` 没把 WinUI 的编译产物（应用资源 PRI 和 XAML 二进制 .xbf）拷过去。运行时 `InitializeComponent()` 找不到资源 → 抛 `XamlParseException` → 进程直接退出。

## 第三步：修在 csproj 里，而不是每次手工拷

```xml
<Target Name="CopyWinUIResourcesToPublish" AfterTargets="Publish">
  <ItemGroup>
    <_WinUIPublishRes Include="$(OutDir)$(AssemblyName).pri" />
    <_WinUIPublishRes Include="$(OutDir)*.xbf" />
  </ItemGroup>
  <Copy SourceFiles="@(_WinUIPublishRes)"
        DestinationFolder="$(PublishDir)"
        SkipUnchangedFiles="true"
        ContinueOnError="true" />
</Target>
```

改完再 publish，三个文件就都在了，程序在干净机器上也能起。

## 顺带发现的第二个坑：VC++ 运行库

同一个包里还没有 `msvcp140.dll` / `vcruntime140.dll` —— 因为**开发机装了 VC++ Redistributable**，所以本机测不出来，但干净 Windows 上会直接缺 DLL。Windows App SDK 是原生的，需要 VC 运行库。

解决办法是 app-local 部署（微软允许），把 DLL 一起放进程序目录，用户就不用装运行库了：

```xml
<Target Name="CopyWinUIResourcesToPublish" AfterTargets="Publish">
  <!-- 前面那段 pri/xbf ... -->
  <ItemGroup>
    <_VCRuntime Include="$(SystemRoot)\System32\msvcp140.dll" />
    <_VCRuntime Include="$(SystemRoot)\System32\vcruntime140.dll" />
    <_VCRuntime Include="$(SystemRoot)\System32\vcruntime140_1.dll" />
    <_VCRuntime Include="$(SystemRoot)\System32\concrt140.dll" />
  </ItemGroup>
  <Copy SourceFiles="@(_VCRuntime)" DestinationFolder="$(PublishDir)" ContinueOnError="true" />
</Target>
```

## 第四个坑：安装器里的「开发期自检」

打包用 Inno Setup。我为了防呆，在 `[Code] InitializeSetup` 里加了一段：

```pascal
if not FileExists(ExpandConstant('{#PublishDir}{#MyAppExeName}')) then
  MsgBox('未找到发布输出，请先 dotnet publish…', ...)
```

本意是提醒自己别忘了发布。结果这段代码**在用户机器上也会执行** —— 用户根本没有 `G:\website\desktop\...\publish` 这个路径，于是安装直接被拒。

> 教训：**任何「检查开发机路径」的代码都不能进正式安装包**。防呆要用**编译期**检查（`#if FileExists(...)`），不要用运行期。

## 最后的清单

WinUI 3 + 自包含发布，交付前务必检查输出目录里有：

- [ ] `FamousMusic.pri`（应用资源）
- [ ] `App.xbf` / `MainWindow.xbf`（编译后的 XAML）
- [ ] `msvcp140.dll` / `vcruntime140.dll` / `vcruntime140_1.dll` / `concrt140.dll`（VC 运行库）
- [ ] `Microsoft.ui.xaml.dll` 和 WinAppSDK 的原生 DLL（自包含会自动带）

以及两个「只在干净机器上才暴露」的检查项：

- [ ] 在没有装 .NET / VS / Windows App SDK 的**干净虚拟机**里装一遍
- [ ] 用非管理员账号、从「下载」目录双击安装一遍（验证签名 / SmartScreen 与权限）

这三个文件少一个，症状都是「双击闪退、没有任何提示」—— 而真正的错误信息，得靠你自己写进 crash.log 里才能看到。
