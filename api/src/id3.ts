// ============================================================
// 音频标签解析（纯 TypeScript 实现，**不引入任何 npm 依赖**）
//
// 运行环境：Cloudflare Workers —— 只用 Web 标准 API
// （Uint8Array / TextDecoder），不依赖 Node 的 fs / Buffer。
//
// 支持范围：
//   · ID3v2.2 / ID3v2.3 / ID3v2.4（MP3 等）：TIT2 TPE1 TALB TCON
//     TYER / TDRC / TRCK / APIC / USLT（v2.2 对应 TT2 TP1 TAL TCO TYE TRK PIC ULT）
//   · ID3v1 / ID3v1.1（文件末尾 128 字节的 TAG 段）
//   · FLAC：Vorbis Comment（块类型 4，含 LYRICS / UNSYNCEDLYRICS）+ PICTURE（块类型 6）
//
// 解析细节对齐 android/.../util/AudioTagReader.kt：
//   同步安全整数（syncsafe）、UTF-8 / UTF-16(BOM) / Latin1 解码、
//   TCON 去 "(17)" 数字、APIC / PICTURE 封面提取。
// ============================================================

/** 解析结果（字段全部可选：只有真正解析到时才会出现） */
export type ParsedAudioTags = {
  title?: string;
  artist?: string;
  album?: string;
  genre?: string;
  /** 年份（ID3v2 的 TYER / TDRC，或 ID3v1 / Vorbis 的 DATE） */
  year?: string;
  /** 音轨号（TRCK / TRACKNUMBER，可能形如 "3/12"） */
  track?: string;
  /** 内嵌封面图片二进制 */
  cover?: Uint8Array;
  /** 封面 MIME（按图片字节头嗅探，比标签里写的更可靠） */
  coverMime?: string;
  /** 内嵌歌词文本（ID3v2 的 USLT / ULT，或 FLAC 的 LYRICS / UNSYNCEDLYRICS） */
  lyrics?: string;
};

// ============================================================
// 基础字节工具
// ============================================================

/** 读 ASCII 字符串（越界自动截断，用于比较魔数 / 帧 ID） */
function ascii(b: Uint8Array, start: number, len: number): string {
  let s = '';
  const end = Math.min(start + len, b.length);
  for (let i = start; i < end; i++) s += String.fromCharCode(b[i]);
  return s;
}

/** 读 Latin1（ISO-8859-1，一个字节一个字符） */
function latin1(b: Uint8Array, start: number, end: number): string {
  let s = '';
  for (let i = start; i < end && i < b.length; i++) s += String.fromCharCode(b[i]);
  return s;
}

const utf8Decoder = new TextDecoder('utf-8');

function utf8(b: Uint8Array, start: number, end: number): string {
  try {
    return utf8Decoder.decode(b.subarray(start, end));
  } catch {
    return latin1(b, start, end);
  }
}

/**
 * Latin1 解码（ID3v2 编码 0）。
 * 国内大量 MP3 的 ID3v2 编码字节写的是 0，但内容其实是 GBK，
 * 因此先尝试严格 GBK 解码（遇到非法序列会抛错回退 Latin1），
 * 这样中文标签不会被解成乱码。Workers 不支持 gbk 时也安全回退。
 */
function latin1WithGbkFallback(b: Uint8Array, start: number, end: number): string {
  try {
    const gbk = new TextDecoder('gbk', { fatal: true }).decode(b.subarray(start, end));
    // 纯 ASCII 时 GBK 与 Latin1 结果一致；含非 ASCII 且能严格解出说明就是 GBK
    return gbk;
  } catch {
    return latin1(b, start, end);
  }
}

/** 读 UTF-16（逐码元拼接，代理对相邻码元自然拼成完整字符） */
function utf16(b: Uint8Array, start: number, end: number, bigEndian: boolean): string {
  let s = '';
  for (let i = start; i + 1 < end; i += 2) {
    const code = bigEndian ? (b[i] << 8) | b[i + 1] : b[i] | (b[i + 1] << 8);
    s += String.fromCharCode(code);
  }
  return s;
}

/** 按 ID3 文本编码字节解码：0=Latin1 1=UTF-16(带 BOM) 2=UTF-16BE 3=UTF-8 */
function decodeText(b: Uint8Array, start: number, end: number, enc: number): string {
  if (end <= start) return '';
  if (enc === 0) return latin1WithGbkFallback(b, start, end);
  if (enc === 1) {
    if (end - start >= 2) {
      if (b[start] === 0xff && b[start + 1] === 0xfe) return utf16(b, start + 2, end, false);
      if (b[start] === 0xfe && b[start + 1] === 0xff) return utf16(b, start + 2, end, true);
    }
    // 无 BOM：ID3v2 惯例按小端处理
    return utf16(b, start, end, false);
  }
  if (enc === 2) return utf16(b, start, end, true);
  return utf8(b, start, end);
}

/** 去掉首尾控制字符（\0 等）并 trim；空串返回 undefined */
function cleanText(raw: string): string | undefined {
  const v = raw
    .replace(/^[\u0000-\u001f\u007f]+/, '')
    .replace(/[\u0000-\u001f\u007f]+$/, '')
    .trim();
  return v ? v : undefined;
}

/**
 * 取文本帧里的第一个非空值。
 * ID3v2.4 允许一个帧内用 \0 分隔多个值（如多歌手），取第一个。
 */
function firstTextValue(raw: string): string | undefined {
  for (const part of raw.split('\u0000')) {
    const v = cleanText(part);
    if (v) return v;
  }
  return undefined;
}

function u32be(b: Uint8Array, off: number): number {
  return (((b[off] << 24) | (b[off + 1] << 16) | (b[off + 2] << 8) | b[off + 3]) >>> 0);
}

function u32le(b: Uint8Array, off: number): number {
  return ((b[off] | (b[off + 1] << 8) | (b[off + 2] << 16) | (b[off + 3] << 24)) >>> 0);
}

function u24be(b: Uint8Array, off: number): number {
  return (b[off] << 16) | (b[off + 1] << 8) | b[off + 2];
}

/** ID3v2 的“同步安全整数”：每字节只用低 7 位 */
function syncSafeInt(b: Uint8Array, off: number): number {
  return (
    ((b[off] & 0x7f) << 21) |
    ((b[off + 1] & 0x7f) << 14) |
    ((b[off + 2] & 0x7f) << 7) |
    (b[off + 3] & 0x7f)
  );
}

/** 在 [from, to) 内找第一个 0 字节，找不到返回 -1 */
function indexOfZero(b: Uint8Array, from: number, to: number): number {
  for (let i = from; i < to && i < b.length; i++) if (b[i] === 0) return i;
  return -1;
}

/**
 * 跳过以 \0（UTF-16 为 \0\0）结尾的字符串，返回下一个字节位置。
 * 用于 APIC 的 MIME / 描述、USLT 的描述段。
 */
function skipTerminated(b: Uint8Array, start: number, end: number, enc: number): number {
  if (enc === 1 || enc === 2) {
    let p = start;
    while (p + 1 < end) {
      if (b[p] === 0 && b[p + 1] === 0) return p + 2;
      p += 2;
    }
    return end;
  }
  for (let p = start; p < end && p < b.length; p++) if (b[p] === 0) return p + 1;
  return end;
}

/** 按图片字节头嗅探 MIME 类型 */
export function sniffImageMime(b: Uint8Array): string {
  if (b.length >= 8 && b[0] === 0x89 && b[1] === 0x50 && b[2] === 0x4e && b[3] === 0x47) return 'image/png';
  if (b.length >= 4 && b[0] === 0x52 && b[1] === 0x49 && b[2] === 0x46 && b[3] === 0x46) return 'image/webp';
  if (b.length >= 4 && b[0] === 0x47 && b[1] === 0x49 && b[2] === 0x46 && b[3] === 0x38) return 'image/gif';
  return 'image/jpeg';
}

// ============================================================
// ID3v1 流派表（0-147，标准 + Winamp 扩展）
// 仅用于把 TCON / ID3v1 里的纯数字流派还原成名字
// ============================================================
const GENRES: string[] = (
  'Blues|Classic Rock|Country|Dance|Disco|Funk|Grunge|Hip-Hop|Jazz|Metal|' +
  'New Age|Oldies|Other|Pop|R&B|Rap|Reggae|Rock|Techno|Industrial|' +
  'Alternative|Ska|Death Metal|Pranks|Soundtrack|Euro-Techno|Ambient|Trip-Hop|Vocal|Jazz+Funk|' +
  'Fusion|Trance|Classical|Instrumental|Acid|House|Game|Sound Clip|Gospel|Noise|' +
  'AlternRock|Bass|Soul|Punk|Space|Meditative|Instrumental Pop|Instrumental Rock|Ethnic|Gothic|' +
  'Darkwave|Techno-Industrial|Electronic|Pop-Folk|Eurodance|Dream|Southern Rock|Comedy|Cult|Gangsta|' +
  'Top 40|Christian Rap|Pop/Funk|Jungle|Native American|Cabaret|New Wave|Psychedelic|Rave|Showtunes|' +
  'Trailer|Lo-Fi|Tribal|Acid Punk|Acid Jazz|Polka|Retro|Musical|Rock & Roll|Hard Rock|' +
  'Folk|Folk-Rock|National Folk|Swing|Fast Fusion|Bebop|Latin|Revival|Celtic|Bluegrass|' +
  'Avantgarde|Gothic Rock|Progressive Rock|Psychedelic Rock|Symphonic Rock|Slow Rock|Big Band|Chorus|Easy Listening|Acoustic|' +
  'Humour|Speech|Chanson|Opera|Chamber Music|Sonata|Symphony|Booty Bass|Primus|Porn Groove|' +
  'Satire|Slow Jam|Club|Tango|Samba|Folklore|Ballad|Power Ballad|Rhythmic Soul|Freestyle|' +
  'Duet|Punk Rock|Drum Solo|A Cappella|Euro-House|Dance Hall|Goa|Drum & Bass|Club-House|Hardcore|' +
  'Terror|Indie|BritPop|Afro-Punk|Polsk Punk|Beat|Christian Gangsta Rap|Heavy Metal|Black Metal|Crossover|' +
  'Contemporary Christian|Christian Rock|Merengue|Salsa|Thrash Metal|Anime|JPop|Synthpop'
).split('|');

function genreName(index: number): string | undefined {
  if (!Number.isInteger(index) || index < 0 || index >= GENRES.length) return undefined;
  return GENRES[index];
}

/**
 * TCON 清洗：可能是 "(17)"、"(17)Rock"、"(17)(18)"、"17" 这类 ID3v1 数值形式，
 * 去掉前导 "(数字)"，纯数字则按流派表还原成名字（与 Android 端“去数字”一致并更进一步）。
 */
function cleanGenre(raw: string): string | undefined {
  let s = raw;
  let mapped: string | undefined;
  for (let guard = 0; guard < 8; guard++) {
    const m = /^\((\d+)\)\s*/.exec(s);
    if (!m) break;
    if (mapped === undefined) mapped = genreName(Number(m[1]));
    s = s.slice(m[0].length);
  }
  const rest = cleanText(s);
  if (rest) return rest;
  if (mapped) return mapped;
  const pure = /^\d+$/.exec(raw.trim());
  if (pure) return genreName(Number(pure[0]));
  return undefined;
}

/** 合并标签：目标里已有值则不覆盖（ID3v2 优先于 ID3v1） */
function mergeTags(target: ParsedAudioTags, src: ParsedAudioTags): void {
  if (target.title === undefined && src.title !== undefined) target.title = src.title;
  if (target.artist === undefined && src.artist !== undefined) target.artist = src.artist;
  if (target.album === undefined && src.album !== undefined) target.album = src.album;
  if (target.genre === undefined && src.genre !== undefined) target.genre = src.genre;
  if (target.year === undefined && src.year !== undefined) target.year = src.year;
  if (target.track === undefined && src.track !== undefined) target.track = src.track;
  if (target.lyrics === undefined && src.lyrics !== undefined) target.lyrics = src.lyrics;
  if (target.cover === undefined && src.cover !== undefined) {
    target.cover = src.cover;
    target.coverMime = src.coverMime;
  }
}

/** 封面大小上限（超过视为异常数据，跳过以免浪费一次 OSS 上传） */
export const MAX_COVER_BYTES = 8 * 1024 * 1024;

function setCover(tags: ParsedAudioTags, data: Uint8Array | undefined, mime?: string): void {
  if (!data || data.length === 0 || data.length > MAX_COVER_BYTES) return;
  tags.cover = data;
  tags.coverMime = mime && /^image\//.test(mime) ? mime : sniffImageMime(data);
}

// ============================================================
// ID3v2.2 / v2.3 / v2.4
// ============================================================

/** 解析从 base 开始的 ID3v2 标签；返回标签内容与标签结束偏移 */
function parseId3v2(b: Uint8Array, base: number): { tags: ParsedAudioTags; end: number } | null {
  if (base + 10 > b.length) return null;
  if (b[base] !== 0x49 || b[base + 1] !== 0x44 || b[base + 2] !== 0x33) return null; // "ID3"
  const major = b[base + 3];
  if (major < 2 || major > 4) return null;
  const flags = b[base + 4];
  const size = syncSafeInt(b, base + 6);
  if (size <= 0 || size > 32 * 1024 * 1024) return null;

  const tagEnd = Math.min(base + 10 + size, b.length);
  const tags: ParsedAudioTags = {};
  let pos = base + 10;

  // 扩展头（0x40）
  if ((flags & 0x40) !== 0 && pos + 4 <= tagEnd) {
    if (major >= 4) {
      const extSize = syncSafeInt(b, pos);
      pos += extSize > 4 ? extSize : 4; // v2.4 扩展头长度含自身
    } else {
      const extSize = u32be(b, pos);
      pos += 4 + extSize; // v2.3 扩展头长度不含自身
    }
  }

  const headerLen = major === 2 ? 6 : 10;
  const maxFrameSize = 16 * 1024 * 1024;

  while (pos + headerLen <= tagEnd) {
    let id: string;
    let frameSize: number;
    let dataStart: number;

    if (major === 2) {
      id = ascii(b, pos, 3);
      frameSize = u24be(b, pos + 3);
      dataStart = pos + 6;
    } else {
      id = ascii(b, pos, 4);
      frameSize = major === 4 ? syncSafeInt(b, pos + 4) : u32be(b, pos + 4);
      dataStart = pos + 10;
    }

    // 填充区（全 0）或非法帧 ID → 结束
    if (!/^[A-Z0-9]{3,4}$/.test(id)) break;
    if (frameSize <= 0 || frameSize > maxFrameSize) break;
    const dataEnd = dataStart + frameSize;
    if (dataEnd > tagEnd) break;

    handleFrame(b, id, dataStart, dataEnd, tags);
    pos = dataEnd;
  }

  return { tags, end: base + 10 + size };
}

/** 处理单个 ID3v2 帧 */
function handleFrame(b: Uint8Array, id: string, start: number, end: number, tags: ParsedAudioTags): void {
  const text = () => {
    if (end - start < 2) return undefined;
    const enc = b[start];
    return firstTextValue(decodeText(b, start + 1, end, enc));
  };

  switch (id) {
    case 'TIT2':
    case 'TT2':
      if (tags.title === undefined) tags.title = text();
      break;
    case 'TPE1':
    case 'TP1':
      if (tags.artist === undefined) tags.artist = text();
      break;
    case 'TALB':
    case 'TAL':
      if (tags.album === undefined) tags.album = text();
      break;
    case 'TCON':
    case 'TCO': {
      if (tags.genre === undefined) {
        const raw = text();
        if (raw) tags.genre = cleanGenre(raw);
      }
      break;
    }
    case 'TYER':
    case 'TYE':
      if (tags.year === undefined) tags.year = text();
      break;
    case 'TDRC': {
      if (tags.year === undefined) {
        const raw = text();
        if (raw) {
          const m = /^\d{4}/.exec(raw);
          tags.year = m ? m[0] : raw;
        }
      }
      break;
    }
    case 'TRCK':
    case 'TRK':
      if (tags.track === undefined) tags.track = text();
      break;
    case 'APIC':
      if (tags.cover === undefined) parseApic(b, start, end, tags);
      break;
    case 'PIC':
      if (tags.cover === undefined) parsePic(b, start, end, tags);
      break;
    case 'USLT': // v2.3 / v2.4 歌词
    case 'ULT': // v2.2 歌词
      if (tags.lyrics === undefined) tags.lyrics = parseUslt(b, start, end);
      break;
    default:
      break;
  }
}

/**
 * USLT / ULT（歌词）：编码(1) 语言(3) 内容描述(以 \0 结尾) 歌词正文
 * 歌词正文保留换行（LRC 多行），只清掉首尾空白与控制字符。
 */
function parseUslt(b: Uint8Array, start: number, end: number): string | undefined {
  if (end - start < 5) return undefined;
  const enc = b[start];
  const contentStart = skipTerminated(b, start + 4, end, enc); // 跳过 语言(3) + 内容描述
  if (contentStart >= end) return undefined;
  const text = decodeText(b, contentStart, end, enc)
    .replace(/^\uFEFF/, '')
    .replace(/\u0000+$/g, '')
    .replace(/^[\s\u0000]+|[\s\u0000]+$/g, '');
  return text ? text : undefined;
}

/** APIC（v2.3/v2.4）：编码(1) MIME\0 图片类型(1) 描述\0 数据 */
function parseApic(b: Uint8Array, start: number, end: number, tags: ParsedAudioTags): void {
  if (end - start < 4) return;
  const enc = b[start];
  const mimeEnd = indexOfZero(b, start + 1, end);
  if (mimeEnd < 0) return;
  const declaredMime = cleanText(ascii(b, start + 1, mimeEnd - start - 1));
  const afterMime = mimeEnd + 1;
  if (afterMime >= end) return;
  const dataStart = skipTerminated(b, afterMime + 1, end, enc); // +1 跳过图片类型
  if (dataStart >= end) return;
  setCover(tags, b.subarray(dataStart, end), declaredMime);
}

/** PIC（v2.2）：编码(1) 图片格式(3，如 JPG) 图片类型(1) 描述\0 数据 */
function parsePic(b: Uint8Array, start: number, end: number, tags: ParsedAudioTags): void {
  if (end - start < 6) return;
  const enc = b[start];
  const format = ascii(b, start + 1, 3).toUpperCase();
  const dataStart = skipTerminated(b, start + 5, end, enc);
  if (dataStart >= end) return;
  const mime =
    format === 'PNG' ? 'image/png' : format === 'GIF' ? 'image/gif' : format === 'WEBP' ? 'image/webp' : 'image/jpeg';
  setCover(tags, b.subarray(dataStart, end), mime);
}

// ============================================================
// ID3v1 / ID3v1.1（文件末尾 128 字节）
// ============================================================

function parseId3v1(tail: Uint8Array): ParsedAudioTags | null {
  if (!tail || tail.length < 128) return null;
  const off = tail.length - 128;
  if (ascii(tail, off, 3) !== 'TAG') return null;

  const tags: ParsedAudioTags = {};
  const title = cleanText(latin1WithGbkFallback(tail, off + 3, off + 33));
  const artist = cleanText(latin1WithGbkFallback(tail, off + 33, off + 63));
  const album = cleanText(latin1WithGbkFallback(tail, off + 63, off + 93));
  if (title) tags.title = title;
  if (artist) tags.artist = artist;
  if (album) tags.album = album;

  const year = cleanText(latin1(tail, off + 93, off + 97));
  if (year) tags.year = year;

  // ID3v1.1：comment 的最后两字节是 0 + 音轨号（注释本身不写入结果，保持输出精简）
  if (tail[off + 125] === 0 && tail[off + 126] !== 0) {
    tags.track = String(tail[off + 126]);
  }

  const g = genreName(tail[off + 127]);
  if (g) tags.genre = g;
  return tags;
}

// ============================================================
// FLAC：Vorbis Comment + PICTURE
// ============================================================

function parseFlac(b: Uint8Array, base: number): ParsedAudioTags | null {
  if (base + 4 > b.length) return null;
  if (ascii(b, base, 4) !== 'fLaC') return null;

  const tags: ParsedAudioTags = {};
  let pos = base + 4;

  while (pos + 4 <= b.length) {
    const head = b[pos];
    const last = (head & 0x80) !== 0;
    const type = head & 0x7f;
    const size = (b[pos + 1] << 16) | (b[pos + 2] << 8) | b[pos + 3];
    const start = pos + 4;
    const end = start + size;
    // 元数据块超出已取到的字节范围：无法继续，直接结束（封面块可能很大）
    if (end > b.length) break;

    if (type === 4) parseVorbisComment(b, start, end, tags);
    else if (type === 6) parseFlacPicture(b, start, end, tags);

    if (last) break;
    pos = end;
  }

  return tags;
}

/** Vorbis Comment 块（小端长度前缀） */
function parseVorbisComment(b: Uint8Array, start: number, end: number, tags: ParsedAudioTags): void {
  if (end - start < 8) return;
  const vendorLen = u32le(b, start);
  let p = start + 4;
  if (vendorLen > end - p) return;
  p += vendorLen;
  if (p + 4 > end) return;
  const count = u32le(b, p);
  p += 4;

  for (let i = 0; i < count && i < 500; i++) {
    if (p + 4 > end) return;
    const len = u32le(b, p);
    p += 4;
    if (len > end - p) return;
    const entry = utf8(b, p, p + len);
    p += len;

    const eq = entry.indexOf('=');
    if (eq <= 0) continue;
    const key = entry.slice(0, eq).trim().toUpperCase();
    const value = cleanText(entry.slice(eq + 1));
    if (!value) continue;

    switch (key) {
      case 'TITLE':
        if (tags.title === undefined) tags.title = value;
        break;
      case 'ARTIST':
      case 'ALBUMARTIST':
        if (tags.artist === undefined) tags.artist = value;
        break;
      case 'ALBUM':
        if (tags.album === undefined) tags.album = value;
        break;
      case 'GENRE':
        if (tags.genre === undefined) tags.genre = cleanGenre(value);
        break;
      case 'DATE':
      case 'YEAR': {
        if (tags.year === undefined) {
          const m = /^\d{4}/.exec(value);
          tags.year = m ? m[0] : value;
        }
        break;
      }
      case 'TRACKNUMBER':
      case 'TRACK':
        if (tags.track === undefined) tags.track = value;
        break;
      // FLAC 内嵌歌词（Vorbis comment 里的多行值）
      case 'LYRICS':
      case 'UNSYNCEDLYRICS':
      case 'UNSYNCED LYRICS':
        if (tags.lyrics === undefined) tags.lyrics = value;
        break;
      default:
        break;
    }
  }
}

/** PICTURE 块：类型(4) MIME长度(4) MIME 描述长度(4) 描述 宽高深色(16) 数据长度(4) 数据 */
function parseFlacPicture(b: Uint8Array, start: number, end: number, tags: ParsedAudioTags): void {
  let p = start + 4;
  if (p + 4 > end) return;
  const mimeLen = u32be(b, p);
  p += 4;
  if (mimeLen > end - p) return;
  const mime = cleanText(ascii(b, p, mimeLen));
  p += mimeLen;

  if (p + 4 > end) return;
  const descLen = u32be(b, p);
  p += 4;
  if (descLen > end - p) return;
  p += descLen;

  p += 16; // 宽 / 高 / 位深 / 索引色数
  if (p + 4 > end) return;
  const dataLen = u32be(b, p);
  p += 4;
  if (dataLen > end - p) return;
  setCover(tags, b.subarray(p, p + dataLen), mime);
}

// ============================================================
// 对外入口
// ============================================================

/**
 * 解析音频标签。
 *
 * @param head 文件前部字节（通常取前 512KB；需包含 ID3v2 标签 / FLAC 元数据块）
 * @param tail 可选：文件末尾 128 字节（用于 ID3v1）。文件较小时直接传整文件的末 128 字节。
 *             不传则不做 ID3v1 解析，避免把“被截断的音频数据”误当标签。
 */
export function parseAudioTags(head: Uint8Array, tail?: Uint8Array): ParsedAudioTags {
  const result: ParsedAudioTags = {};
  if (!head || head.length < 4) return result;

  // 1) ID3v2（MP3 一般紧贴文件开头）
  let audioStart = 0;
  const id3v2 = parseId3v2(head, 0);
  if (id3v2) {
    mergeTags(result, id3v2.tags);
    audioStart = id3v2.end;
  }

  // 2) FLAC（兼容“ID3v2 被误加在 FLAC 前面”的文件）
  const flac = parseFlac(head, audioStart);
  if (flac) mergeTags(result, flac);

  // 3) ID3v1（优先级最低）
  if (tail) {
    const id3v1 = parseId3v1(tail);
    if (id3v1) mergeTags(result, id3v1);
  }

  return result;
}
