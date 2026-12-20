from __future__ import annotations

from pathlib import Path
import threading
import time
from typing import Any, Dict, List, Optional

import cv2
import numpy as np

from .config import (
    AppConfig,
    CameraConfig,
    DATA_DIR,
    GateLine,
    MODELS_DIR,
    is_cloud_cpu_only,
    normalize_camera_role,
    save_config,
)
from .database import Database
from .detector import Detection, HighAccuracyGpuDetector, MotionGate, OnnxYoloDetector
from .notifier import Notifier
from .tracker import AnalysisResult, SceneTracker


class DetectorManager:
    """
    Holds ONE shared AI detector instance across all cameras so multiple cameras
    never duplicate GPU VRAM or RAM. Thread-safe inference lock ensures clean GPU scheduling.
    """

    def __init__(self, cfg: AppConfig) -> None:
        self._lock = threading.Lock()
        self.cfg = cfg
        self.detector = self._build(cfg)
        self._fast_gate_det: Optional[OnnxYoloDetector] = None

    def _build(self, cfg: AppConfig):
        if cfg.detector_backend in ("gpu_rtdetr", "gpu_yolo11m"):
            gpu_det = HighAccuracyGpuDetector(
                backend=cfg.detector_backend,
                model_path=cfg.model_path,
                input_size=cfg.input_size,
                conf_threshold=cfg.conf_threshold,
                person_conf_threshold=cfg.person_conf_threshold,
                iou_threshold=cfg.iou_threshold,
                auto_night_enhance=cfg.auto_night_enhance,
            )
            if gpu_det.is_ready:
                return gpu_det
        return OnnxYoloDetector(
            model_path=cfg.model_path,
            input_size=cfg.input_size,
            conf_threshold=cfg.conf_threshold,
            person_conf_threshold=cfg.person_conf_threshold,
            iou_threshold=cfg.iou_threshold,
            auto_night_enhance=cfg.auto_night_enhance,
        )

    @property
    def is_ready(self) -> bool:
        return self.detector.is_ready

    def update_settings(self, new_cfg: AppConfig) -> None:
        backend_changed = new_cfg.detector_backend != self.cfg.detector_backend
        with self._lock:
            self.cfg = new_cfg
            if backend_changed:
                self.detector = self._build(new_cfg)
            elif isinstance(self.detector, HighAccuracyGpuDetector):
                self.detector.reload_if_needed(new_cfg.detector_backend, new_cfg.model_path, new_cfg.input_size)
            else:
                self.detector.reload_if_needed(new_cfg.model_path, new_cfg.input_size)
            self.detector.conf_threshold = new_cfg.conf_threshold
            self.detector.person_conf_threshold = new_cfg.person_conf_threshold
            self.detector.iou_threshold = new_cfg.iou_threshold
            self.detector.auto_night_enhance = new_cfg.auto_night_enhance

    def infer(
        self,
        frame_bgr: np.ndarray,
        cam_cfg: CameraConfig,
        app_cfg: AppConfig,
        target_classes: Optional[tuple[int, ...]] = None,
    ) -> List[Detection]:
        with self._lock:
            if not self.detector.is_ready:
                return []
            # Avoid heavy dense tile slicing on continuous CPU loop (use Modal GPU on-demand instead)
            allow_tiled = cam_cfg.dense_flock_mode and (
                isinstance(self.detector, HighAccuracyGpuDetector) or not is_cloud_cpu_only()
            )
            if allow_tiled:
                if isinstance(self.detector, HighAccuracyGpuDetector):
                    return self.detector.detect_tiled(
                        frame_bgr,
                        app_cfg.conf_threshold,
                        app_cfg.person_conf_threshold,
                        app_cfg.iou_threshold,
                        cols=cam_cfg.sahi_cols,
                        rows=cam_cfg.sahi_rows,
                        roi_y_min=cam_cfg.roi_y_min,
                        target_classes=target_classes,
                    )
                return self.detector.detect_tiled(
                    frame_bgr,
                    app_cfg.conf_threshold,
                    app_cfg.person_conf_threshold,
                    app_cfg.iou_threshold,
                    target_classes=target_classes,
                )
            if isinstance(self.detector, HighAccuracyGpuDetector):
                return self.detector.detect(
                    frame_bgr,
                    app_cfg.conf_threshold,
                    app_cfg.person_conf_threshold,
                    app_cfg.iou_threshold,
                    roi_y_min=cam_cfg.roi_y_min,
                    target_classes=target_classes,
                )
            return self.detector.detect(
                frame_bgr,
                app_cfg.conf_threshold,
                app_cfg.person_conf_threshold,
                app_cfg.iou_threshold,
                target_classes=target_classes,
            )

    def infer_gate_frame(self, frame_bgr: np.ndarray, app_cfg: AppConfig) -> List[Detection]:
        """High-recall sheep-only detection optimized for sequential gate-entry video analysis (no Modal)."""
        gate_conf = min(app_cfg.conf_threshold, 0.22)
        gate_iou = max(app_cfg.iou_threshold, 0.60)
        with self._lock:
            if is_cloud_cpu_only():
                onnx_416 = MODELS_DIR / "yolo11n_416.onnx"
                if self._fast_gate_det is None and onnx_416.exists():
                    self._fast_gate_det = OnnxYoloDetector(
                        model_path=str(onnx_416),
                        input_size=416,
                        conf_threshold=gate_conf,
                        person_conf_threshold=app_cfg.person_conf_threshold,
                        iou_threshold=gate_iou,
                        auto_night_enhance=app_cfg.auto_night_enhance,
                    )
                if self._fast_gate_det is not None and self._fast_gate_det.is_ready:
                    return self._fast_gate_det.detect(
                        frame_bgr,
                        gate_conf,
                        app_cfg.person_conf_threshold,
                        gate_iou,
                        target_classes=(18,),
                    )
            if not self.detector.is_ready:
                return []
            if isinstance(self.detector, HighAccuracyGpuDetector):
                return self.detector.detect(
                    frame_bgr,
                    gate_conf,
                    app_cfg.person_conf_threshold,
                    gate_iou,
                    target_classes=(18,),
                )
            return self.detector.detect(
                frame_bgr,
                gate_conf,
                app_cfg.person_conf_threshold,
                gate_iou,
                target_classes=(18,),
            )


class CameraWorker:
    """Dedicated capture, MotionGate, tracking, and on-demand stream encoding for one camera."""

    def __init__(
        self,
        cam_cfg: CameraConfig,
        manager: "MultiCameraManager",
    ) -> None:
        self.cam_cfg = cam_cfg
        self.manager = manager
        self.motion_gate = MotionGate()
        self.tracker = SceneTracker()

        self._lock = threading.Lock()
        self._stop_event = threading.Event()
        self._source_changed = threading.Event()
        self._thread: Optional[threading.Thread] = None

        self._cap: Optional[cv2.VideoCapture] = None
        self._static_image: Optional[np.ndarray] = None
        self._latest_jpeg: Optional[bytes] = None
        self._latest_raw_jpeg: Optional[bytes] = None
        self._latest_jpeg_seq: int = 0
        self._stream_viewers: int = 0
        self._remote_points: List[Dict[str, Any]] = []
        self._last_modal_count_at: float = 0.0

        counters = manager.db.get_camera_counters(cam_cfg.id)
        self.total_in: int = counters.get("sheep_in", 0)
        self.total_out: int = counters.get("sheep_out", 0)
        self.live_sheep: int = 0
        self.intruder_active: bool = False
        self.status_text: str = "idle"
        self.motion_detected: bool = False
        self.motion_ratio: float = 0.0
        self.last_inference_ms: float = 0.0
        self.ai_frames_processed: int = 0
        self.ai_frames_skipped: int = 0
        self._last_analysis: Optional[AnalysisResult] = None
        self._last_ai_time: float = 0.0
        self._recording_active: bool = False
        self._recording_path: Optional[Path] = None
        self._recording_writer: Optional[cv2.VideoWriter] = None
        self._recording_started_at: float = 0.0
        self._recording_frames: int = 0
        self._last_rec_frame_at: float = 0.0

    def start(self) -> None:
        if self._thread is not None and self._thread.is_alive():
            return
        self._stop_event.clear()
        self._thread = threading.Thread(target=self._run, name=f"CamWorker-{self.cam_cfg.id}", daemon=True)
        self._thread.start()

    def stop(self) -> None:
        self._stop_event.set()
        if self._thread is not None:
            self._thread.join(timeout=2.5)
        self._release_capture()

    def add_viewer(self) -> None:
        with self._lock:
            self._stream_viewers += 1

    def remove_viewer(self) -> None:
        with self._lock:
            self._stream_viewers = max(0, self._stream_viewers - 1)

    def get_latest_jpeg(self) -> tuple[Optional[bytes], int]:
        with self._lock:
            return self._latest_jpeg, self._latest_jpeg_seq

    def _encode_raw_frame(self, frame: np.ndarray) -> Optional[bytes]:
        fh, fw = frame.shape[:2]
        raw = frame
        if fw > 1280:
            scale = 1280.0 / fw
            raw = cv2.resize(frame, (1280, int(fh * scale)), interpolation=cv2.INTER_AREA)
        ok, buf = cv2.imencode(".jpg", raw, [int(cv2.IMWRITE_JPEG_QUALITY), 90])
        return buf.tobytes() if ok else None

    def grab_raw_jpeg(self) -> Optional[bytes]:
        with self._lock:
            if self._latest_raw_jpeg is not None:
                return self._latest_raw_jpeg
            src = (self.cam_cfg.video_source or "").strip()
        if not src:
            return None
        if src.lower().endswith((".jpg", ".jpeg", ".png", ".webp", ".bmp")):
            img = cv2.imread(src)
            if img is not None:
                return self._encode_raw_frame(img)
        cap_arg: Any = int(src) if src.isdigit() else src
        cap = cv2.VideoCapture(cap_arg)
        if not cap.isOpened():
            cap.release()
            return None
        ok, frame = cap.read()
        cap.release()
        if not ok or frame is None:
            return None
        return self._encode_raw_frame(frame)

    def apply_remote_count_result(self, img_bytes: bytes, res_data: Dict[str, Any]) -> None:
        count = int(res_data.get("count", 0))
        pts = list(res_data.get("points") or [])
        elapsed_ms = float(res_data.get("inference_ms", 0.0))
        arr = np.frombuffer(img_bytes, dtype=np.uint8)
        frame = cv2.imdecode(arr, cv2.IMREAD_COLOR)

        with self._lock:
            self.live_sheep = count
            self.last_inference_ms = elapsed_ms
            self._remote_points = pts
            self._last_modal_count_at = time.time()
            self._latest_raw_jpeg = img_bytes
            cam_cfg = self.cam_cfg
            self.status_text = "counted_on_demand"

        if frame is not None:
            vis = self._draw_overlay(frame, cam_cfg, None)
            vh, vw = vis.shape[:2]
            if vw > 960:
                vis = cv2.resize(vis, (960, int(vh * (960.0 / vw))), interpolation=cv2.INTER_AREA)
            ok_jpg, buf = cv2.imencode(".jpg", vis, [int(cv2.IMWRITE_JPEG_QUALITY), 80])
            if ok_jpg:
                with self._lock:
                    self._latest_jpeg = buf.tobytes()
                    self._latest_jpeg_seq += 1

        self.manager.db.add_event(
            "sheep_count",
            f"[{cam_cfg.name}] عدّ الأغنام عند الطلب: {count} رأس",
            metadata={"count": count, "use_sahi": res_data.get("use_sahi", True), "model": res_data.get("model", "")},
            camera_id=cam_cfg.id,
        )
        self.manager.broadcast_status()

    def update_camera_config(self, new_cam: CameraConfig, force_reanalyze: bool = False) -> None:
        source_changed = new_cam.video_source != self.cam_cfg.video_source
        reanalyze = (
            force_reanalyze
            or source_changed
            or (new_cam.dense_flock_mode != self.cam_cfg.dense_flock_mode)
            or (new_cam.roi_y_min != self.cam_cfg.roi_y_min)
        )
        with self._lock:
            self.cam_cfg = new_cam
        if reanalyze:
            self._last_analysis = None
        if source_changed:
            self.tracker.reset()
            self.motion_gate.reset()
            self._source_changed.set()

    def reset_counts(self) -> None:
        with self._lock:
            self.total_in = 0
            self.total_out = 0
            self.manager.db.reset_camera_counters(self.cam_cfg.id)
        self.manager.broadcast_status()

    def start_recording(self) -> Dict[str, Any]:
        with self._lock:
            if not (self.cam_cfg.video_source or "").strip():
                return {"ok": False, "error": "لا توجد كاميرا مربوطة للتسجيل"}
            if self._recording_active and self._recording_path is not None:
                return {
                    "ok": True,
                    "recording_active": True,
                    "recording_path": str(self._recording_path),
                    "recording_elapsed_sec": round(max(0.0, time.time() - self._recording_started_at), 1),
                }
            videos_dir = DATA_DIR / "videos"
            videos_dir.mkdir(parents=True, exist_ok=True)
            out_path = videos_dir / f"gate_rec_{self.cam_cfg.id}_{int(time.time())}.mp4"
            self._recording_path = out_path
            self._recording_writer = None
            self._recording_started_at = time.time()
            self._recording_frames = 0
            self._last_rec_frame_at = 0.0
            self._recording_active = True
        self.manager.broadcast_status()
        return {"ok": True, "recording_active": True, "recording_path": str(out_path)}

    def stop_recording(self) -> Optional[Path]:
        with self._lock:
            self._recording_active = False
            writer = self._recording_writer
            self._recording_writer = None
            path = self._recording_path
            frames = self._recording_frames
        if writer is not None:
            try:
                writer.release()
            except Exception:
                pass
        self.manager.broadcast_status()
        if path is not None and path.exists() and frames > 0:
            return path
        return None

    def _write_recording_frame_if_active(self, frame: np.ndarray) -> None:
        now = time.time()
        with self._lock:
            if not self._recording_active or self._recording_path is None:
                return
            if (now - self._last_rec_frame_at) < 0.095:  # ~10 FPS crisp recording
                return
            self._last_rec_frame_at = now
            rec_frame = frame
            fh, fw = frame.shape[:2]
            if fw > 960:
                rec_frame = cv2.resize(frame, (960, int(fh * (960.0 / fw))), interpolation=cv2.INTER_AREA)
            rh, rw = rec_frame.shape[:2]
            if self._recording_writer is None:
                fourcc = cv2.VideoWriter_fourcc(*"mp4v")
                self._recording_writer = cv2.VideoWriter(str(self._recording_path), fourcc, 10.0, (rw, rh))
            writer = self._recording_writer
            if writer is not None and writer.isOpened():
                writer.write(rec_frame)
                self._recording_frames += 1

    def get_status(self) -> Dict[str, Any]:
        with self._lock:
            c = self.cam_cfg
            app_cfg = self.manager.cfg
            rec_elapsed = round(max(0.0, time.time() - self._recording_started_at), 1) if self._recording_active else 0.0
            return {
                "id": c.id,
                "name": c.name,
                "role": c.role,
                "status": self.status_text,
                "model_ready": self.manager.detector_mgr.is_ready,
                "detector_backend": app_cfg.detector_backend,
                "dense_flock_mode": c.dense_flock_mode,
                "point_mode": c.point_mode,
                "roi_y_min": c.roi_y_min,
                "video_source": c.video_source,
                "armed": c.armed,
                "live_sheep": self.live_sheep,
                "sheep_in": self.total_in,
                "sheep_out": self.total_out,
                "barn_balance": max(0, self.total_in - self.total_out),
                "intruder_active": self.intruder_active,
                "motion_detected": self.motion_detected,
                "motion_ratio": round(self.motion_ratio, 4),
                "last_inference_ms": round(self.last_inference_ms, 1),
                "ai_frames_processed": self.ai_frames_processed,
                "ai_frames_skipped": self.ai_frames_skipped,
                "stream_viewers": self._stream_viewers,
                "last_modal_count_at": self._last_modal_count_at,
                "recording_active": self._recording_active,
                "recording_elapsed_sec": rec_elapsed,
                "recording_frames": self._recording_frames,
                "gate_in_direction": c.gate_line.in_direction,
                "gate_one_way": c.gate_line.one_way,
            }

    def _release_capture(self) -> None:
        self._static_image = None
        if self._cap is not None:
            try:
                self._cap.release()
            except Exception:
                pass
            self._cap = None

    def _open_capture(self, source: str) -> Optional[cv2.VideoCapture]:
        source = (source or "").strip()
        if not source:
            return None
        if source.lower().endswith((".jpg", ".jpeg", ".png", ".webp", ".bmp")):
            img = cv2.imread(source)
            if img is not None:
                self._static_image = img
                return None
        cap_arg: Any = int(source) if source.isdigit() else source
        cap = cv2.VideoCapture(cap_arg)
        if not cap.isOpened():
            cap.release()
            return None
        cap.set(cv2.CAP_PROP_BUFFERSIZE, 1)
        return cap

    def _draw_overlay(self, frame: np.ndarray, cam_cfg: CameraConfig, res: Optional[AnalysisResult]) -> np.ndarray:
        out = frame.copy()
        h, w = out.shape[:2]

        if len(cam_cfg.roi_polygon) >= 3:
            pts = np.array([[int(p.x * w), int(p.y * h)] for p in cam_cfg.roi_polygon], dtype=np.int32)
            color = (0, 0, 255) if cam_cfg.armed else (140, 140, 140)
            cv2.polylines(out, [pts], isClosed=True, color=color, thickness=2)

        if cam_cfg.gate_line.enabled:
            p1 = (int(cam_cfg.gate_line.start.x * w), int(cam_cfg.gate_line.start.y * h))
            p2 = (int(cam_cfg.gate_line.end.x * w), int(cam_cfg.gate_line.end.y * h))
            cv2.line(out, p1, p2, (255, 200, 0), 2)
            cv2.circle(out, p1, 5, (255, 200, 0), -1)
            cv2.circle(out, p2, 5, (255, 200, 0), -1)
            # Draw entry arrow indicator perpendicular to gate line
            mx, my = (p1[0] + p2[0]) // 2, (p1[1] + p2[1]) // 2
            dx, dy = p2[0] - p1[0], p2[1] - p1[1]
            ln = max(1.0, float((dx * dx + dy * dy) ** 0.5))
            # Match tracker canonical direction: vertical -> right, horizontal -> down for left_to_right
            if abs(dy) >= abs(dx):
                nx, ny = (1.0, 0.0)
            else:
                nx, ny = (0.0, 1.0)
            sign = 1.0 if cam_cfg.gate_line.in_direction == "left_to_right" else -1.0
            tip = (int(mx + nx * sign * 28), int(my + ny * sign * 28))
            cv2.arrowedLine(out, (mx, my), tip, (34, 197, 94), 2, tipLength=0.4)

        if res is not None:
            sheep_idx = 0
            for trk in res.tracks:
                x1, y1, x2, y2 = trk.bbox
                if trk.label == "person":
                    box_color = (0, 0, 255) if cam_cfg.armed else (0, 165, 255)
                    cv2.rectangle(out, (x1, y1), (x2, y2), box_color, 3)
                    cv2.putText(
                        out,
                        f"INTRUDER #{trk.track_id} {trk.confidence:.2f}",
                        (x1, max(20, y1 - 8)),
                        cv2.FONT_HERSHEY_SIMPLEX,
                        0.6,
                        box_color,
                        2,
                        cv2.LINE_AA,
                    )
                elif cam_cfg.point_mode:
                    sheep_idx += 1
                    px = int((x1 + x2) * 0.5)
                    py = int(y1 + (y2 - y1) * 0.42)
                    cv2.circle(out, (px, py), 7, (15, 23, 42), -1, cv2.LINE_AA)
                    cv2.circle(out, (px, py), 5, (34, 211, 238), -1, cv2.LINE_AA)
                    cv2.putText(
                        out,
                        str(sheep_idx),
                        (px + 6, max(16, py - 4)),
                        cv2.FONT_HERSHEY_SIMPLEX,
                        0.42,
                        (255, 255, 255),
                        1,
                        cv2.LINE_AA,
                    )
                else:
                    box_color = (60, 220, 90)
                    cv2.rectangle(out, (x1, y1), (x2, y2), box_color, 2)
                    cv2.putText(
                        out,
                        f"SHEEP #{trk.track_id} {trk.confidence:.2f}",
                        (x1, max(18, y1 - 6)),
                        cv2.FONT_HERSHEY_SIMPLEX,
                        0.48,
                        box_color,
                        2,
                        cv2.LINE_AA,
                    )
        elif self._remote_points:
            for idx, pt in enumerate(self._remote_points, start=1):
                px = max(0, min(w - 1, int(float(pt.get("x", 0.0)) * w)))
                py = max(0, min(h - 1, int(float(pt.get("y", 0.0)) * h)))
                cv2.circle(out, (px, py), 7, (15, 23, 42), -1, cv2.LINE_AA)
                cv2.circle(out, (px, py), 5, (34, 211, 238), -1, cv2.LINE_AA)
                cv2.putText(
                    out,
                    str(idx),
                    (px + 6, max(16, py - 4)),
                    cv2.FONT_HERSHEY_SIMPLEX,
                    0.42,
                    (255, 255, 255),
                    1,
                    cv2.LINE_AA,
                )

        role_tag = normalize_camera_role(cam_cfg.role).upper()
        hud = f"{cam_cfg.id} [{role_tag}] | Sheep: {self.live_sheep} | IN: {self.total_in} OUT: {self.total_out} | Armed: {'ON' if cam_cfg.armed else 'OFF'}"
        cv2.rectangle(out, (0, 0), (w, 30), (20, 20, 20), -1)
        cv2.putText(out, hud, (10, 21), cv2.FONT_HERSHEY_SIMPLEX, 0.52, (255, 255, 255), 1, cv2.LINE_AA)
        return out

    def _run(self) -> None:
        while not self._stop_event.is_set():
            with self._lock:
                cam_cfg = self.cam_cfg
            app_cfg = self.manager.cfg

            if self._source_changed.is_set():
                self._source_changed.clear()
                self._release_capture()

            if not cam_cfg.video_source:
                self.status_text = "no_source"
                time.sleep(0.5)
                continue

            role = normalize_camera_role(cam_cfg.role)
            if role == "off":
                self.status_text = "disabled"
                self._release_capture()
                time.sleep(0.8)
                continue

            if self._cap is None and self._static_image is None:
                self.status_text = "connecting"
                self._cap = self._open_capture(cam_cfg.video_source)
                if self._cap is None and self._static_image is None:
                    self.status_text = "source_error"
                    time.sleep(2.0)
                    continue
                self.status_text = "on_demand_ready" if role == "count" else "running"

            if self._static_image is not None:
                ok, frame = True, self._static_image.copy()
            else:
                ok, frame = self._cap.read()
            if not ok or frame is None:
                if cam_cfg.loop_video and not cam_cfg.video_source.isdigit() and not cam_cfg.video_source.startswith(("rtsp://", "http://", "https://")):
                    self._cap.set(cv2.CAP_PROP_POS_FRAMES, 0)
                    self.tracker.reset()
                    continue
                self._release_capture()
                self.status_text = "reconnecting"
                time.sleep(1.5)
                continue

            now = time.time()
            # Keep compact raw JPEG updated for on-demand Modal counting
            if self._latest_raw_jpeg is None or (now - self._last_ai_time) >= 1.5:
                raw_jpg = self._encode_raw_frame(frame)
                if raw_jpg is not None:
                    with self._lock:
                        self._latest_raw_jpeg = raw_jpg

            self._write_recording_frame_if_active(frame)

            # Dedicated counting cameras skip 24/7 AI inference and count on demand via POST /count
            if role == "count":
                self.status_text = "recording" if self._recording_active else (
                    "on_demand_ready" if self._last_modal_count_at == 0.0 else "counted_on_demand"
                )
                if (now - self._last_ai_time) >= 1.5:
                    self._last_ai_time = now
                    with self._lock:
                        viewers = self._stream_viewers
                    if viewers > 0 or self._latest_jpeg is None:
                        vis = self._draw_overlay(frame, cam_cfg, None)
                        vh, vw = vis.shape[:2]
                        if vw > 960:
                            vis = cv2.resize(vis, (960, int(vh * (960.0 / vw))), interpolation=cv2.INTER_AREA)
                        ok_jpg, buf = cv2.imencode(".jpg", vis, [int(cv2.IMWRITE_JPEG_QUALITY), 74])
                        if ok_jpg:
                            with self._lock:
                                self._latest_jpeg = buf.tobytes()
                                self._latest_jpeg_seq += 1
                time.sleep(0.09 if self._recording_active else (0.25 if self._static_image is None else 0.6))
                continue

            ai_interval = 1.0 / max(0.5, app_cfg.target_ai_fps)
            if (now - self._last_ai_time) < ai_interval:
                if not cam_cfg.video_source.startswith(("rtsp://", "http://", "https://")) and not cam_cfg.video_source.isdigit():
                    time.sleep(0.03)
                continue

            self._last_ai_time = now

            has_motion, ratio = self.motion_gate.check(frame, app_cfg.motion_threshold)
            self.motion_detected = has_motion
            self.motion_ratio = ratio
            run_ai = (not app_cfg.motion_gate_enabled) or has_motion or (self._last_analysis is None)

            if run_ai and self.manager.detector_mgr.is_ready:
                target_classes = (0,) if role == "thief" else ((18,) if role == "gate" else None)
                t0 = time.perf_counter()
                dets = self.manager.detector_mgr.infer(frame, cam_cfg, app_cfg, target_classes=target_classes)
                self.last_inference_ms = (time.perf_counter() - t0) * 1000.0
                self.ai_frames_processed += 1

                # Build ephemeral AppConfig view for tracker using this camera's ROI/gate/armed
                cam_rule_cfg = app_cfg.model_copy(
                    update={
                        "armed": cam_cfg.armed,
                        "roi_polygon": cam_cfg.roi_polygon,
                        "gate_line": cam_cfg.gate_line,
                    }
                )
                res = self.tracker.update(dets, cam_rule_cfg)
                self._last_analysis = res

                changed = (
                    res.live_sheep_smoothed != self.live_sheep
                    or res.new_sheep_in > 0
                    or res.new_sheep_out > 0
                    or (res.intruder_count > 0) != self.intruder_active
                )

                self.live_sheep = res.live_sheep_smoothed
                self.intruder_active = res.intruder_count > 0 and cam_cfg.armed

                if res.new_sheep_in > 0:
                    self.total_in += res.new_sheep_in
                    self.manager.db.set_camera_counter(cam_cfg.id, "sheep_in", self.total_in)
                    self.manager.db.add_event(
                        "sheep_in",
                        f"[{cam_cfg.name}] دخول {res.new_sheep_in} من الغنم (الداخل: {self.total_in})",
                        metadata={"delta": res.new_sheep_in, "total_in": self.total_in},
                        camera_id=cam_cfg.id,
                    )

                if res.new_sheep_out > 0:
                    self.total_out += res.new_sheep_out
                    self.manager.db.set_camera_counter(cam_cfg.id, "sheep_out", self.total_out)
                    self.manager.db.add_event(
                        "sheep_out",
                        f"[{cam_cfg.name}] خروج {res.new_sheep_out} من الغنم (الخارج: {self.total_out})",
                        metadata={"delta": res.new_sheep_out, "total_out": self.total_out},
                        camera_id=cam_cfg.id,
                    )

                if res.intruder_detected:
                    annotated_alert = self._draw_overlay(frame, cam_cfg, res)
                    snap_name = self.manager.notifier.save_snapshot(annotated_alert, prefix=f"thief_{cam_cfg.id}")
                    msg = f"تحذير [{cam_cfg.name}]! تم رصد شخص داخل المنطقة المحمية (العدد: {res.intruder_count})"
                    event_id = self.manager.db.add_event(
                        "thief_alert",
                        msg,
                        snapshot_filename=snap_name,
                        metadata={"intruder_count": res.intruder_count},
                        camera_id=cam_cfg.id,
                    )
                    self.manager.notifier.broadcast_from_thread(
                        {
                            "type": "thief_alert",
                            "data": {
                                "id": event_id,
                                "camera_id": cam_cfg.id,
                                "camera_name": cam_cfg.name,
                                "message": msg,
                                "snapshot_filename": snap_name,
                                "timestamp": now,
                            },
                        }
                    )
                    threading.Thread(
                        target=self.manager.notifier.send_external_alert,
                        args=(app_cfg, f"إنذار سرقة - {cam_cfg.name}", msg, snap_name),
                        daemon=True,
                    ).start()

                if changed or self.manager.notifier.client_count > 0:
                    self.manager.broadcast_status()
            else:
                self.ai_frames_skipped += 1

            with self._lock:
                viewers = self._stream_viewers
            if viewers > 0 or self._latest_jpeg is None:
                vis = self._draw_overlay(frame, cam_cfg, self._last_analysis)
                vh, vw = vis.shape[:2]
                if vw > 960:
                    scale = 960.0 / vw
                    vis = cv2.resize(vis, (960, int(vh * scale)), interpolation=cv2.INTER_AREA)
                ok_jpg, buf = cv2.imencode(".jpg", vis, [int(cv2.IMWRITE_JPEG_QUALITY), 74])
                if ok_jpg:
                    with self._lock:
                        self._latest_jpeg = buf.tobytes()
                        self._latest_jpeg_seq += 1


class MultiCameraManager:
    """Coordinates multiple CameraWorkers sharing one DetectorManager."""

    def __init__(self, cfg: AppConfig, db: Database, notifier: Notifier) -> None:
        self.cfg = cfg
        self.db = db
        self.notifier = notifier
        self.detector_mgr = DetectorManager(cfg)
        self._lock = threading.Lock()
        self.workers: Dict[str, CameraWorker] = {}
        self._gate_jobs: Dict[str, Dict[str, Any]] = {}
        self._active_gate_job_id: Optional[str] = None
        for cam in cfg.cameras:
            self.workers[cam.id] = CameraWorker(cam, self)

    def start(self) -> None:
        with self._lock:
            for w in self.workers.values():
                w.start()

    def stop(self) -> None:
        with self._lock:
            for w in self.workers.values():
                w.stop()

    def get_worker(self, cam_id: Optional[str] = None) -> Optional[CameraWorker]:
        with self._lock:
            if cam_id and cam_id in self.workers:
                return self.workers[cam_id]
            if "cam_1" in self.workers:
                return self.workers["cam_1"]
            return next(iter(self.workers.values()), None)

    def get_counting_worker(self, cam_id: Optional[str] = None) -> Optional[CameraWorker]:
        with self._lock:
            if cam_id and cam_id in self.workers:
                return self.workers[cam_id]
            for preferred_role in ("count", "barn", "both"):
                for w in self.workers.values():
                    if normalize_camera_role(w.cam_cfg.role) == preferred_role:
                        return w
            return next(iter(self.workers.values()), None)

    def count_sheep_locally_from_bytes(
        self, img_bytes: bytes, cam_id: Optional[str] = None, use_sahi: bool = True
    ) -> Dict[str, Any]:
        t0 = time.perf_counter()
        arr = np.frombuffer(img_bytes, dtype=np.uint8)
        frame = cv2.imdecode(arr, cv2.IMREAD_COLOR)
        if frame is None:
            return {"status": "error", "count": 0, "points": [], "boxes": [], "detail": "Invalid image"}
        w = self.get_counting_worker(cam_id)
        base_cfg = w.cam_cfg if w is not None else CameraConfig(id="ad_hoc", role="count", dense_flock_mode=use_sahi)
        cam_cfg = base_cfg.model_copy(update={"dense_flock_mode": bool(use_sahi)})
        dets = self.detector_mgr.infer(frame, cam_cfg, self.cfg, target_classes=(18,))
        h, width = frame.shape[:2]
        points = []
        boxes = []
        for d in dets:
            x1, y1, x2, y2 = d.bbox
            cx = int(round((x1 + x2) * 0.5))
            cy = int(round(y1 + (y2 - y1) * 0.42))
            points.append({"x": round(cx / max(1, width), 4), "y": round(cy / max(1, h), 4), "cx": cx, "cy": cy, "conf": round(d.confidence, 4)})
            boxes.append({"x1": x1, "y1": y1, "x2": x2, "y2": y2, "conf": round(d.confidence, 4)})
        elapsed_ms = round((time.perf_counter() - t0) * 1000.0, 1)
        return {
            "status": "ok",
            "source": "local_fallback",
            "count": len(boxes),
            "class": "sheep",
            "use_sahi": bool(cam_cfg.dense_flock_mode),
            "model": self.cfg.detector_backend,
            "inference_ms": elapsed_ms,
            "width": width,
            "height": h,
            "points": points,
            "boxes": boxes,
        }

    def list_cameras_status(self) -> List[Dict[str, Any]]:
        with self._lock:
            return [w.get_status() for w in self.workers.values()]

    def add_camera(self, cam_cfg: CameraConfig) -> CameraConfig:
        with self._lock:
            if not cam_cfg.id:
                cam_cfg.id = f"cam_{int(time.time() * 1000) % 100000}"
            self.cfg.cameras = [c for c in self.cfg.cameras if c.id != cam_cfg.id] + [cam_cfg]
            save_config(self.cfg)
            if cam_cfg.id in self.workers:
                self.workers[cam_cfg.id].update_camera_config(cam_cfg)
            else:
                w = CameraWorker(cam_cfg, self)
                self.workers[cam_cfg.id] = w
                w.start()
        self.broadcast_status()
        return cam_cfg

    def update_camera(self, cam_id: str, new_cam: CameraConfig, force_reanalyze: bool = False) -> Optional[CameraConfig]:
        with self._lock:
            new_cam.id = cam_id
            found = False
            updated_list = []
            for c in self.cfg.cameras:
                if c.id == cam_id:
                    updated_list.append(new_cam)
                    found = True
                else:
                    updated_list.append(c)
            if not found:
                return None
            self.cfg.cameras = updated_list
            if cam_id == "cam_1":
                self.cfg.video_source = new_cam.video_source
                self.cfg.armed = new_cam.armed
                self.cfg.point_mode = new_cam.point_mode
                self.cfg.dense_flock_mode = new_cam.dense_flock_mode
                self.cfg.roi_y_min = new_cam.roi_y_min
                self.cfg.roi_polygon = new_cam.roi_polygon
                self.cfg.gate_line = new_cam.gate_line
            save_config(self.cfg)
            if cam_id in self.workers:
                self.workers[cam_id].update_camera_config(new_cam, force_reanalyze=force_reanalyze)
        self.broadcast_status()
        return new_cam

    def delete_camera(self, cam_id: str) -> bool:
        with self._lock:
            if len(self.workers) <= 1:
                return False
            w = self.workers.pop(cam_id, None)
            if w is None:
                return False
            w.stop()
            self.cfg.cameras = [c for c in self.cfg.cameras if c.id != cam_id]
            save_config(self.cfg)
        self.broadcast_status()
        return True

    def update_global_config(self, new_cfg: AppConfig) -> None:
        reanalyze = (
            new_cfg.detector_backend != self.cfg.detector_backend
            or new_cfg.conf_threshold != self.cfg.conf_threshold
        )
        with self._lock:
            self.cfg = new_cfg
            self.detector_mgr.update_settings(new_cfg)
            # Sync primary camera if updated through legacy /api/config endpoint
            if new_cfg.cameras:
                target_ids = {c.id for c in new_cfg.cameras}
                for cid in list(self.workers.keys()):
                    if cid not in target_ids:
                        self.workers.pop(cid).stop()
                for c in new_cfg.cameras:
                    if c.id in self.workers:
                        self.workers[c.id].update_camera_config(c, force_reanalyze=reanalyze)
                    else:
                        w = CameraWorker(c, self)
                        self.workers[c.id] = w
                        w.start()
            elif "cam_1" in self.workers:
                c1 = self.workers["cam_1"].cam_cfg.model_copy(
                    update={
                        "video_source": new_cfg.video_source,
                        "loop_video": new_cfg.loop_video,
                        "armed": new_cfg.armed,
                        "point_mode": new_cfg.point_mode,
                        "dense_flock_mode": new_cfg.dense_flock_mode,
                        "roi_y_min": new_cfg.roi_y_min,
                        "roi_polygon": new_cfg.roi_polygon,
                        "gate_line": new_cfg.gate_line,
                    }
                )
                self.cfg.cameras = [c1]
                self.workers["cam_1"].update_camera_config(c1, force_reanalyze=reanalyze)
            save_config(self.cfg)
        self.broadcast_status()

    def get_gate_job(self, job_id: str) -> Optional[Dict[str, Any]]:
        with self._lock:
            j = self._gate_jobs.get(job_id)
            return dict(j) if j is not None else None

    def get_active_gate_job(self) -> Optional[Dict[str, Any]]:
        with self._lock:
            if not self._active_gate_job_id:
                return None
            j = self._gate_jobs.get(self._active_gate_job_id)
            return dict(j) if j is not None else None

    def start_gate_video_job(
        self,
        video_path: Path,
        cam_id: Optional[str] = None,
        delete_after: bool = True,
        gate_line: Optional[GateLine] = None,
        bind_camera: bool = False,
        high_accuracy: bool = True,
    ) -> Dict[str, Any]:
        worker = self.get_worker(cam_id) if (bind_camera or cam_id) else None
        target_cam_id = worker.cam_cfg.id if (worker is not None and bind_camera) else (cam_id or "")
        job_id = f"gate_{int(time.time() * 1000) % 1000000}"
        job: Dict[str, Any] = {
            "job_id": job_id,
            "camera_id": target_cam_id,
            "bind_camera": bool(bind_camera),
            "high_accuracy": bool(high_accuracy),
            "status": "running",
            "progress": 0,
            "frames_done": 0,
            "frames_total": 0,
            "sheep_in": 0,
            "sheep_out": 0,
            "net_entered": 0,
            "elapsed_sec": 0.0,
            "snapshot_filename": None,
            "replay_ready": False,
            "replay_path": None,
            "replay_fps": 12.0,
            "message": "جاري فحص الفيديو إطاراً بإطار بدقة عالية (بدون Modal)...",
            "error": None,
        }
        with self._lock:
            self._gate_jobs[job_id] = job
            self._active_gate_job_id = job_id
        self.broadcast_status()
        threading.Thread(
            target=self._run_gate_video_job,
            args=(job_id, Path(video_path), target_cam_id, delete_after, gate_line, bind_camera, high_accuracy),
            name=f"GateJob-{job_id}",
            daemon=True,
        ).start()
        return dict(job)

    def get_gate_job_replay_path(self, job_id: str) -> Optional[Path]:
        with self._lock:
            j = self._gate_jobs.get(job_id)
            if not j or not j.get("replay_path"):
                return None
            p = Path(str(j["replay_path"]))
            return p if p.exists() else None

    @staticmethod
    def _annotate_gate_replay_frame(
        frame: np.ndarray,
        gate_line: GateLine,
        res: Optional[AnalysisResult],
        sheep_in: int,
        sheep_out: int,
    ) -> np.ndarray:
        vis = frame.copy()
        vh, vw = vis.shape[:2]
        if vw > 640:
            new_w = 640
            new_h = max(2, int(round(vh * (640.0 / vw))) & ~1)
            vis = cv2.resize(vis, (new_w, new_h), interpolation=cv2.INTER_AREA)
        else:
            new_w = vw & ~1
            new_h = vh & ~1
            if (new_w, new_h) != (vw, vh):
                vis = cv2.resize(vis, (new_w, new_h), interpolation=cv2.INTER_AREA)
        rh, rw = vis.shape[:2]

        p1 = (int(gate_line.start.x * rw), int(gate_line.start.y * rh))
        p2 = (int(gate_line.end.x * rw), int(gate_line.end.y * rh))
        cv2.line(vis, p1, p2, (0, 225, 255), 3)
        cv2.circle(vis, p1, 5, (0, 225, 255), -1)
        cv2.circle(vis, p2, 5, (0, 225, 255), -1)
        mx, my = (p1[0] + p2[0]) // 2, (p1[1] + p2[1]) // 2
        dx, dy = p2[0] - p1[0], p2[1] - p1[1]
        nx, ny = (1.0, 0.0) if abs(dy) >= abs(dx) else (0.0, 1.0)
        sign = 1.0 if gate_line.in_direction == "left_to_right" else -1.0
        tip = (int(mx + nx * sign * 26), int(my + ny * sign * 26))
        cv2.arrowedLine(vis, (mx, my), tip, (34, 197, 94), 3, tipLength=0.4)

        if res is not None:
            sx = rw / float(max(1, vw))
            sy = rh / float(max(1, vh))
            is_horizontal = abs(gate_line.end.x - gate_line.start.x) >= abs(gate_line.end.y - gate_line.start.y)
            for trk in res.tracks:
                if trk.label != "sheep":
                    continue
                x1, y1, x2, y2 = trk.bbox
                bx1, by1 = int(round(x1 * sx)), int(round(y1 * sy))
                bx2, by2 = int(round(x2 * sx)), int(round(y2 * sy))
                crossed = trk.has_entered or trk.last_crossed_at > 0.0
                col = (0, 220, 255) if crossed else (60, 225, 95)
                cv2.rectangle(vis, (bx1, by1), (bx2, by2), col, 2)
                ay = trk.gate_y_norm if (is_horizontal and trk.gate_y_norm is not None) else trk.cy_norm
                px = max(0, min(rw - 1, int(round(trk.cx_norm * rw))))
                py = max(0, min(rh - 1, int(round(ay * rh))))
                cv2.circle(vis, (px, py), 6, (15, 23, 42), -1, cv2.LINE_AA)
                cv2.circle(vis, (px, py), 4, col, -1, cv2.LINE_AA)
                cv2.putText(vis, f"#{trk.track_id}", (bx1, max(18, by1 - 5)), cv2.FONT_HERSHEY_SIMPLEX, 0.5, col, 2, cv2.LINE_AA)

        net = max(0, sheep_in - sheep_out)
        cv2.rectangle(vis, (0, 0), (rw, 34), (15, 23, 42), -1)
        hud = f"IN: {sheep_in}  |  NET: {net}" if gate_line.one_way else f"IN: {sheep_in}  OUT: {sheep_out}  NET: {net}"
        cv2.putText(vis, hud, (10, 23), cv2.FONT_HERSHEY_SIMPLEX, 0.62, (255, 255, 255), 2, cv2.LINE_AA)
        return vis

    def _run_gate_video_job(
        self,
        job_id: str,
        video_path: Path,
        cam_id: str,
        delete_after: bool,
        custom_gate_line: Optional[GateLine] = None,
        bind_camera: bool = False,
        high_accuracy: bool = True,
    ) -> None:
        t_start = time.perf_counter()
        try:
            cap = cv2.VideoCapture(str(video_path))
            if not cap.isOpened():
                with self._lock:
                    self._gate_jobs[job_id].update(
                        {"status": "error", "error": "تعذّر قراءة ملف الفيديو", "message": "تعذّر قراءة ملف الفيديو"}
                    )
                self.broadcast_status()
                return

            src_fps = float(cap.get(cv2.CAP_PROP_FPS) or 25.0)
            if src_fps <= 1.0 or src_fps > 120.0:
                src_fps = 25.0
            total_src = int(cap.get(cv2.CAP_PROP_FRAME_COUNT) or 0)

            sample_fps = min(src_fps, 30.0) if high_accuracy else 15.0
            step = max(1, int(round(src_fps / max(1.0, sample_fps))))
            est_samples = max(1, total_src // step) if total_src > 0 else 0
            replay_stride = max(1, int(round(sample_fps / 12.0)))
            replay_fps = min(12.0, sample_fps / replay_stride)
            with self._lock:
                self._gate_jobs[job_id]["replay_fps"] = replay_fps

            worker = self.get_worker(cam_id) if (bind_camera and cam_id) else None
            if custom_gate_line is not None:
                gate_line = custom_gate_line.model_copy(update={"enabled": True})
                cam_cfg = CameraConfig(id=cam_id or "standalone_video", name="فيديو الباب", role="gate", gate_line=gate_line)
            elif worker is not None:
                cam_cfg = worker.cam_cfg
                gate_line = cam_cfg.gate_line.model_copy(update={"enabled": True})
            else:
                gate_line = GateLine(enabled=True, in_direction="right_to_left", one_way=True)
                cam_cfg = CameraConfig(id="standalone_video", name="فيديو الباب", role="gate", gate_line=gate_line)

            rule_cfg = self.cfg.model_copy(
                update={
                    "armed": False,
                    "roi_polygon": [],
                    "gate_line": gate_line,
                }
            )

            tracker = SceneTracker(max_missed=24 if high_accuracy else 18)
            motion_gate = MotionGate()
            sheep_in = 0
            sheep_out = 0
            frame_idx = 0
            samples_done = 0
            last_frame: Optional[np.ndarray] = None
            last_res: Optional[AnalysisResult] = None

            videos_dir = DATA_DIR / "videos"
            videos_dir.mkdir(parents=True, exist_ok=True)
            replay_path = videos_dir / f"gate_replay_{job_id}.mp4"
            replay_writer: Optional[cv2.VideoWriter] = None

            with self._lock:
                self._gate_jobs[job_id]["frames_total"] = est_samples

            while True:
                ok, frame = cap.read()
                if not ok or frame is None:
                    break
                if frame_idx % step != 0:
                    frame_idx += 1
                    continue
                frame_idx += 1
                samples_done += 1
                last_frame = frame

                crossed_now = False
                moved, _ = motion_gate.check(frame, self.cfg.motion_threshold)
                has_active_tracks = len(tracker._tracks) > 0
                if moved or has_active_tracks or samples_done == 1:
                    dets = self.detector_mgr.infer_gate_frame(frame, self.cfg)
                    res = tracker.update(dets, rule_cfg)
                    last_res = res
                    crossed_now = res.new_sheep_in > 0 or res.new_sheep_out > 0
                    sheep_in += res.new_sheep_in
                    sheep_out += res.new_sheep_out

                if (samples_done - 1) % replay_stride == 0 or crossed_now:
                    ann_frame = self._annotate_gate_replay_frame(frame, gate_line, last_res, sheep_in, sheep_out)
                    if replay_writer is None:
                        ah, aw = ann_frame.shape[:2]
                        replay_writer = cv2.VideoWriter(
                            str(replay_path),
                            cv2.VideoWriter_fourcc(*"mp4v"),
                            float(replay_fps),
                            (aw, ah),
                        )
                    if replay_writer is not None and replay_writer.isOpened():
                        replay_writer.write(ann_frame)

                net_entered = max(0, sheep_in - sheep_out)
                prog = min(99, int((samples_done * 100) / max(1, est_samples))) if est_samples > 0 else min(95, samples_done)
                if samples_done % 5 == 0 or samples_done == 1:
                    with self._lock:
                        self._gate_jobs[job_id].update(
                            {
                                "progress": prog,
                                "frames_done": samples_done,
                                "sheep_in": sheep_in,
                                "sheep_out": sheep_out,
                                "net_entered": net_entered,
                                "elapsed_sec": round(time.perf_counter() - t_start, 1),
                                "message": f"جاري الحساب ({prog}%): دخل {sheep_in} • خرج {sheep_out} • الصافي {net_entered}",
                            }
                        )

            cap.release()
            if replay_writer is not None:
                replay_writer.release()

            # Prune old replay files, keep latest 2 to save Render disk
            try:
                old_replays = sorted(videos_dir.glob("gate_replay_*.mp4"), key=lambda p: p.stat().st_mtime, reverse=True)
                for old_p in old_replays[2:]:
                    old_p.unlink(missing_ok=True)
            except Exception:
                pass
            replay_ready = replay_path.exists() and replay_path.stat().st_size > 0
            net_entered = max(0, sheep_in - sheep_out)
            elapsed = round(time.perf_counter() - t_start, 1)
            snap_name: Optional[str] = None

            if worker is not None and bind_camera:
                with worker._lock:
                    worker.total_in = sheep_in
                    worker.total_out = sheep_out
                    worker.live_sheep = net_entered
                    worker.status_text = "counted_gate_video"
                    self.db.set_camera_counter(worker.cam_cfg.id, "sheep_in", sheep_in)
                    self.db.set_camera_counter(worker.cam_cfg.id, "sheep_out", sheep_out)
                if last_frame is not None:
                    vis = worker._draw_overlay(last_frame, cam_cfg.model_copy(update={"gate_line": gate_line}), last_res)
                    vh, vw = vis.shape[:2]
                    if vw > 960:
                        vis = cv2.resize(vis, (960, int(vh * (960.0 / vw))), interpolation=cv2.INTER_AREA)
                    ok_jpg, buf = cv2.imencode(".jpg", vis, [int(cv2.IMWRITE_JPEG_QUALITY), 80])
                    if ok_jpg:
                        with worker._lock:
                            worker._latest_jpeg = buf.tobytes()
                            worker._latest_jpeg_seq += 1
                    snap_name = self.notifier.save_snapshot(vis, prefix=f"gate_{worker.cam_cfg.id}")
            elif last_frame is not None:
                # Standalone MP4 counting: save annotated snapshot only, never alter any camera!
                vis = last_frame.copy()
                vh, vw = vis.shape[:2]
                p1 = (int(gate_line.start.x * vw), int(gate_line.start.y * vh))
                p2 = (int(gate_line.end.x * vw), int(gate_line.end.y * vh))
                cv2.line(vis, p1, p2, (0, 225, 255), 3)
                if vw > 960:
                    vis = cv2.resize(vis, (960, int(vh * (960.0 / vw))), interpolation=cv2.INTER_AREA)
                snap_name = self.notifier.save_snapshot(vis, prefix="gate_vid")

            msg = (
                f"اكتمل عدّ دخول الباب: دخل {net_entered} خروف (دخل {sheep_in} • خرج {sheep_out})"
                if not gate_line.one_way
                else f"اكتمل عدّ فيديو الدخول (اتجاه واحد): دخل {net_entered} خروف"
            )
            self.db.add_event(
                "sheep_in",
                msg,
                snapshot_filename=snap_name,
                metadata={"net_entered": net_entered, "sheep_in": sheep_in, "sheep_out": sheep_out, "elapsed_sec": elapsed, "bind_camera": bind_camera},
                camera_id=cam_id if (bind_camera and cam_id) else "video_file",
            )
            with self._lock:
                self._gate_jobs[job_id].update(
                    {
                        "status": "done",
                        "progress": 100,
                        "frames_done": samples_done,
                        "frames_total": max(samples_done, est_samples),
                        "sheep_in": sheep_in,
                        "sheep_out": sheep_out,
                        "net_entered": net_entered,
                        "elapsed_sec": elapsed,
                        "snapshot_filename": snap_name,
                        "replay_ready": replay_ready,
                        "replay_path": str(replay_path) if replay_ready else None,
                        "message": msg,
                    }
                )
            self.broadcast_status()
        except Exception as exc:
            with self._lock:
                self._gate_jobs[job_id].update(
                    {"status": "error", "error": str(exc), "message": f"خطأ أثناء فحص الفيديو: {exc}"}
                )
            self.broadcast_status()
        finally:
            if delete_after:
                try:
                    Path(video_path).unlink(missing_ok=True)
                except Exception:
                    pass

    def get_summary_status(self) -> Dict[str, Any]:
        cams = self.list_cameras_status()
        primary = cams[0] if cams else {}
        # Gate balance sums across cameras with gate_line enabled; fallback to primary
        total_in = sum(c["sheep_in"] for c in cams)
        total_out = sum(c["sheep_out"] for c in cams)
        total_live = sum(c["live_sheep"] for c in cams)
        any_intruder = any(c["intruder_active"] for c in cams)
        all_armed = any(c["armed"] for c in cams)
        any_recording = any(c.get("recording_active", False) for c in cams)

        summary = dict(primary)
        summary["cameras"] = cams
        summary["camera_count"] = len(cams)
        summary["total_live_sheep"] = total_live
        summary["sheep_in"] = total_in
        summary["sheep_out"] = total_out
        summary["barn_balance"] = max(0, total_in - total_out)
        summary["intruder_active"] = any_intruder
        summary["armed"] = all_armed
        summary["recording_active"] = any_recording
        summary["active_gate_job"] = self.get_active_gate_job()
        return summary

    def broadcast_status(self) -> None:
        self.notifier.broadcast_from_thread({"type": "status", "data": self.get_summary_status()})
