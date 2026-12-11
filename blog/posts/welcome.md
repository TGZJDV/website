---
title: 开博
date: 2026-12-12
tags: 随笔
summary: 折腾了十几年的东西，终于有个地方可以写下来了。
---

这个域名（`tgzjdv.cn`）原来只挂着一个音乐站，现在把根域独立出来做成博客。

## 这里会写什么

- **项目记录**：把我自己写的东西（自建音乐站、Android / Windows 客户端）里值得说的部分整理出来
- **踩坑笔记**：那些查了两小时、最后发现是一行配置问题的坑
- **一些想法**：关于自托管、关于「能不能不花钱把东西做出来」

## 为什么自建

倒不是反对用现成的服务，主要是：

1. 想放什么就放什么，不用考虑平台的规则
2. 全链路自己控制，出问题能查到最底层
3. 顺便把学到的东西串起来了

技术上目前是这样：

| 部分 | 用的什么 |
|---|---|
| 站点 | Cloudflare Pages（静态托管） |
| 后端 | Cloudflare Workers + D1（SQLite） |
| 文件存储 | 阿里云 OSS（北京） |
| 域名 / DNS | Cloudflare |
| 客户端 | Android（Kotlin + Compose）、Windows（WinUI 3）、Web（React） |

成本大概是：域名一年几十块，其他几乎全是免费额度能覆盖的量。

---

同好可以到 [音乐站](https://music.tgzjdv.cn) 看看，或者去 [GitHub](https://github.com/TGZJDV) 翻代码。
