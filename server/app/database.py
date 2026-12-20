from __future__ import annotations

import json
import sqlite3
import threading
import time
from pathlib import Path
from typing import Any, Dict, List, Optional

from .config import DATA_DIR

DB_PATH = DATA_DIR / "surveillance.db"


class Database:
    """Thread-safe lightweight SQLite storage for multi-camera events, counts, and devices."""

    def __init__(self, db_path: Path = DB_PATH) -> None:
        self.db_path = db_path
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self._lock = threading.Lock()
        self._conn = sqlite3.connect(str(self.db_path), check_same_thread=False)
        self._conn.row_factory = sqlite3.Row
        self._init_schema()

    def _init_schema(self) -> None:
        with self._lock, self._conn:
            self._conn.execute(
                """
                CREATE TABLE IF NOT EXISTS events (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    created_at REAL NOT NULL,
                    camera_id TEXT NOT NULL DEFAULT 'cam_1',
                    event_type TEXT NOT NULL,
                    message TEXT NOT NULL,
                    snapshot_filename TEXT,
                    metadata TEXT
                )
                """
            )
            # Safe migration if upgrading from single-camera schema
            cols = {r["name"] for r in self._conn.execute("PRAGMA table_info(events)").fetchall()}
            if "camera_id" not in cols:
                self._conn.execute("ALTER TABLE events ADD COLUMN camera_id TEXT NOT NULL DEFAULT 'cam_1'")

            self._conn.execute(
                """
                CREATE TABLE IF NOT EXISTS counters (
                    key TEXT PRIMARY KEY,
                    value INTEGER NOT NULL DEFAULT 0,
                    updated_at REAL NOT NULL
                )
                """
            )
            self._conn.execute(
                """
                CREATE TABLE IF NOT EXISTS devices (
                    token TEXT PRIMARY KEY,
                    platform TEXT NOT NULL DEFAULT 'android',
                    device_name TEXT,
                    updated_at REAL NOT NULL
                )
                """
            )
            now = time.time()
            for key in ("sheep_in", "sheep_out", "cam_1:sheep_in", "cam_1:sheep_out"):
                self._conn.execute(
                    "INSERT OR IGNORE INTO counters(key, value, updated_at) VALUES (?, 0, ?)",
                    (key, now),
                )

    def add_event(
        self,
        event_type: str,
        message: str,
        snapshot_filename: Optional[str] = None,
        metadata: Optional[Dict[str, Any]] = None,
        camera_id: str = "cam_1",
    ) -> int:
        now = time.time()
        meta_str = json.dumps(metadata or {}, ensure_ascii=False)
        with self._lock, self._conn:
            cur = self._conn.execute(
                """
                INSERT INTO events (created_at, camera_id, event_type, message, snapshot_filename, metadata)
                VALUES (?, ?, ?, ?, ?, ?)
                """,
                (now, camera_id, event_type, message, snapshot_filename, meta_str),
            )
            return int(cur.lastrowid)

    def get_events(
        self,
        limit: int = 50,
        event_type: Optional[str] = None,
        camera_id: Optional[str] = None,
    ) -> List[Dict[str, Any]]:
        clauses = []
        params: List[Any] = []
        if event_type:
            clauses.append("event_type = ?")
            params.append(event_type)
        if camera_id:
            clauses.append("camera_id = ?")
            params.append(camera_id)
        where = ("WHERE " + " AND ".join(clauses)) if clauses else ""
        params.append(limit)

        with self._lock:
            rows = self._conn.execute(
                f"""
                SELECT id, created_at, camera_id, event_type, message, snapshot_filename, metadata
                FROM events {where}
                ORDER BY id DESC LIMIT ?
                """,
                params,
            ).fetchall()

        result: List[Dict[str, Any]] = []
        for r in rows:
            item = dict(r)
            try:
                item["metadata"] = json.loads(item["metadata"] or "{}")
            except Exception:
                item["metadata"] = {}
            result.append(item)
        return result

    def get_counters(self) -> Dict[str, int]:
        with self._lock:
            rows = self._conn.execute("SELECT key, value FROM counters").fetchall()
        return {r["key"]: int(r["value"]) for r in rows}

    def get_camera_counters(self, camera_id: str) -> Dict[str, int]:
        all_c = self.get_counters()
        in_val = all_c.get(f"{camera_id}:sheep_in", all_c.get("sheep_in", 0) if camera_id == "cam_1" else 0)
        out_val = all_c.get(f"{camera_id}:sheep_out", all_c.get("sheep_out", 0) if camera_id == "cam_1" else 0)
        return {"sheep_in": in_val, "sheep_out": out_val}

    def set_camera_counter(self, camera_id: str, metric: str, value: int) -> None:
        self.set_counter(f"{camera_id}:{metric}", value)
        if camera_id == "cam_1":
            self.set_counter(metric, value)

    def set_counter(self, key: str, value: int) -> None:
        now = time.time()
        with self._lock, self._conn:
            self._conn.execute(
                """
                INSERT INTO counters(key, value, updated_at) VALUES (?, ?, ?)
                ON CONFLICT(key) DO UPDATE SET value=excluded.value, updated_at=excluded.updated_at
                """,
                (key, int(value), now),
            )

    def reset_camera_counters(self, camera_id: str) -> None:
        self.set_camera_counter(camera_id, "sheep_in", 0)
        self.set_camera_counter(camera_id, "sheep_out", 0)

    def reset_counters(self) -> None:
        now = time.time()
        with self._lock, self._conn:
            self._conn.execute("UPDATE counters SET value = 0, updated_at = ?", (now,))

    def register_device(self, token: str, platform: str = "android", device_name: str = "") -> None:
        now = time.time()
        with self._lock, self._conn:
            self._conn.execute(
                """
                INSERT INTO devices(token, platform, device_name, updated_at)
                VALUES (?, ?, ?, ?)
                ON CONFLICT(token) DO UPDATE SET
                    platform=excluded.platform,
                    device_name=excluded.device_name,
                    updated_at=excluded.updated_at
                """,
                (token, platform, device_name, now),
            )

    def get_devices(self) -> List[Dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT token, platform, device_name, updated_at FROM devices"
            ).fetchall()
        return [dict(r) for r in rows]
