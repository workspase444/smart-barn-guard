from __future__ import annotations

import asyncio
import json
import time
import urllib.request
from pathlib import Path
from typing import Any, Dict, Optional, Set

import cv2
import numpy as np
from fastapi import WebSocket

from .config import AppConfig, SNAPSHOTS_DIR


class Notifier:
    """
    Manages WebSocket broadcasts (to Android Kotlin app & Web UI),
    snapshot saving, and optional external internet push alerts (ntfy / webhook).
    """

    def __init__(self) -> None:
        self._clients: Set[WebSocket] = set()
        self._loop: Optional[asyncio.AbstractEventLoop] = None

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
        filename = f"{prefix}_{int(time.time() * 1000)}.jpg"
        path = SNAPSHOTS_DIR / filename
        # Compress JPEG (quality 78) to keep disk and mobile bandwidth minimal
        cv2.imwrite(str(path), frame_bgr, [int(cv2.IMWRITE_JPEG_QUALITY), 78])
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

    def send_external_alert(
        self,
        cfg: AppConfig,
        title: str,
        message: str,
        snapshot_filename: Optional[str] = None,
    ) -> None:
        """
        Fire-and-forget external alert (ntfy.sh or custom webhook) over internet.
        Uses stdlib urllib so no heavy HTTP dependencies are needed.
        """
        if cfg.ntfy_topic_url:
            try:
                req = urllib.request.Request(
                    cfg.ntfy_topic_url,
                    data=message.encode("utf-8"),
                    headers={
                        "Title": title,
                        "Priority": "urgent",
                        "Tags": "rotating_light,sheep",
                    },
                    method="POST",
                )
                urllib.request.urlopen(req, timeout=5)
            except Exception:
                pass

        if cfg.webhook_url:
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
                    cfg.webhook_url,
                    data=body,
                    headers={"Content-Type": "application/json"},
                    method="POST",
                )
                urllib.request.urlopen(req, timeout=5)
            except Exception:
                pass
