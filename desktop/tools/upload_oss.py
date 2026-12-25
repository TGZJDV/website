# -*- coding: utf-8 -*-
"""
把 Windows 安装包上传到 OSS（S3 兼容接口，AWS SigV4 签名）。

凭据从 api/.dev.vars（本地开发用，已被 gitignore）读取；可用 --key 指定目标 key。

用法：
    python tools/upload_oss.py "Output/FamousMusic_v1.2.3_安装程序.exe" installers/FamousMusic-1.2.3-setup.exe
"""
import hashlib
import hmac
import os
import sys
import urllib.request
import datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
REPO = ROOT.parent


def load_dev_vars():
    p = REPO / "api" / ".dev.vars"
    data = {}
    for line in p.read_text(encoding="utf-8", errors="ignore").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        data[k.strip()] = v.strip().strip('"').strip("'")
    return data


def sign(key: bytes, msg: str) -> bytes:
    return hmac.new(key, msg.encode("utf-8"), hashlib.sha256).digest()


def main():
    if len(sys.argv) < 3:
        print(__doc__)
        sys.exit(1)
    file_path = Path(sys.argv[1])
    key = sys.argv[2].lstrip("/")
    cfg = load_dev_vars()
    ak = cfg["OSS_ACCESS_KEY"]
    sk = cfg["OSS_SECRET_KEY"]
    region = cfg.get("OSS_REGION", "cn-beijing")
    endpoint = cfg["OSS_ENDPOINT"]
    host = f"{cfg['OSS_BUCKET']}.{endpoint}"

    body = file_path.read_bytes()
    payload_hash = hashlib.sha256(body).hexdigest()
    now = datetime.datetime.now(datetime.timezone.utc)
    amz_date = now.strftime("%Y%m%dT%H%M%SZ")
    date_stamp = now.strftime("%Y%m%d")

    # 不参与签名的 Content-Length 由 urllib 自动加
    content_type = "application/octet-stream"
    canonical_uri = "/" + key
    canonical_query = ""
    canonical_headers = (
        f"content-type:{content_type}\n"
        f"host:{host}\n"
        f"x-amz-content-sha256:{payload_hash}\n"
        f"x-amz-date:{amz_date}\n"
    )
    signed_headers = "content-type;host;x-amz-content-sha256;x-amz-date"
    canonical_request = "\n".join(
        ["PUT", canonical_uri, canonical_query, canonical_headers, signed_headers, payload_hash]
    )
    scope = f"{date_stamp}/{region}/s3/aws4_request"
    string_to_sign = "\n".join(
        ["AWS4-HMAC-SHA256", amz_date, scope, hashlib.sha256(canonical_request.encode("utf-8")).hexdigest()]
    )
    k_date = sign(("AWS4" + sk).encode("utf-8"), date_stamp)
    k_region = sign(k_date, region)
    k_service = sign(k_region, "s3")
    k_signing = sign(k_service, "aws4_request")
    signature = hmac.new(k_signing, string_to_sign.encode("utf-8"), hashlib.sha256).hexdigest()

    auth = (
        f"AWS4-HMAC-SHA256 Credential={ak}/{scope}, "
        f"SignedHeaders={signed_headers}, Signature={signature}"
    )
    req = urllib.request.Request(
        f"https://{host}/{key}",
        data=body,
        method="PUT",
        headers={
            "Content-Type": content_type,
            "x-amz-date": amz_date,
            "x-amz-content-sha256": payload_hash,
            "Authorization": auth,
        },
    )
    try:
        with urllib.request.urlopen(req, timeout=600) as resp:
            print("upload ok:", resp.status, resp.headers.get("ETag", ""))
    except urllib.error.HTTPError as e:
        print("upload failed:", e.code, e.read()[:500])
        sys.exit(1)


if __name__ == "__main__":
    main()
