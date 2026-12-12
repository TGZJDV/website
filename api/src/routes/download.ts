// ============================================================
// 客户端下载：发布表（元数据）
//
// 两类安装包，托管方式不同：
//
// 1) Android APK —— Cloudflare Pages 同源托管（frontend/public/downloads/）。
//    不能放 OSS：阿里云禁止通过 OSS 默认域名分发 .apk，会返回
//    ApkDownloadForbidden（"please use CNAME instead"）；绑自定义域名又需要 ICP 备案。
//
// 2) Windows 安装包（Inno Setup 单文件 exe）—— 阿里云 OSS + 临时签名 URL。
//    OSS 允许分发 .exe；但 Inno 安装包 40MB+ 超过 Pages 单文件 25MiB 限制，
//    且桶级「阻止公共访问」开着（桶里还有歌曲/封面，不能整体公开），
//    所以提供 302 跳转端点，现场生成 1 小时有效的签名直链。
//    发布新版本：把 setup.exe 传到 OSS 的 installers/ 下，再改下面的 ossKey。
//
// 新增平台 / 发新版本：改 RELEASES 表（必要时再上传安装包），后端重新部署即可，
// 前端页面自动跟随（前端 downloadFileUrl 支持绝对 URL 透传）。
// ============================================================
import { Hono } from 'hono';
import type { Env } from '../types';
import { s3 } from '../storage';

const downloadRoutes = new Hono<{ Bindings: Env }>();

/** 单个平台的发布信息 */
interface Release {
  /** 平台标识，同时作为下载路由参数 */
  id: string;
  /** 展示名 */
  name: string;
  /** 一句话说明 */
  subtitle: string;
  /** 是否可下载 */
  available: boolean;
  /** 版本号（available=false 时可为空） */
  version?: string;
  /** 内部版本号 */
  versionCode?: number;
  /** 安装包字节数 */
  size?: number;
  /** 最低系统要求 */
  minOs?: string;
  /** 发布日期 YYYY-MM-DD */
  publishedAt?: string;
  /** 安装包文件名（位于前端 /downloads/ 目录下），或完整 URL */
  file?: string;
  /** 安装包 SHA-256（供用户校验） */
  sha256?: string;
  /** 多卷分发的其余文件（第 1 卷放在 file，这里放剩下几卷） */
  extraFiles?: string[];
  /** 额外的安装说明（多卷解压、安装步骤等） */
  installNote?: string;
  /** 不可下载时的说明文案 */
  note?: string;
  /** OSS 上的对象 key（配合 /windows-installer 签名跳转使用） */
  ossKey?: string;
}

/** 发布表：改这里即可上线新版本 */
const RELEASES: Release[] = [
  {
    id: 'android',
    name: 'Android',
    subtitle: '原生客户端 · Kotlin + Jetpack Compose',
    available: true,
    version: '1.1.50',
    versionCode: 52,
    size: 18544281,
    minOs: 'Android 7.0 (API 24) 及以上',
    publishedAt: '2026-12-12',
    file: 'TGZJDVsMusic-1.1.50.apk',
    sha256: '2888fe15f5d78fdf56c5818383f9f82ca74a348c50b328e9140dcca143f9f707',
  },
  {
    id: 'windows',
    name: 'Windows',
    subtitle: '桌面客户端 · WinUI 3 + .NET 8',
    available: true,
    version: '1.1.50',
    versionCode: 52,
    size: 18544281,
    minOs: 'Windows 10 1809 (x64) 及以上',
    publishedAt: '2026-12-11',
    // 绝对 URL：指向下面的 302 签名跳转端点（安装包本体在 OSS，不进 Pages）
    file: 'https://api.tgzjdv.cn/api/download/windows-installer',
    sha256: '2888fe15f5d78fdf56c5818383f9f82ca74a348c50b328e9140dcca143f9f707',
    installNote:
      '下载后直接双击运行安装程序（自动创建开始菜单与桌面快捷方式，可卸载）。已内置 .NET 8 + Windows App SDK 运行时与 VC++ 运行库，无需另外安装；首次启动若出现 SmartScreen 提示，点「更多信息 → 仍要运行」即可。',
    ossKey: 'installers/FamousMusic-1.2.2-setup.exe',
  },
  {
    id: 'ios',
    name: 'iOS',
    subtitle: 'iPhone / iPad 客户端',
    available: false,
    note: '开发中',
  },
];

/** 字节数 -> 人类可读 */
function formatSize(bytes?: number): string | null {
  if (!bytes) return null;
  return `${(bytes / 1048576).toFixed(2)} MB`;
}

/** 发布列表（供下载页渲染） */
downloadRoutes.get('/releases', (c) => {
  return c.json({
    releases: RELEASES.map((r) => ({
      id: r.id,
      name: r.name,
      subtitle: r.subtitle,
      available: r.available,
      version: r.version ?? null,
      versionCode: r.versionCode ?? null,
      size: r.size ?? null,
      sizeText: formatSize(r.size),
      minOs: r.minOs ?? null,
      publishedAt: r.publishedAt ?? null,
      sha256: r.sha256 ?? null,
      note: r.note ?? null,
      // 安装包位置：同源相对路径（Pages）或完整 URL（OSS 等外部托管）
      file: r.available ? (r.file ?? null) : null,
      extraFiles: r.available ? (r.extraFiles ?? []) : [],
      installNote: r.installNote ?? null,
    })),
  });
});

/**
 * Windows 安装包下载：302 跳转到 OSS 的临时签名地址。
 *
 * 为什么这样绕一圈：
 * - Inno 单文件安装包 ~43MB，超过 Cloudflare Pages 单文件 25MiB 的限制，放不进 Pages；
 * - OSS 桶开了「阻止公共访问」（桶内还有歌曲/封面，不能整体公开），匿名直链 403；
 * - 所以每次下载时现场签发 1 小时有效的 GET 直链再跳转，链接稳定（对外永远是这个 API 地址），
 *   既不用公开桶，也不受 25MiB 限制。
 */
downloadRoutes.get('/windows-installer', async (c) => {
  const win = RELEASES.find((r) => r.id === 'windows');
  const key = win?.ossKey;
  if (!key) return c.json({ error: '安装包尚未发布' }, 404);
  try {
    const url = await s3(c.env).getSignedUrl(key, 3600);
    return c.redirect(url, 302);
  } catch (err) {
    console.error('生成安装包下载链接失败:', err);
    return c.json({ error: '生成下载链接失败，请稍后重试' }, 502);
  }
});

export default downloadRoutes;
