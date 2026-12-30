#!/usr/bin/env python3
"""Run a redacted, end-to-end HIS-to-MRR integration probe.

The probe is intended to run from an approved HIS integration host. Credentials
and the synthetic or approved test identity are read from environment variables,
never from command-line arguments. Reports contain status codes, request IDs,
timings and content digests only. Ticket values, cookies, URLs with query
parameters and patient identifiers are never written to the report.
"""

from __future__ import annotations

import argparse
from dataclasses import dataclass
from datetime import datetime, timezone
import hashlib
import hmac
import http.client
import http.cookiejar
import json
import os
from pathlib import Path
import time
import sys
import urllib.error
import urllib.parse
import urllib.request
import uuid
from typing import Any

TICKET_PATH = "/api/v1/integration/archive/tickets"
SESSION_PATH = "/api/v1/external/archive/session"
CONTEXT_PATH = "/api/v1/external/archive/context"
IMAGES_PATH = "/api/v1/external/archive/images"
IMAGE_PATH = "/api/v1/external/archive/image"
DOWNLOAD_PATH = "/api/v1/external/archive/download"
LOGOUT_PATH = "/api/v1/external/archive/logout"


class ProbeConfigurationError(RuntimeError):
    """Required environment or evidence settings are missing."""


@dataclass(frozen=True)
class ProbeConfig:
    base_url: str
    client_id: str
    secret: str
    external_user_id: str
    bah: str
    sjh: str
    allow_download: bool
    timeout: int


@dataclass(frozen=True)
class HttpResult:
    status: int
    headers: dict[str, str]
    body: bytes
    elapsed_ms: int

    @property
    def request_id(self) -> str:
        return self.headers.get("x-request-id", "")


def utc_now() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="seconds")


def env_required(name: str) -> str:
    value = os.environ.get(name, "").strip()
    if not value:
        raise ProbeConfigurationError(f"缺少环境变量 {name}")
    return value


def load_config(timeout: int) -> ProbeConfig:
    if timeout <= 0:
        raise ProbeConfigurationError("--timeout 必须是正整数")
    base_url = env_required("MRR_HIS_BASE_URL").rstrip("/")
    parsed = urllib.parse.urlparse(base_url)
    if (
        parsed.scheme not in {"http", "https"}
        or not parsed.netloc
        or parsed.query
        or parsed.username
        or parsed.password
    ):
        raise ProbeConfigurationError("MRR_HIS_BASE_URL 必须是没有查询参数的 HTTP(S) 地址")
    return ProbeConfig(
        base_url=base_url,
        client_id=env_required("MRR_HIS_CLIENT_ID"),
        secret=env_required("MRR_HIS_HMAC_SECRET"),
        external_user_id=env_required("MRR_HIS_EXTERNAL_USER_ID"),
        bah=env_required("MRR_HIS_BAH"),
        sjh=os.environ.get("MRR_HIS_SJH", "").strip(),
        allow_download=os.environ.get("MRR_HIS_ALLOW_DOWNLOAD", "false").lower() == "true",
        timeout=timeout,
    )


def canonical_signature(secret: str, timestamp: str, nonce: str, body: bytes) -> str:
    body_hash = hashlib.sha256(body).hexdigest()
    canonical = f"POST\n{TICKET_PATH}\n{timestamp}\n{nonce}\n{body_hash}"
    return hmac.new(secret.encode("utf-8"), canonical.encode("utf-8"), hashlib.sha256).hexdigest()


def redacted_host(base_url: str) -> str:
    return urllib.parse.urlparse(base_url).netloc


def redacted_digest(value: str) -> str:
    return hashlib.sha256(value.encode("utf-8")).hexdigest()[:16]


def parse_json(result: HttpResult) -> dict[str, Any]:
    try:
        value = json.loads(result.body.decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError) as exc:
        raise RuntimeError(f"HTTP {result.status} 返回不是 JSON") from exc
    if not isinstance(value, dict):
        raise RuntimeError(f"HTTP {result.status} 返回格式不是对象")
    return value


class MrrProbeClient:
    def __init__(self, config: ProbeConfig) -> None:
        self.config = config
        self.cookies = http.cookiejar.CookieJar()
        self.opener = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(self.cookies))

    def request(
        self,
        method: str,
        path: str,
        body: bytes | None = None,
        headers: dict[str, str] | None = None,
    ) -> HttpResult:
        request = urllib.request.Request(
            self.config.base_url + path,
            data=body,
            method=method,
            headers=headers or {},
        )
        started = time.perf_counter_ns()
        try:
            with self.opener.open(request, timeout=self.config.timeout) as response:
                raw = response.read()
                status = response.status
                response_headers = {key.lower(): value for key, value in response.headers.items()}
        except urllib.error.HTTPError as error:
            with error:
                raw = error.read()
                status = error.code
                response_headers = {key.lower(): value for key, value in error.headers.items()}
        except (urllib.error.URLError, TimeoutError, http.client.HTTPException, OSError) as exc:
            raise RuntimeError(f"请求 {path} 失败：{type(exc).__name__}") from exc
        elapsed_ms = int((time.perf_counter_ns() - started) / 1_000_000)
        return HttpResult(status, response_headers, raw, elapsed_ms)

    def ticket(self, payload: dict[str, Any], valid_signature: bool = True) -> tuple[HttpResult, str]:
        body = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        timestamp = str(int(time.time()))
        nonce = str(uuid.uuid4())
        signature = canonical_signature(self.config.secret, timestamp, nonce, body)
        if not valid_signature:
            signature = "0" * 64
        result = self.request(
            "POST",
            TICKET_PATH,
            body,
            {
                "Content-Type": "application/json; charset=utf-8",
                "X-MRR-Client-Id": self.config.client_id,
                "X-MRR-Timestamp": timestamp,
                "X-MRR-Nonce": nonce,
                "X-MRR-Signature": signature,
            },
        )
        if result.status != 200:
            return result, ""
        data = parse_json(result).get("data") or {}
        return result, str(data.get("ticket") or "")

    def json_request(self, method: str, path: str, payload: dict[str, Any] | None = None) -> HttpResult:
        body = None
        headers: dict[str, str] = {}
        if payload is not None:
            body = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
            headers["Content-Type"] = "application/json; charset=utf-8"
        return self.request(method, path, body, headers)


def step(name: str, result: HttpResult, expected: set[int], **extra: Any) -> dict[str, Any]:
    entry: dict[str, Any] = {
        "name": name,
        "expectedStatus": sorted(expected),
        "status": result.status,
        "requestId": result.request_id,
        "elapsedMs": result.elapsed_ms,
        "ok": result.status in expected,
    }
    entry.update(extra)
    return entry


def content_digest(body: bytes) -> dict[str, Any]:
    return {"bytes": len(body), "sha256": hashlib.sha256(body).hexdigest()}


def run_probe(config: ProbeConfig) -> dict[str, Any]:
    started = utc_now()
    client = MrrProbeClient(config)
    payload: dict[str, Any] = {
        "externalUserId": config.external_user_id,
        "archives": [{"bah": config.bah, "sjh": config.sjh}] if config.sjh else [{"bah": config.bah}],
        "allowDownload": config.allow_download,
    }
    report: dict[str, Any] = {
        "schema": "mrr-his-field-probe/v1",
        "startedAt": started,
        "targetHost": redacted_host(config.base_url),
        "clientIdDigest": redacted_digest(config.client_id),
        "steps": [],
        "overall": "FAIL",
    }
    steps: list[dict[str, Any]] = report["steps"]

    valid_ticket_result, ticket = client.ticket(payload)
    steps.append(step("create-ticket", valid_ticket_result, {200}, ticketIssued=bool(ticket)))
    if valid_ticket_result.status != 200 or not ticket:
        report["overall"] = "BLOCKED"
        report["finishedAt"] = utc_now()
        return report

    exchange_result = client.json_request("POST", SESSION_PATH, {"ticket": ticket})
    steps.append(step("exchange-session", exchange_result, {200}, cookiePresent=any(c.name == "MRR_ARCHIVE_SESSION" for c in client.cookies)))
    replay_result = client.json_request("POST", SESSION_PATH, {"ticket": ticket})
    steps.append(step("reject-ticket-replay", replay_result, {401}))

    context_result = client.json_request("GET", CONTEXT_PATH)
    steps.append(step("read-session-context", context_result, {200}))
    image_id: int | None = None
    image_list_available = False
    image_list_valid = True
    if context_result.status == 200:
        images_result = client.json_request(
            "GET",
            IMAGES_PATH + "?" + urllib.parse.urlencode({"bah": config.bah, **({"sjh": config.sjh} if config.sjh else {})}),
        )
        try:
            image_payload = parse_json(images_result)
            if "data" not in image_payload or not isinstance(image_payload["data"], list):
                raise RuntimeError("影像清单 data 不是数组")
            image_list = image_payload["data"]
            image_list_available = images_result.status == 200
            if image_list and isinstance(image_list[0], dict):
                image_id = int(image_list[0].get("id"))
        except (RuntimeError, TypeError, ValueError):
            image_list = []
            image_list_valid = False
        image_step = step("read-image-list", images_result, {200}, imageCount=len(image_list), payloadValid=image_list_valid)
        image_step["ok"] = image_step["ok"] and image_list_valid
        steps.append(image_step)

    blocked = context_result.status == 200 and image_list_available and image_list_valid and image_id is None
    if blocked:
        report["overall"] = "BLOCKED"
    else:
        image_result = client.request("GET", f"{IMAGE_PATH}/{image_id}")
        image_extra = content_digest(image_result.body) if image_result.status == 200 else {}
        steps.append(step("read-image-stream", image_result, {200}, **image_extra))

    if config.allow_download and image_id is not None:
        download_result = client.request(
            "GET",
            DOWNLOAD_PATH + "?" + urllib.parse.urlencode({"bah": config.bah, **({"sjh": config.sjh} if config.sjh else {})}),
        )
        steps.append(step("download-archive-zip", download_result, {200}, **(content_digest(download_result.body) if download_result.status == 200 else {})))

    logout_result = client.json_request("POST", LOGOUT_PATH, {})
    steps.append(step("logout-session", logout_result, {200}))
    after_logout = client.json_request("GET", CONTEXT_PATH)
    steps.append(step("reject-after-logout", after_logout, {401}))

    invalid_result, _ = client.ticket(payload, valid_signature=False)
    steps.append(step("reject-invalid-signature", invalid_result, {401}))

    report["finishedAt"] = utc_now()
    if not blocked:
        report["overall"] = "PASS" if all(item["ok"] for item in steps) else "FAIL"
    return report


def write_report(report: dict[str, Any], output: Path) -> None:
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def main() -> int:
    parser = argparse.ArgumentParser(description="在获准 HIS 节点执行 MRR 外部访问联调探针")
    parser.add_argument("--timeout", type=int, default=30, help="单次请求超时秒数")
    parser.add_argument("--evidence", type=Path, help="写入脱敏 JSON 证据文件")
    args = parser.parse_args()
    try:
        config = load_config(args.timeout)
        report = run_probe(config)
    except ProbeConfigurationError as exc:
        print(f"BLOCKED: {exc}", file=sys.stderr)
        return 2
    except RuntimeError as exc:
        print(f"FAIL: {exc}", file=sys.stderr)
        return 1
    if args.evidence:
        write_report(report, args.evidence)
    print(json.dumps({"overall": report["overall"], "steps": len(report["steps"])}, ensure_ascii=False))
    return 0 if report["overall"] == "PASS" else 1


if __name__ == "__main__":
    raise SystemExit(main())
