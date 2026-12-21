from __future__ import annotations

import asyncio
from concurrent.futures import ThreadPoolExecutor
from email.header import Header
import json
import logging
import time
import urllib.request
import uuid
from pathlib import Path
from typing import Any, Dict, Optional, Set

import cv2
import numpy as np
from fastapi import WebSocket

from .config import AppConfig, SNAPSHOTS_DIR, is_safe_external_https_url, prune_old_files

logger = logging.getLogger("smart_barn.notifier")


class Notifier:
    """
    Manages WebSocket broadcasts, snapshot saving with disk retention,
    and external internet push alerts (ntfy.sh / webhook) via a bounded pool.
    """

    def __init__(self) -> None:
        self._clients: Set[WebSocket] = set()
        self._loop: Optional[asyncio.AbstractEventLoop] = None
        self._alert_pool = ThreadPoolExecutor(max_workers=2, thread_name_prefix="AlertPush")

    def set_loop(self, loop: asyncio.AbstractEventLoop) -> None:
        self._loop = loop

    async def connect(self, ws: WebSocket) -> None:
        await ws.accept()
        self._clients.add(ws)

    def disconnect(self, ws: WebSocket) -> None:
        self._clients.discard(ws)

    @property
    def client_count(self) -> int:
        return len(self._clients)

    def save_snapshot(self, frame_bgr: np.ndarray, prefix: str = "intruder") -> str:
        SNAPSHOTS_DIR.mkdir(parents=True, exist_ok=True)
        safe_prefix = Path(prefix).name.replace("..", "_")
        filename = f"{safe_prefix}_{int(time.time() * 1000)}_{uuid.uuid4().hex[:6]}.jpg"
        path = SNAPSHOTS_DIR / filename
        cv2.imwrite(str(path), frame_bgr, [int(cv2.IMWRITE_JPEG_QUALITY), 78])
        prune_old_files(SNAPSHOTS_DIR, "*.jpg", keep=80)
        return filename

    def broadcast_from_thread(self, payload: Dict[str, Any]) -> None:
        if self._loop is None or not self._clients:
            return
        asyncio.run_coroutine_threadsafe(self._broadcast(payload), self._loop)

    async def _broadcast(self, payload: Dict[str, Any]) -> None:
        dead: list[WebSocket] = []
        message = json.dumps(payload, ensure_ascii=False)
        for ws in list(self._clients):
            try:
                await ws.send_text(message)
            except Exception:
                dead.append(ws)
        for ws in dead:
            self._clients.discard(ws)

    def submit_external_alert(
        self,
        cfg: AppConfig,
        title: str,
        message: str,
        snapshot_filename: Optional[str] = None,
    ) -> None:
        self._alert_pool.submit(self.send_external_alert, cfg, title, message, snapshot_filename)

    def send_external_alert(
        self,
        cfg: AppConfig,
        title: str,
        message: str,
        snapshot_filename: Optional[str] = None,
    ) -> None:
        """
        Delivers external alert (ntfy.sh or custom HTTPS webhook) safely with RFC-2047 UTF-8 header encoding.
        """
        ntfy_url = (cfg.ntfy_topic_url or "").strip()
        if ntfy_url and is_safe_external_https_url(ntfy_url):
            try:
                # RFC 2047 Base64 header avoids http.client latin-1 UnicodeEncodeError on Arabic titles
                encoded_title = Header(title, "utf-8").encode()
                headers = {
                    "Title": encoded_title,
                    "Priority": "urgent",
                    "Tags": "rotating_light,sheep",
                    "Content-Type": "text/plain; charset=utf-8",
                }
                req = urllib.request.Request(
                    ntfy_url,
                    data=message.encode("utf-8"),
                    headers=headers,
                    method="POST",
                )
                urllib.request.urlopen(req, timeout=8)
            except Exception as exc:
                logger.warning("ntfy push failed: %s", exc)

        webhook = (cfg.webhook_url or "").strip()
        if webhook and is_safe_external_https_url(webhook):
            try:
                body = json.dumps(
                    {
                        "title": title,
                        "message": message,
                        "snapshot": snapshot_filename,
                        "timestamp": time.time(),
                    },
                    ensure_ascii=False,
                ).encode("utf-8")
                req = urllib.request.Request(
                    webhook,
                    data=body,
                    headers={"Content-Type": "application/json"},
                    method="POST",
                )
                urllib.request.urlopen(req, timeout=8)
            except Exception as exc:
                logger.warning("webhook push failed: %s", exc)
