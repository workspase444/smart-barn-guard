from __future__ import annotations

import importlib.util
import json
import os
from pathlib import Path
from typing import List
from pydantic import BaseModel, Field

BASE_DIR = Path(__file__).resolve().parent.parent
DATA_DIR = BASE_DIR / "data"
SNAPSHOTS_DIR = DATA_DIR / "snapshots"
MODELS_DIR = BASE_DIR / "models"
CONFIG_PATH = DATA_DIR / "config.json"


def is_cloud_cpu_only() -> bool:
    """Returns True on Render/CPU deployments lacking torch/ultralytics."""
    if os.environ.get("RENDER", "").strip().lower() in ("1", "true", "yes"):
        return True
    has_torch = importlib.util.find_spec("torch") is not None
    has_ultralytics = importlib.util.find_spec("ultralytics") is not None
    return not (has_torch and has_ultralytics)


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
    in_direction: str = "left_to_right"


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
    conf_threshold: float = 0.26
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
    heartbeat_interval_sec: float = 5.0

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


def ensure_dirs() -> None:
    DATA_DIR.mkdir(parents=True, exist_ok=True)
    SNAPSHOTS_DIR.mkdir(parents=True, exist_ok=True)
    MODELS_DIR.mkdir(parents=True, exist_ok=True)


def load_config() -> AppConfig:
    ensure_dirs()
    cfg = AppConfig()
    if CONFIG_PATH.exists():
        try:
            raw = json.loads(CONFIG_PATH.read_text(encoding="utf-8"))
            cfg = AppConfig(**raw)
        except Exception:
            cfg = AppConfig()

    env_modal = os.environ.get("MODAL_COUNT_URL", "").strip()
    if env_modal:
        cfg.modal_count_url = env_modal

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
        save_config(cfg)
    return cfg


def save_config(cfg: AppConfig) -> None:
    ensure_dirs()
    CONFIG_PATH.write_text(cfg.model_dump_json(indent=2), encoding="utf-8")
