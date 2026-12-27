#!/usr/bin/env python3
"""Simulate an external system reading an MRR image archive.

The tool exercises the complete server-to-server/browser hand-off:
ticket request, one-time ticket exchange, context lookup, image lookup,
optional image stream/download, and logout. It uses only Python stdlib.
"""

from __future__ import annotations

import argparse
import hashlib
import hmac
import http.client
import json
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
import zipfile
from pathlib import Path
from typing import Any

TICKET_PATH = "/api/v1/integration/archive/tickets"
SESSION_PATH = "/api/v1/external/archive/session"
CONTEXT_PATH = "/api/v1/external/archive/context"
IMAGES_PATH = "/api/v1/external/archive/images"
IMAGE_PATH = "/api/v1/external/archive/image"
DOWNLOAD_PATH = "/api/v1/external/archive/download"
LOGOUT_PATH = "/api/v1/external/archive/logout"


class NoRedirectHandler(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, request, fp, code, msg, headers, newurl):
        return None


def parse_pair(value: str) -> dict[str, str]:
    parts = value.split(":", 1)
    if len(parts) != 2 or not all(part.strip() for part in parts):
        raise argparse.ArgumentTypeError("精确病案必须使用 BAH:SJH 格式")
    return {"bah": parts[0].strip(), "sjh": parts[1].strip()}


def build_payload(args: argparse.Namespace) -> dict[str, Any]:
    payload: dict[str, Any] = {
        "externalUserId": args.external_user_id,
        "allowDownload": args.allow_download,
    }
    if args.id_card:
        raise ValueError("外部身份证选择器已停用，请提供明确病案范围")
    if len(args.bah) == 1:
        payload["bah"] = args.bah[0]
    elif args.bah:
        payload["bahs"] = args.bah
    if len(args.sjh) == 1:
        payload["sjh"] = args.sjh[0]
    elif args.sjh:
        payload["sjhs"] = args.sjh
    if args.archive:
        payload["archives"] = args.archive
    if not any(key in payload for key in ("bah", "sjh", "bahs", "sjhs", "archives")):
        raise ValueError("至少提供一种访问条件：病案号、上架号或精确病案配对")
    return payload


def sign(secret: str, timestamp: str, nonce: str, body: bytes) -> str:
    body_hash = hashlib.sha256(body).hexdigest()
    canonical = f"POST\n{TICKET_PATH}\n{timestamp}\n{nonce}\n{body_hash}"
    return hmac.new(secret.encode("utf-8"), canonical.encode("utf-8"), hashlib.sha256).hexdigest()


def api_url(base_url: str, path: str) -> str:
    return base_url.rstrip("/") + path


def read_response(response: Any) -> tuple[int, bytes, dict[str, str]]:
    return response.status, response.read(), dict(response.headers.items())


def request_json(
    opener: urllib.request.OpenerDirector,
    url: str,
    *,
    method: str = "GET",
    body: bytes | None = None,
    headers: dict[str, str] | None = None,
    timeout: int,
) -> tuple[int, dict[str, Any]]:
    request = urllib.request.Request(url, data=body, method=method, headers=headers or {})
    try:
        with opener.open(request, timeout=timeout) as response:
            status, raw, _ = read_response(response)
    except urllib.error.HTTPError as exc:
        with exc:
            status, raw, _ = read_response(exc)
    try:
        data = json.loads(raw.decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError) as exc:
        if status >= 400:
            return status, {}
        raise RuntimeError(f"接口返回不是 JSON（HTTP {status}）") from exc
    if not isinstance(data, dict):
        raise RuntimeError(f"接口返回格式异常（HTTP {status}）")
    return status, data


def require_success(step: str, status: int, data: dict[str, Any]) -> Any:
    if status < 200 or status >= 300 or data.get("code") != 200:
        raise RuntimeError(f"{step}失败: HTTP {status}")
    return data.get("data", {})


def logout(opener: urllib.request.OpenerDirector, url: str, timeout: int) -> None:
    # This opener owns one isolated session. Never exchange the ticket again.
    for attempt in range(2):
        try:
            status, payload = request_json(opener, url, method="POST", timeout=timeout)
        except RuntimeError as exc:
            raise RuntimeError("退出未确认") from exc
        except (OSError, http.client.HTTPException) as exc:
            if attempt:
                raise RuntimeError("退出未确认") from exc
        else:
            if status == 200 and payload.get("code") == 200:
                print_step("退出外部会话", status, "已确认")
                return
            failure = payload.get("code") if status == 200 else status
            if attempt or failure not in (502, 503, 504):
                raise RuntimeError(f"退出未确认（HTTP {status}）")
        time.sleep(0.25)


def download_archive(
    opener: urllib.request.OpenerDirector, url: str, output: Path, timeout: int
) -> int:
    request = urllib.request.Request(url, method="GET")
    try:
        with opener.open(request, timeout=timeout) as response:
            content = response.read()
            output.parent.mkdir(parents=True, exist_ok=True)
            output.write_bytes(content)
            try:
                with zipfile.ZipFile(output) as archive:
                    if not archive.infolist():
                        raise RuntimeError("下载的 ZIP 不包含任何影像文件")
            except zipfile.BadZipFile as exc:
                raise RuntimeError("下载结果不是有效 ZIP") from exc
            return response.status
    except urllib.error.HTTPError as exc:
        exc.close()
        raise RuntimeError(f"下载失败: HTTP {exc.code}") from exc
    except urllib.error.URLError as exc:
        raise RuntimeError("下载失败") from exc
    except OSError as exc:
        raise RuntimeError("无法写入下载文件") from exc


def print_step(name: str, status: int, detail: str) -> None:
    print(f"[{status}] {name}: {detail}")


def main() -> int:
    parser = argparse.ArgumentParser(description="模拟外部系统完整访问 MRR 影像档案袋")
    parser.add_argument("--base-url", required=True, help="MRR 地址，例如 http://localhost:18045")
    parser.add_argument("--client-id", required=True, help="外部系统 client-id")
    parser.add_argument("--secret", required=True, help="外部系统 HMAC 密钥")
    parser.add_argument("--external-user-id", required=True, help="外部系统当前用户 ID")
    parser.add_argument("--id-card", help="历史参数，已停用")
    parser.add_argument("--bah", action="append", default=[], help="病案号，可重复")
    parser.add_argument("--sjh", action="append", default=[], help="上架号，可重复")
    parser.add_argument("--archive", action="append", type=parse_pair, default=[], metavar="BAH:SJH", help="精确病案配对，可重复")
    parser.add_argument("--allow-download", action="store_true", help="申请批量下载权限")
    parser.add_argument("--download", metavar="ZIP_PATH", help="下载首个档案 ZIP 到指定文件")
    parser.add_argument("--image-id", type=int, help="指定要测试读取的影像 ID；默认使用首个影像")
    parser.add_argument("--timeout", type=int, default=30, help="每个请求超时秒数，默认 30")
    args = parser.parse_args()

    if args.download and not args.allow_download:
        parser.error("使用 --download 时必须同时指定 --allow-download")

    try:
        payload = build_payload(args)
        body = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        timestamp = str(int(time.time()))
        nonce = str(uuid.uuid4())
        signature = sign(args.secret, timestamp, nonce, body)
        ticket_headers = {
            "Content-Type": "application/json; charset=utf-8",
            "X-MRR-Client-Id": args.client_id,
            "X-MRR-Timestamp": timestamp,
            "X-MRR-Nonce": nonce,
            "X-MRR-Signature": signature,
        }

        cookie_jar = urllib.request.HTTPCookieProcessor()
        opener = urllib.request.build_opener(cookie_jar, NoRedirectHandler())
        ticket_status, ticket_json = request_json(
            opener, api_url(args.base_url, TICKET_PATH), method="POST", body=body,
            headers=ticket_headers, timeout=args.timeout,
        )
        ticket_data = require_success("申请票据", ticket_status, ticket_json)
        ticket = ticket_data.get("ticket")
        if not ticket:
            raise RuntimeError("申请票据响应缺少 ticket")
        print_step("申请一次性票据", ticket_status, "已签发")

        def has_session() -> bool:
            return any(cookie.name == "MRR_ARCHIVE_SESSION" and cookie.value for cookie in cookie_jar.cookiejar)

        try:
            session_status, session_json = request_json(
                opener, api_url(args.base_url, SESSION_PATH), method="POST",
                body=json.dumps({"ticket": ticket}, separators=(",", ":")).encode("utf-8"),
                headers={"Content-Type": "application/json"}, timeout=args.timeout,
            )
            require_success("兑换会话", session_status, session_json)
            if not has_session():
                raise RuntimeError("未收到外部会话 Cookie")
            print_step("兑换短期会话", session_status, "已兑换")

            context_status, context_json = request_json(opener, api_url(args.base_url, CONTEXT_PATH), timeout=args.timeout)
            context_data = require_success("读取会话上下文", context_status, context_json)
            cases = context_data.get("cases") or []
            print_step("读取会话上下文", context_status, f"authorizedArchives={len(cases)}")
            if not cases:
                raise RuntimeError("会话未返回任何授权档案")

            selected = cases[0]
            bah, sjh = selected.get("bah", ""), selected.get("sjh", "")
            query = urllib.parse.urlencode({key: value for key, value in (("bah", bah), ("sjh", sjh)) if value})
            images_status, images_json = request_json(opener, api_url(args.base_url, f"{IMAGES_PATH}?{query}"), timeout=args.timeout)
            images_data = require_success("读取档案影像", images_status, images_json)
            print_step("读取档案影像", images_status, f"images={len(images_data) if isinstance(images_data, list) else 0}")

            image_id = args.image_id
            if image_id is None and isinstance(images_data, list) and images_data:
                image_id = images_data[0].get("id")
            if image_id is not None:
                with opener.open(api_url(args.base_url, f"{IMAGE_PATH}/{int(image_id)}"), timeout=args.timeout) as response:
                    media = response.headers.get_content_type()
                    if response.status != 200 or not (media.startswith("image/") or media == "application/octet-stream"):
                        raise RuntimeError("影像响应格式异常")
                    received = 0
                    while chunk := response.read(65536):
                        received += len(chunk)
                    if not received or (response.length is not None and response.length > 0):
                        raise RuntimeError("未收到影像内容")
                    print_step("读取影像", response.status, "已收到影像流")

            if args.download:
                download_query = urllib.parse.urlencode({key: value for key, value in (("bah", bah), ("sjh", sjh)) if value})
                download_status = download_archive(opener, api_url(args.base_url, f"{DOWNLOAD_PATH}?{download_query}"), Path(args.download), args.timeout)
                print_step("下载档案 ZIP", download_status, "已下载")
        finally:
            if has_session():
                logout(opener, api_url(args.base_url, LOGOUT_PATH), args.timeout)
        print("模拟访问完成")
        return 0
    except (OSError, http.client.HTTPException, ValueError, TypeError, AttributeError):
        print("模拟访问失败，请核对连接和响应格式", file=sys.stderr)
        return 1
    except RuntimeError as exc:
        print(f"模拟访问失败: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
