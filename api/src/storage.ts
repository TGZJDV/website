// ============================================================
// 通用 S3 兼容存储封装（阿里云 OSS）
// 读写均通过 AWS Signature V4 签名（Web Crypto 实现，无第三方依赖）。
// 桶保持 Private（私有）：读取/上传通过 Worker 生成**预签名 URL**
// （query-parameter 签名），307 重定向 / 直传，支持 Range 流式播放。
// 当前用于阿里云 OSS（S3 兼容），也适用于腾讯 COS / Backblaze B2。
// ============================================================
import type { Env } from './types';

const encoder = new TextEncoder();

/** Uint8Array -> ArrayBuffer（复制，避免 SharedArrayBuffer 类型问题） */
function toArrayBuffer(data: Uint8Array): ArrayBuffer {
  const copy = new Uint8Array(data.byteLength);
  copy.set(data);
  return copy.buffer;
}

function bufToHex(buf: ArrayBuffer): string {
  return [...new Uint8Array(buf)]
    .map((b) => b.toString(16).padStart(2, '0'))
    .join('');
}

async function sha256Hex(data: ArrayBuffer | Uint8Array | string): Promise<string> {
  let bytes: ArrayBuffer;
  if (typeof data === 'string') bytes = encoder.encode(data).buffer as ArrayBuffer;
  else if (data instanceof ArrayBuffer) bytes = data;
  else bytes = toArrayBuffer(data);
  const hash = await crypto.subtle.digest('SHA-256', bytes);
  return bufToHex(hash);
}

async function hmacSha256(key: ArrayBuffer, data: string): Promise<ArrayBuffer> {
  const k = await crypto.subtle.importKey(
    'raw',
    key,
    { name: 'HMAC', hash: 'SHA-256' },
    false,
    ['sign']
  );
  return crypto.subtle.sign(
    'HMAC',
    k,
    encoder.encode(data).buffer as ArrayBuffer
  );
}

async function getSignatureKey(
  secret: string,
  dateStamp: string,
  region: string,
  service: string
): Promise<ArrayBuffer> {
  const kDate = await hmacSha256(
    encoder.encode('AWS4' + secret).buffer as ArrayBuffer,
    dateStamp
  );
  const kRegion = await hmacSha256(kDate, region);
  const kService = await hmacSha256(kRegion, service);
  return hmacSha256(kService, 'aws4_request');
}

function amzDateOf(date: Date): string {
  return date.toISOString().replace(/[:-]|\.\d{3}/g, '');
}

/**
 * S3 兼容存储操作。
 * 依赖 env（阿里云 OSS）：
 *   OSS_ACCESS_KEY  - AccessKey ID
 *   OSS_SECRET_KEY  - AccessKey Secret
 *   OSS_BUCKET      - 桶名（私有）
 *   OSS_REGION      - 区域，如 cn-hangzhou
 *   OSS_ENDPOINT    - 外网 Endpoint，如 oss-cn-hangzhou.aliyuncs.com
 */
export class S3Storage {
  private env: Env;

  constructor(env: Env) {
    this.env = env;
  }

  private get region(): string {
    return this.env.OSS_REGION || 'cn-hangzhou';
  }

  /** 读取/上传/删除共用主机（virtual-hosted style：bucket.endpoint） */
  private get publicHost(): string {
    return `${this.env.OSS_BUCKET}.${this.env.OSS_ENDPOINT}`;
  }

  /**
   * 生成预签名 GET URL（query-parameter Signature V4）。
   * 私有桶对象需带签名才能读取；URL 默认 1 小时有效，浏览器直连，支持 Range。
   */
  async getSignedUrl(key: string, expiresSeconds = 3600): Promise<string> {
    return this.signQueryUrl('GET', key, expiresSeconds);
  }

  /** 生成预签名 PUT URL（浏览器直传文件到 OSS，绕过 Worker 中转） */
  async getSignedPutUrl(key: string, expiresSeconds = 900): Promise<string> {
    return this.signQueryUrl('PUT', key, expiresSeconds);
  }

  /** 生成 query-parameter 签名 URL（AWS Signature V4） */
  private async signQueryUrl(
    method: 'GET' | 'PUT',
    key: string,
    expiresSeconds: number
  ): Promise<string> {
    const amzDate = amzDateOf(new Date());
    const dateStamp = amzDate.slice(0, 8);
    const host = this.publicHost;
    const scope = `${dateStamp}/${this.region}/s3/aws4_request`;
    const credential = encodeURIComponent(`${this.env.OSS_ACCESS_KEY}/${scope}`);
    const canonicalQuery = [
      'X-Amz-Algorithm=AWS4-HMAC-SHA256',
      `X-Amz-Credential=${credential}`,
      `X-Amz-Date=${amzDate}`,
      `X-Amz-Expires=${expiresSeconds}`,
      'X-Amz-SignedHeaders=host',
    ].join('&');

    const canonicalRequest = [
      method,
      '/' + key,
      canonicalQuery,
      `host:${host}\n`,
      'host',
      'UNSIGNED-PAYLOAD',
    ].join('\n');

    const stringToSign = [
      'AWS4-HMAC-SHA256',
      amzDate,
      scope,
      await sha256Hex(canonicalRequest),
    ].join('\n');

    const signingKey = await getSignatureKey(
      this.env.OSS_SECRET_KEY,
      dateStamp,
      this.region,
      's3'
    );
    const signature = bufToHex(await hmacSha256(signingKey, stringToSign));

    return `https://${host}/${key}?${canonicalQuery}&X-Amz-Signature=${signature}`;
  }

  /**
   * 列出对象（S3 ListObjectsV2），返回一页。
   * 用于备份：拿到 key / size / etag。
   */
  async listPage(
    prefix: string,
    continuationToken?: string,
    startAfter?: string
  ): Promise<{
    objects: Array<{ key: string; size: number; etag: string }>;
    nextToken?: string;
  }> {
    const amzDate = amzDateOf(new Date());
    const dateStamp = amzDate.slice(0, 8);
    const host = this.publicHost;
    const scope = `${dateStamp}/${this.region}/s3/aws4_request`;
    // ⚠️ 预签名 URL 的 canonical query 必须**包含所有 X-Amz-* 参数**并按 key 排序，
    //    否则 OSS 会返回 SignatureDoesNotMatch（之前只排了 list 参数，踩过这个坑）。
    const params: Array<[string, string]> = [
      ['list-type', '2'],
      ['max-keys', '1000'],
      ['prefix', prefix],
      ['X-Amz-Algorithm', 'AWS4-HMAC-SHA256'],
      ['X-Amz-Credential', `${this.env.OSS_ACCESS_KEY}/${scope}`],
      ['X-Amz-Date', amzDate],
      ['X-Amz-Expires', '300'],
      ['X-Amz-SignedHeaders', 'host'],
    ];
    if (continuationToken) params.push(['continuation-token', continuationToken]);
    if (startAfter) params.push(['start-after', startAfter]);
    const canonicalQuery = params
      .map(([k, v]) => [encodeURIComponent(k), encodeURIComponent(v)] as [string, string])
      .sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0))
      .map(([k, v]) => `${k}=${v}`)
      .join('&');

    const canonicalRequest = [
      'GET',
      '/',
      canonicalQuery,
      `host:${host}\n`,
      'host',
      'UNSIGNED-PAYLOAD',
    ].join('\n');
    const stringToSign = [
      'AWS4-HMAC-SHA256',
      amzDate,
      scope,
      await sha256Hex(canonicalRequest),
    ].join('\n');
    const signingKey = await getSignatureKey(this.env.OSS_SECRET_KEY, dateStamp, this.region, 's3');
    const signature = bufToHex(await hmacSha256(signingKey, stringToSign));
    const url = `https://${host}/?${canonicalQuery}&X-Amz-Signature=${signature}`;
    const res = await fetch(url);
    if (!res.ok) throw new Error(`OSS list failed: ${res.status} ${await res.text()}`);
    const xml = await res.text();

    const objects: Array<{ key: string; size: number; etag: string }> = [];
    const contentsRe = /<Contents>([\s\S]*?)<\/Contents>/g;
    let m: RegExpExecArray | null;
    while ((m = contentsRe.exec(xml))) {
      const block = m[1];
      const key = /<Key>([\s\S]*?)<\/Key>/.exec(block)?.[1] ?? '';
      const size = Number(/<Size>(\d+)<\/Size>/.exec(block)?.[1] ?? 0);
      const etag = (/<ETag>&quot;([^&]+)&quot;<\/ETag>/.exec(block)?.[1] ??
        /<ETag>"([^"]+)"<\/ETag>/.exec(block)?.[1] ??
        '') as string;
      if (key) objects.push({ key, size, etag });
    }
    const truncated = /<IsTruncated>true<\/IsTruncated>/.test(xml);
    const nextToken = truncated
      ? /<NextContinuationToken>([\s\S]*?)<\/NextContinuationToken>/.exec(xml)?.[1]
      : undefined;
    return { objects, nextToken };
  }
  /** 生成 S3 签名请求头（AWS Signature V4） */
  private async signedHeaders(
    method: string,
    key: string,
    headers: Record<string, string>,
    payloadHash: string,
    date: Date
  ): Promise<Record<string, string>> {
    const amzDate = amzDateOf(date);
    const dateStamp = amzDate.slice(0, 8);
    // B2 要求 x-amz-date 必须参与签名，故统一加入签名 header 集合
    const allHeaders: Record<string, string> = { ...headers, 'x-amz-date': amzDate };

    // 规范请求（canonical headers 必须按 header 名 ASCII 排序）
    const canonicalUri = '/' + key;
    const canonicalQuery = '';
    const sortedEntries = Object.entries(allHeaders).sort(([a], [b]) =>
      a.toLowerCase() < b.toLowerCase() ? -1 : 1
    );
    const canonicalHeaders = sortedEntries
      .map(([k, v]) => `${k.toLowerCase()}:${v.trim()}\n`)
      .join('');
    const signedHeadersList = sortedEntries
      .map(([k]) => k.toLowerCase())
      .join(';');
    const canonicalRequest = [
      method,
      canonicalUri,
      canonicalQuery,
      canonicalHeaders,
      signedHeadersList,
      payloadHash,
    ].join('\n');

    const scope = `${dateStamp}/${this.region}/s3/aws4_request`;
    const stringToSign = [
      'AWS4-HMAC-SHA256',
      amzDate,
      scope,
      await sha256Hex(canonicalRequest),
    ].join('\n');

    const signingKey = await getSignatureKey(
      this.env.OSS_SECRET_KEY,
      dateStamp,
      this.region,
      's3'
    );
    const signature = bufToHex(await hmacSha256(signingKey, stringToSign));

    return {
      authorization: `AWS4-HMAC-SHA256 Credential=${this.env.OSS_ACCESS_KEY}/${scope}, SignedHeaders=${signedHeadersList}, Signature=${signature}`,
      'x-amz-date': amzDate,
      'x-amz-content-sha256': payloadHash,
    };
  }

  /** 上传对象（data 为文件字节） */
  async put(
    key: string,
    data: ArrayBuffer | Uint8Array,
    contentType: string
  ): Promise<void> {
    const bytes = data instanceof ArrayBuffer ? new Uint8Array(data) : data;
    // S3 上传采用 UNSIGNED-PAYLOAD（AWS 标准做法，无需预计算 body hash）
    const payloadHash = 'UNSIGNED-PAYLOAD';
    const date = new Date();
    // virtual-hosted style：host = bucket.s3.region，canonical URI = /key
    const host = this.publicHost;
    const signingHeaders: Record<string, string> = {
      host,
      'content-type': contentType,
      'x-amz-content-sha256': payloadHash,
    };
    const signed = await this.signedHeaders('PUT', key, signingHeaders, payloadHash, date);

    const res = await fetch(`https://${host}/${key}`, {
      method: 'PUT',
      headers: { 'content-type': contentType, ...signed },
      body: new Blob([toArrayBuffer(bytes)], { type: contentType }),
    });
    if (!res.ok) {
      const errText = await res.text().catch(() => '');
      throw new Error(`存储上传失败(${res.status}): ${errText}`);
    }
  }

  /** 删除对象（404 视为已删除，不报错） */
  async remove(key: string): Promise<void> {
    const date = new Date();
    const payloadHash = await sha256Hex(''); // 空 body
    const host = this.publicHost;
    const headers: Record<string, string> = {
      host,
      'content-type': 'application/xml',
      'x-amz-content-sha256': payloadHash,
    };
    const signed = await this.signedHeaders('DELETE', key, headers, payloadHash, date);

    const res = await fetch(`https://${host}/${key}`, {
      method: 'DELETE',
      headers: { ...headers, ...signed },
    });
    if (res.status !== 204 && res.status !== 200 && res.status !== 404) {
      const errText = await res.text().catch(() => '');
      throw new Error(`存储删除失败(${res.status}): ${errText}`);
    }
  }

  /** 服务器端读取对象文本（如歌词，用短时预签名 URL） */
  async getText(key: string): Promise<string | null> {
    const res = await fetch(await this.getSignedUrl(key, 600));
    if (!res.ok) return null;
    return res.text();
  }

  /**
   * 服务器端按 Range 读取对象**前部**字节（解析音频标签用，避免整包下载）。
   * 返回字节 + 是否被截断（文件比 maxBytes 大，即拿到的不是完整文件）。
   * OSS 返回 Content-Disposition: attachment 不影响这里的服务端 fetch 取字节。
   */
  async getHead(
    key: string,
    maxBytes = 512 * 1024
  ): Promise<{ bytes: Uint8Array; truncated: boolean } | null> {
    return this.getRange(key, `bytes=0-${Math.max(0, maxBytes - 1)}`, maxBytes);
  }

  /** 取对象字节数（HEAD，不下载内容）；不存在返回 null */
  async getObjectSize(key: string): Promise<number | null> {
    try {
      const res = await fetch(await this.getSignedUrl(key, 300), { method: 'HEAD' });
      if (!res.ok) return null;
      const n = Number(res.headers.get('content-length') || 0);
      return Number.isFinite(n) && n > 0 ? n : null;
    } catch {
      return null;
    }
  }
  /** 服务器端读取对象**末尾** n 字节（ID3v1 标签在文件尾部） */
  async getTail(key: string, n = 128): Promise<Uint8Array | null> {
    const res = await fetch(await this.getSignedUrl(key, 600), {
      headers: { Range: `bytes=-${n}` },
    });
    if (res.status !== 206) return null; // 仅部分内容响应才可确认取到的是文件末尾
    const buf = new Uint8Array(await res.arrayBuffer());
    if (buf.length === 0) return null;
    return buf.length > n ? buf.subarray(buf.length - n) : buf;
  }

  /**
   * 发起一次 Range 请求并累计最多 maxBytes 字节。
   * 服务端若不支持 Range（返回 200 整个文件），这里也会在 maxBytes 处主动截断，
   * 并通过 truncated 标记告知调用方。
   */
  private async getRange(
    key: string,
    range: string,
    maxBytes: number
  ): Promise<{ bytes: Uint8Array; truncated: boolean } | null> {
    const res = await fetch(await this.getSignedUrl(key, 600), { headers: { Range: range } });
    if (!res.ok && res.status !== 206) return null;

    const contentLength = Number(res.headers.get('content-length') || 0);
    const reader = res.body?.getReader();
    if (!reader) {
      const buf = new Uint8Array(await res.arrayBuffer());
      const truncated = buf.length > maxBytes || contentLength > maxBytes;
      return { bytes: buf.length > maxBytes ? buf.subarray(0, maxBytes) : buf, truncated };
    }

    const chunks: Uint8Array[] = [];
    let total = 0;
    let truncated = false;
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      if (!value || value.length === 0) continue;
      if (total + value.length >= maxBytes) {
        chunks.push(value.subarray(0, maxBytes - total));
        total = maxBytes;
        truncated = true;
        await reader.cancel().catch(() => {});
        break;
      }
      chunks.push(value);
      total += value.length;
    }
    if (!truncated && contentLength > total) truncated = true;

    const bytes = new Uint8Array(total);
    let offset = 0;
    for (const chunk of chunks) {
      bytes.set(chunk, offset);
      offset += chunk.length;
    }
    return { bytes, truncated };
  }
}

/** 便捷工厂：从 env 构造 S3 兼容存储 */
export function s3(env: Env): S3Storage {
  return new S3Storage(env);
}
