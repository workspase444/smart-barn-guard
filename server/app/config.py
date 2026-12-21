from __future__ import annotations

import importlib.util
import ipaddress
import json
import logging
import os
import threading
from pathlib import Path
from typing import Any, Dict, List, Optional
from urllib.parse import urlsplit, urlunsplit
from pydantic import BaseModel, Field

logger = logging.getLogger("smart_barn.config")

BASE_DIR = Path(__file__).resolve().parent.parent
DATA_DIR = BASE_DIR / "data"
SNAPSHOTS_DIR = DATA_DIR / "snapshots"
MODELS_DIR = BASE_DIR / "models"
CONFIG_PATH = DATA_DIR / "config.json"

_SYNC_LOCK = threading.Lock()
_PENDING_SYNC_PAYLOAD: Optional[Dict[str, Any]] = None
_SYNC_WORKER_ACTIVE = False


def is_cloud_cpu_only() -> bool:
    """Returns True on Render/CPU deployments lacking torch/ultralytics."""
    if os.environ.get("RENDER", "").strip().lower() in ("1", "true", "yes"):
        return True
    has_torch = importlib.util.find_spec("torch") is not None
    has_ultralytics = importlib.util.find_spec("ultralytics") is not None
    return not (has_torch and has_ultralytics)


def mask_url_credentials(url: str) -> str:
    """Redacts embedded username/password from rtsp:// or http:// URLs for safe API responses."""
    raw = (url or "").strip()
    if not raw or "://" not in raw:
        return raw
    try:
        parts = urlsplit(raw)
        if parts.username is None and parts.password is None:
            return raw
        host = parts.hostname or ""
        if ":" in host and not host.startswith("["):
            host = f"[{host}]"
        port = f":{parts.port}" if parts.port else ""
        masked_netloc = f"***@{host}{port}"
        return urlunsplit((parts.scheme, masked_netloc, parts.path, parts.query, ""))
    except Exception:
        return raw


def is_safe_external_https_url(url: str) -> bool:
    """Allows empty string or public HTTPS URLs only, blocking loopback/private SSRF targets."""
    raw = (url or "").strip()
    if not raw:
        return True
    try:
        parts = urlsplit(raw)
        if parts.scheme.lower() != "https" or not parts.hostname:
            return False
        host = parts.hostname.strip().lower()
        if host in ("localhost", "localhost.localdomain") or host.endswith(".local") or host.endswith(".internal"):
            return False
        try:
            ip = ipaddress.ip_address(host)
            if ip.is_private or ip.is_loopback or ip.is_link_local or ip.is_multicast or ip.is_reserved or ip.is_unspecified:
                return False
        except ValueError:
            pass
        return True
    except Exception:
        return False


def prune_old_files(directory: Path, pattern: str, keep: int) -> None:
    """Deletes oldest files matching pattern past retention cap to keep Render/local disk bounded."""
    try:
        if not directory.exists():
            return
        files = sorted(directory.glob(pattern), key=lambda p: p.stat().st_mtime, reverse=True)
        for old in files[max(0, keep):]:
            old.unlink(missing_ok=True)
    except Exception as exc:
        logger.debug("prune_old_files skipped: %s", exc)


def normalize_camera_role(role: str) -> str:
    r = (role or "both").strip().lower()
    if r in ("thief", "intruder", "security", "guard", "gate"):
        return "thief" if r != "gate" else "gate"
    if r in ("count", "sheep", "barn", "on_demand"):
        return "count" if r != "barn" else "barn"
    if r in ("off", "disabled"):
        return "off"
    return "both"


class Point(BaseModel):
    x: float = Field(ge=0.0, le=1.0)
    y: float = Field(ge=0.0, le=1.0)


class GateLine(BaseModel):
    enabled: bool = True
    start: Point = Field(default_factory=lambda: Point(x=0.5, y=0.15))
    end: Point = Field(default_factory=lambda: Point(x=0.5, y=0.85))
    in_direction: str = "right_to_left"
    one_way: bool = False


class CameraConfig(BaseModel):
    id: str
    name: str = "الكاميرا الرئيسية"
    # "thief" (person detection 24/7), "count" (sheep counting on-demand via Modal), "both", "off"
    role: str = "both"
    video_source: str = ""
    loop_video: bool = True
    armed: bool = True
    point_mode: bool = True
    dense_flock_mode: bool = False
    roi_y_min: float = 0.0
    sahi_cols: int = 4
    sahi_rows: int = 2
    roi_polygon: List[Point] = Field(default_factory=list)
    gate_line: GateLine = Field(default_factory=GateLine)


class AppConfig(BaseModel):
    # Legacy primary camera fields kept for backwards compatibility
    video_source: str = ""
    loop_video: bool = True

    # Global shared AI engine settings ("gpu_rtdetr", "gpu_yolo11m", "onnx_cpu")
    detector_backend: str = "gpu_rtdetr"
    model_path: str = str(MODELS_DIR / "rtdetr-l.pt")
    input_size: int = 960
    conf_threshold: float = 0.24
    person_conf_threshold: float = 0.36
    iou_threshold: float = 0.55
    auto_night_enhance: bool = True
    dense_flock_mode: bool = False
    point_mode: bool = True
    sahi_cols: int = 4
    sahi_rows: int = 2
    roi_y_min: float = 0.0

    # Processing cadence & motion gate
    target_ai_fps: float = 4.0
    motion_gate_enabled: bool = True
    motion_threshold: float = 0.008

    # Intruder / Thief detection defaults
    armed: bool = True
    min_intrusion_frames: int = 2
    alert_cooldown_sec: int = 30
    roi_polygon: List[Point] = Field(default_factory=list)
    gate_line: GateLine = Field(default_factory=GateLine)

    # Multi-camera list
    cameras: List[CameraConfig] = Field(default_factory=list)

    # Optional external internet notifications & Modal GPU on-demand counting
    ntfy_topic_url: str = ""
    webhook_url: str = ""
    modal_count_url: str = ""


def mask_config_for_response(cfg: AppConfig) -> Dict[str, Any]:
    """Serializes AppConfig safely with RTSP credentials redacted."""
    data = cfg.model_dump()
    data["video_source"] = mask_url_credentials(data.get("video_source", ""))
    for cam in data.get("cameras", []):
        cam["video_source"] = mask_url_credentials(cam.get("video_source", ""))
    return data


def resolve_modal_config_url(modal_count_url: str = "") -> str:
    explicit = os.environ.get("MODAL_CONFIG_URL", "").strip()
    if explicit:
        return explicit
    count_url = (modal_count_url or os.environ.get("MODAL_COUNT_URL", "")).strip()
    if "--count-sheep." in count_url:
        return count_url.replace("--count-sheep.", "--barn-config-sync.")
    return ""


def _modal_auth_headers() -> Dict[str, str]:
    tok = os.environ.get("MODAL_AUTH_TOKEN", "").strip()
    return {"Authorization": f"Bearer {tok}"} if tok else {}


def _remote_sync_enabled(modal_count_url: str = "") -> bool:
    if os.environ.get("DISABLE_REMOTE_CONFIG_SYNC", "").strip().lower() in ("1", "true", "yes"):
        return False
    return is_cloud_cpu_only() and bool(resolve_modal_config_url(modal_count_url))


def _fetch_remote_config(sync_url: str) -> Optional[Dict[str, Any]]:
    try:
        import httpx

        resp = httpx.post(sync_url, json={"action": "get"}, headers=_modal_auth_headers(), timeout=6.0)
        if resp.status_code == 200:
            data = resp.json()
            if data.get("ok") and data.get("found") and isinstance(data.get("config"), dict):
                return data["config"]
        else:
            logger.warning("Remote config sync returned status %s", resp.status_code)
    except Exception as exc:
        logger.warning("Failed to fetch remote config from Modal: %s", exc)
    return None


def _schedule_remote_sync(sync_url: str, cfg_dict: Dict[str, Any]) -> None:
    global _PENDING_SYNC_PAYLOAD, _SYNC_WORKER_ACTIVE
    with _SYNC_LOCK:
        _PENDING_SYNC_PAYLOAD = cfg_dict
        if _SYNC_WORKER_ACTIVE:
            return
        _SYNC_WORKER_ACTIVE = True

    def _worker() -> None:
        global _PENDING_SYNC_PAYLOAD, _SYNC_WORKER_ACTIVE
        import httpx

        while True:
            with _SYNC_LOCK:
                payload = _PENDING_SYNC_PAYLOAD
                _PENDING_SYNC_PAYLOAD = None
                if payload is None:
                    _SYNC_WORKER_ACTIVE = False
                    return
            try:
                resp = httpx.post(
                    sync_url,
                    json={"action": "set", "config": payload},
                    headers=_modal_auth_headers(),
                    timeout=10.0,
                )
                if resp.status_code >= 400:
                    logger.warning("Remote config push rejected (%s)", resp.status_code)
            except Exception as exc:
                logger.warning("Remote config push failed: %s", exc)

    threading.Thread(target=_worker, name="ModalConfigSync", daemon=True).start()


def ensure_dirs() -> None:
    DATA_DIR.mkdir(parents=True, exist_ok=True)
    SNAPSHOTS_DIR.mkdir(parents=True, exist_ok=True)
    MODELS_DIR.mkdir(parents=True, exist_ok=True)


def _write_local_config(cfg: AppConfig) -> None:
    ensure_dirs()
    CONFIG_PATH.write_text(cfg.model_dump_json(indent=2), encoding="utf-8")


def load_config() -> AppConfig:
    ensure_dirs()
    cfg = AppConfig()
    loaded_from_source = False

    if CONFIG_PATH.exists():
        try:
            raw = json.loads(CONFIG_PATH.read_text(encoding="utf-8"))
            cfg = AppConfig(**raw)
            loaded_from_source = True
        except Exception:
            cfg = AppConfig()

    env_modal = os.environ.get("MODAL_COUNT_URL", "").strip()
    if env_modal:
        cfg.modal_count_url = env_modal

    # Modal persistent config takes precedence over CAMERAS_CONFIG_JSON seed env var so farmer edits survive Render restarts
    if not loaded_from_source and _remote_sync_enabled(cfg.modal_count_url):
        sync_url = resolve_modal_config_url(cfg.modal_count_url)
        remote_raw = _fetch_remote_config(sync_url)
        if remote_raw:
            try:
                cfg = AppConfig(**remote_raw)
                if env_modal:
                    cfg.modal_count_url = env_modal
                loaded_from_source = True
            except Exception:
                pass

    if not loaded_from_source:
        env_cams_raw = os.environ.get("CAMERAS_CONFIG_JSON", "").strip()
        if env_cams_raw:
            try:
                parsed = json.loads(env_cams_raw)
                if isinstance(parsed, list):
                    cfg = AppConfig(cameras=[CameraConfig(**c) for c in parsed])
                elif isinstance(parsed, dict):
                    cfg = AppConfig(**parsed)
                if env_modal:
                    cfg.modal_count_url = env_modal
                loaded_from_source = True
            except Exception:
                pass

    if is_cloud_cpu_only():
        cfg.detector_backend = "onnx_cpu"
        onnx_640 = MODELS_DIR / "yolo11n_640.onnx"
        onnx_416 = MODELS_DIR / "yolo11n_416.onnx"
        if not Path(cfg.model_path).exists() or cfg.model_path.endswith(".pt"):
            cfg.model_path = str(onnx_640 if onnx_640.exists() else onnx_416)
            cfg.input_size = 640 if onnx_640.exists() else 416
        # Avoid burning 0.1 vCPU Render limits on dense multi-tile CPU slicing
        cfg.target_ai_fps = min(cfg.target_ai_fps, 2.0)

    if not cfg.cameras:
        cfg.cameras = [
            CameraConfig(
                id="cam_1",
                name="الكاميرا الرئيسية",
                role="both",
                video_source=cfg.video_source,
                loop_video=cfg.loop_video,
                armed=cfg.armed,
                point_mode=cfg.point_mode,
                dense_flock_mode=cfg.dense_flock_mode,
                roi_y_min=cfg.roi_y_min,
                sahi_cols=cfg.sahi_cols,
                sahi_rows=cfg.sahi_rows,
                roi_polygon=cfg.roi_polygon,
                gate_line=cfg.gate_line,
            )
        ]
        _write_local_config(cfg)
    elif loaded_from_source:
        _write_local_config(cfg)
    return cfg


def save_config(cfg: AppConfig) -> None:
    _write_local_config(cfg)
    if _remote_sync_enabled(cfg.modal_count_url):
        sync_url = resolve_modal_config_url(cfg.modal_count_url)
        _schedule_remote_sync(sync_url, cfg.model_dump())
