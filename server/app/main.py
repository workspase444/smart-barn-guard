from __future__ import annotations

import asyncio
import hmac
import logging
import os
import time
import uuid
from contextlib import asynccontextmanager
from pathlib import Path
from typing import Any, Dict, Optional

import cv2
import httpx
from fastapi import FastAPI, File, Form, HTTPException, Request, Response, UploadFile, WebSocket, WebSocketDisconnect
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, JSONResponse, StreamingResponse
from pydantic import BaseModel

from .cameras import CAMERA_PRESETS, CameraBuildRequest, build_camera_url, test_camera_url
from .config import (
    AppConfig,
    CameraConfig,
    DATA_DIR,
    GateLine,
    MODELS_DIR,
    Point,
    SNAPSHOTS_DIR,
    ensure_dirs,
    is_safe_external_https_url,
    load_config,
    mask_config_for_response,
    prune_old_files,
    resolve_modal_config_url,
)
from .database import Database
from .notifier import Notifier
from .pipeline import MultiCameraManager

logger = logging.getLogger("smart_barn.api")

MAX_IMAGE_BYTES = 12 * 1024 * 1024  # 12 MB
MAX_VIDEO_BYTES = 80 * 1024 * 1024  # 80 MB

ensure_dirs()
cfg = load_config()
db = Database()
notifier = Notifier()
manager = MultiCameraManager(cfg, db, notifier)


@asynccontextmanager
async def lifespan(app: FastAPI):
    notifier.set_loop(asyncio.get_running_loop())
    manager.start()
    yield
    manager.stop()


app = FastAPI(title="Sheep Guard & Counter Multi-Camera Server", version="2.1.0", lifespan=lifespan)

_cors_origins = [o.strip() for o in os.environ.get("CORS_ORIGINS", "").split(",") if o.strip()]
if _cors_origins:
    app.add_middleware(
        CORSMiddleware,
        allow_origins=_cors_origins,
        allow_methods=["GET", "POST", "PUT", "DELETE"],
        allow_headers=["Authorization", "Content-Type"],
    )


def _api_auth_token() -> str:
    return os.environ.get("API_AUTH_TOKEN", "").strip()


def _is_valid_bearer(supplied_header: str) -> bool:
    expected = _api_auth_token()
    if not expected:
        return True
    raw = (supplied_header or "").strip()
    token = raw[7:].strip() if raw.lower().startswith("bearer ") else ""
    return bool(token) and hmac.compare_digest(token, expected)


@app.middleware("http")
async def auth_middleware(request: Request, call_next):
    if request.url.path in ("/", "/health") or request.method == "OPTIONS":
        return await call_next(request)
    if not _is_valid_bearer(request.headers.get("authorization", "")):
        return JSONResponse(status_code=401, content={"detail": "Unauthorized"})
    return await call_next(request)


async def _save_upload_capped(upload: UploadFile, dest: Path, max_bytes: int) -> None:
    written = 0
    try:
        with dest.open("wb") as out:
            while True:
                chunk = await upload.read(256 * 1024)
                if not chunk:
                    break
                written += len(chunk)
                if written > max_bytes:
                    raise HTTPException(
                        status_code=413,
                        detail=f"حجم الملف يتجاوز الحد المسموح ({max_bytes // (1024 * 1024)} MB)",
                    )
                out.write(chunk)
    except HTTPException:
        dest.unlink(missing_ok=True)
        raise


class ArmedUpdate(BaseModel):
    armed: bool


class ModeUpdate(BaseModel):
    detector_backend: Optional[str] = None
    dense_flock_mode: Optional[bool] = None
    point_mode: Optional[bool] = None
    roi_y_min: Optional[float] = None
    role: Optional[str] = None
    gate_in_direction: Optional[str] = None
    gate_one_way: Optional[bool] = None


class CreateCameraRequest(BaseModel):
    name: str
    role: str = "both"
    video_source: str = ""
    armed: bool = True
    point_mode: bool = True
    dense_flock_mode: bool = False
    roi_y_min: float = 0.0


@app.get("/")
def index():
    return {"service": "smart-barn-guard", "status": "ok", "version": "2.1.0"}


def _resolve_modal_url() -> str:
    return (os.environ.get("MODAL_COUNT_URL") or manager.cfg.modal_count_url or "").strip()


@app.get("/health")
def health_check():
    ready = manager.detector_mgr.is_ready
    modal_url = _resolve_modal_url()
    return {
        "status": "ok" if ready else "degraded",
        "service": "smart-barn-guard",
        "backend": manager.cfg.detector_backend,
        "model_ready": ready,
        "modal_configured": bool(modal_url),
        "config_sync_configured": bool(resolve_modal_config_url(modal_url)),
        "auth_required": bool(_api_auth_token()),
    }


@app.get("/api/status")
def get_status():
    summary = manager.get_summary_status()
    summary["modal_configured"] = bool(_resolve_modal_url())
    return summary


@app.get("/api/config")
def get_config():
    return mask_config_for_response(manager.cfg)


@app.post("/api/config")
def update_config(new_cfg: AppConfig):
    for field_name, url_val in (
        ("ntfy_topic_url", new_cfg.ntfy_topic_url),
        ("webhook_url", new_cfg.webhook_url),
        ("modal_count_url", new_cfg.modal_count_url),
    ):
        if url_val and not is_safe_external_https_url(url_val):
            raise HTTPException(status_code=400, detail=f"رابط غير صالح أو غير آمن في {field_name} (يجب أن يكون HTTPS عاماً)")

    # Keep model_path pinned inside MODELS_DIR
    try:
        resolved_model = Path(new_cfg.model_path).resolve()
        models_root = MODELS_DIR.resolve()
        if not str(resolved_model).startswith(str(models_root)):
            new_cfg = new_cfg.model_copy(update={"model_path": manager.cfg.model_path})
    except Exception:
        new_cfg = new_cfg.model_copy(update={"model_path": manager.cfg.model_path})

    manager.update_global_config(new_cfg)
    return {"ok": True, "config": mask_config_for_response(manager.cfg)}


@app.post("/api/armed")
def set_all_armed(payload: ArmedUpdate):
    updated_cams = [c.model_copy(update={"armed": payload.armed}) for c in manager.cfg.cameras]
    new_cfg = manager.cfg.model_copy(update={"armed": payload.armed, "cameras": updated_cams})
    manager.update_global_config(new_cfg)
    db.add_event(
        "system",
        "تم تفعيل وضع الحراسة لجميع الكاميرات" if payload.armed else "تم إيقاف وضع الحراسة",
    )
    return {"ok": True, "armed": payload.armed}


@app.post("/api/reset-counts")
def reset_all_counts():
    for w in list(manager.workers.values()):
        w.reset_counts()
    return {"ok": True}


@app.post("/api/mode")
def update_global_mode(payload: ModeUpdate):
    updates: Dict[str, Any] = {}
    if payload.detector_backend is not None:
        updates["detector_backend"] = payload.detector_backend
        if payload.detector_backend == "gpu_rtdetr":
            updates["model_path"] = str(MODELS_DIR / "rtdetr-l.pt")
            updates["input_size"] = 960
        elif payload.detector_backend == "gpu_yolo11m":
            updates["model_path"] = str(MODELS_DIR / "yolo11m.pt")
            updates["input_size"] = 960
        elif payload.detector_backend == "onnx_cpu":
            updates["model_path"] = str(MODELS_DIR / "yolo11n_640.onnx")
            updates["input_size"] = 640

    updated_cams = []
    for c in manager.cfg.cameras:
        cu: Dict[str, Any] = {}
        if payload.dense_flock_mode is not None:
            cu["dense_flock_mode"] = payload.dense_flock_mode
        if payload.point_mode is not None:
            cu["point_mode"] = payload.point_mode
        if payload.roi_y_min is not None:
            cu["roi_y_min"] = max(0.0, min(0.85, payload.roi_y_min))
        updated_cams.append(c.model_copy(update=cu))

    if payload.dense_flock_mode is not None:
        updates["dense_flock_mode"] = payload.dense_flock_mode
    if payload.point_mode is not None:
        updates["point_mode"] = payload.point_mode
    if payload.roi_y_min is not None:
        updates["roi_y_min"] = max(0.0, min(0.85, payload.roi_y_min))
    updates["cameras"] = updated_cams

    new_cfg = manager.cfg.model_copy(update=updates)
    manager.update_global_config(new_cfg)
    return {"ok": True, "status": manager.get_summary_status()}


# --- Multi-Camera Endpoints ---

@app.get("/api/cameras")
def list_cameras():
    return {"cameras": manager.list_cameras_status()}


@app.post("/api/cameras")
def create_camera(req: CreateCameraRequest):
    src = req.video_source.strip()
    if src and not src.lower().startswith(("rtsp://", "rtsps://", "http://", "https://")) and not src.isdigit():
        # Allow files inside DATA_DIR only (never arbitrary system file paths)
        try:
            resolved = Path(src).resolve()
            if not str(resolved).startswith(str(DATA_DIR.resolve())):
                raise HTTPException(status_code=400, detail="مصدر الفيديو غير مسموح به")
        except HTTPException:
            raise
        except Exception:
            raise HTTPException(status_code=400, detail="مصدر الفيديو غير صالح")

    cam_id = f"cam_{uuid.uuid4().hex[:8]}"
    cam = CameraConfig(
        id=cam_id,
        name=req.name.strip() or f"كاميرا {len(manager.workers) + 1}",
        role=req.role,
        video_source=src,
        armed=req.armed,
        point_mode=req.point_mode,
        dense_flock_mode=req.dense_flock_mode,
        roi_y_min=max(0.0, min(0.85, req.roi_y_min)),
    )
    created = manager.add_camera(cam)
    out = created.model_dump()
    from .config import mask_url_credentials
    out["video_source"] = mask_url_credentials(out.get("video_source", ""))
    return {"ok": True, "camera": out}


@app.put("/api/cameras/{cam_id}")
def update_camera(cam_id: str, new_cam: CameraConfig):
    updated = manager.update_camera(cam_id, new_cam)
    if updated is None:
        raise HTTPException(status_code=404, detail="Camera not found")
    out = updated.model_dump()
    from .config import mask_url_credentials
    out["video_source"] = mask_url_credentials(out.get("video_source", ""))
    return {"ok": True, "camera": out}


@app.delete("/api/cameras/{cam_id}")
def remove_camera(cam_id: str):
    if not manager.delete_camera(cam_id):
        raise HTTPException(status_code=400, detail="Cannot delete last remaining or missing camera")
    return {"ok": True}


@app.post("/api/cameras/{cam_id}/armed")
def set_camera_armed(cam_id: str, payload: ArmedUpdate):
    w = manager.get_worker(cam_id)
    if w is None:
        raise HTTPException(status_code=404, detail="Camera not found")
    updated = w.cam_cfg.model_copy(update={"armed": payload.armed})
    manager.update_camera(cam_id, updated)
    db.add_event(
        "system",
        f"[{updated.name}] تم تفعيل الحراسة" if payload.armed else f"[{updated.name}] تم إيقاف الحراسة",
        camera_id=cam_id,
    )
    return {"ok": True, "armed": payload.armed}


@app.post("/api/cameras/{cam_id}/mode")
def set_camera_mode(cam_id: str, payload: ModeUpdate):
    w = manager.get_worker(cam_id)
    if w is None:
        raise HTTPException(status_code=404, detail="Camera not found")
    if payload.detector_backend is not None:
        update_global_mode(ModeUpdate(detector_backend=payload.detector_backend))
    cu: Dict[str, Any] = {}
    if payload.dense_flock_mode is not None:
        cu["dense_flock_mode"] = payload.dense_flock_mode
    if payload.point_mode is not None:
        cu["point_mode"] = payload.point_mode
    if payload.roi_y_min is not None:
        cu["roi_y_min"] = max(0.0, min(0.85, payload.roi_y_min))
    if payload.role is not None:
        cu["role"] = payload.role
    if payload.gate_in_direction in ("left_to_right", "right_to_left") or payload.gate_one_way is not None:
        gl = cu.get("gate_line", w.cam_cfg.gate_line)
        gl_updates: Dict[str, Any] = {"enabled": True}
        if payload.gate_in_direction in ("left_to_right", "right_to_left"):
            gl_updates["in_direction"] = payload.gate_in_direction
        if payload.gate_one_way is not None:
            gl_updates["one_way"] = bool(payload.gate_one_way)
        cu["gate_line"] = gl.model_copy(update=gl_updates)
    if cu:
        manager.update_camera(cam_id, w.cam_cfg.model_copy(update=cu))
    return {"ok": True, "camera": w.get_status()}


async def _run_on_demand_count(
    img_bytes: bytes,
    use_sahi: bool,
    model_name: str,
    cam_id: Optional[str],
    apply_to_worker: bool,
    roi_y_min: float = 0.0,
    conf: Optional[float] = None,
) -> Dict[str, Any]:
    modal_url = _resolve_modal_url()
    worker = manager.get_counting_worker(cam_id) if apply_to_worker else None
    eff_roi = max(0.0, min(0.85, roi_y_min if roi_y_min > 0.0 else (worker.cam_cfg.roi_y_min if worker else manager.cfg.roi_y_min)))
    eff_conf = max(0.10, min(0.90, float(conf if conf is not None else manager.cfg.conf_threshold)))

    if modal_url:
        modal_tok = os.environ.get("MODAL_AUTH_TOKEN", "").strip()
        headers = {"Authorization": f"Bearer {modal_tok}"} if modal_tok else {}
        async with httpx.AsyncClient(timeout=120.0) as client:
            try:
                resp = await client.post(
                    modal_url,
                    files={"file": ("frame.jpg", img_bytes, "image/jpeg")},
                    params={
                        "use_sahi": str(use_sahi).lower(),
                        "model_name": model_name,
                        "roi_y_min": f"{eff_roi:.3f}",
                        "conf": f"{eff_conf:.2f}",
                    },
                    headers=headers,
                )
            except httpx.RequestError as exc:
                raise HTTPException(status_code=502, detail=f"تعذر الاتصال بخدمة Modal: {exc}") from exc
        if resp.status_code >= 400:
            raise HTTPException(status_code=502, detail=f"خطأ من خدمة Modal ({resp.status_code}): {resp.text[:300]}")
        result = resp.json()
        result.setdefault("source", "modal_gpu")
    else:
        result = await asyncio.to_thread(manager.count_sheep_locally_from_bytes, img_bytes, cam_id, use_sahi)

    if worker is not None:
        worker.apply_remote_count_result(img_bytes, result)
        result["camera_id"] = worker.cam_cfg.id
        result["camera_name"] = worker.cam_cfg.name
    return result


@app.post("/count")
async def count_sheep_on_demand(
    request: Request,
    use_sahi: bool = True,
    model_name: str = "rtdetr-l",
    camera_id: Optional[str] = None,
    roi_y_min: float = 0.0,
    conf: Optional[float] = None,
):
    content_type = (request.headers.get("content-type") or "").lower()
    img_bytes = b""
    from_camera = False

    if "multipart/form-data" in content_type or "application/x-www-form-urlencoded" in content_type:
        form = await request.form()
        upload = form.get("file") or form.get("image")
        if upload is not None and hasattr(upload, "read"):
            img_bytes = await upload.read(MAX_IMAGE_BYTES + 1)
        if "use_sahi" in form:
            use_sahi = str(form["use_sahi"]).strip().lower() not in ("0", "false", "no")
        if "model_name" in form and str(form["model_name"]).strip():
            model_name = str(form["model_name"]).strip()
        if "camera_id" in form and str(form["camera_id"]).strip():
            camera_id = str(form["camera_id"]).strip()
        if "roi_y_min" in form:
            try:
                roi_y_min = float(form["roi_y_min"])
            except ValueError:
                pass
        if "conf" in form:
            try:
                conf = float(form["conf"])
            except ValueError:
                pass
    elif content_type.startswith(("image/", "application/octet-stream")):
        img_bytes = await request.body()

    if len(img_bytes) > MAX_IMAGE_BYTES:
        raise HTTPException(status_code=413, detail="حجم الصورة يتجاوز الحد الأقصى (12 MB)")

    if not img_bytes:
        worker = manager.get_counting_worker(camera_id)
        if worker is None:
            raise HTTPException(status_code=400, detail="لا توجد صورة مرفوعة ولا كاميرا متاحة للعدّ")
        raw = await asyncio.to_thread(worker.grab_raw_jpeg)
        if not raw:
            raise HTTPException(status_code=400, detail=f"تعذّر التقاط إطار من الكاميرا {worker.cam_cfg.name}")
        img_bytes = raw
        camera_id = worker.cam_cfg.id
        from_camera = True

    return await _run_on_demand_count(
        img_bytes=img_bytes,
        use_sahi=use_sahi,
        model_name=model_name,
        cam_id=camera_id,
        apply_to_worker=from_camera or bool(camera_id),
        roi_y_min=roi_y_min,
        conf=conf,
    )


@app.post("/api/cameras/{cam_id}/count")
async def count_camera_on_demand(
    cam_id: str,
    use_sahi: bool = True,
    model_name: str = "rtdetr-l",
):
    worker = manager.get_worker(cam_id)
    if worker is None:
        raise HTTPException(status_code=404, detail="Camera not found")
    img_bytes = await asyncio.to_thread(worker.grab_raw_jpeg)
    if not img_bytes:
        raise HTTPException(status_code=400, detail="لا يوجد إطار جاهز من هذه الكاميرا بعد")
    return await _run_on_demand_count(
        img_bytes=img_bytes,
        use_sahi=use_sahi,
        model_name=model_name,
        cam_id=cam_id,
        apply_to_worker=True,
        roi_y_min=worker.cam_cfg.roi_y_min,
    )


@app.post("/api/cameras/{cam_id}/reset-counts")
def reset_camera_counts(cam_id: str):
    w = manager.get_worker(cam_id)
    if w is None:
        raise HTTPException(status_code=404, detail="Camera not found")
    w.reset_counts()
    return {"ok": True}


@app.post("/api/cameras/{cam_id}/record/start")
def start_camera_recording(cam_id: str):
    w = manager.get_worker(cam_id)
    if w is None:
        raise HTTPException(status_code=404, detail="Camera not found")
    res = w.start_recording()
    if not res.get("ok"):
        raise HTTPException(status_code=400, detail=res.get("error", "تعذر بدء التسجيل"))
    return res


@app.post("/api/cameras/{cam_id}/record/stop")
def stop_camera_recording(cam_id: str):
    w = manager.get_worker(cam_id)
    if w is None:
        raise HTTPException(status_code=404, detail="Camera not found")
    rec_path = w.stop_recording()
    if rec_path is None:
        raise HTTPException(status_code=400, detail="لم يتم التقاط إطارات كافية أثناء التسجيل")
    job = manager.start_gate_video_job(rec_path, cam_id=w.cam_cfg.id, delete_after=True, bind_camera=True)
    return {"ok": True, **job}


@app.post("/api/gate/count-video")
async def upload_and_count_gate_video(
    file: UploadFile = File(...),
    camera_id: Optional[str] = Form(None),
    gate_start_x: float = Form(0.10),
    gate_start_y: float = Form(0.62),
    gate_end_x: float = Form(0.95),
    gate_end_y: float = Form(0.62),
    gate_in_direction: str = Form("right_to_left"),
    one_way: bool = Form(True),
    high_accuracy: bool = Form(True),
):
    videos_dir = DATA_DIR / "videos"
    videos_dir.mkdir(parents=True, exist_ok=True)
    raw_ext = Path(file.filename or "gate_entry.mp4").suffix.lower()
    suffix = raw_ext if raw_ext in (".mp4", ".mov", ".mkv", ".avi", ".webm") else ".mp4"
    dest = videos_dir / f"gate_upload_{int(time.time() * 1000)}_{uuid.uuid4().hex[:6]}{suffix}"
    await _save_upload_capped(file, dest, MAX_VIDEO_BYTES)
    in_dir = gate_in_direction if gate_in_direction in ("left_to_right", "right_to_left") else "right_to_left"
    custom_line = GateLine(
        enabled=True,
        start=Point(x=max(0.0, min(1.0, gate_start_x)), y=max(0.0, min(1.0, gate_start_y))),
        end=Point(x=max(0.0, min(1.0, gate_end_x)), y=max(0.0, min(1.0, gate_end_y))),
        in_direction=in_dir,
        one_way=bool(one_way),
    )
    job = manager.start_gate_video_job(
        dest,
        cam_id=camera_id if camera_id else None,
        delete_after=True,
        gate_line=custom_line,
        bind_camera=False,
        high_accuracy=bool(high_accuracy),
    )
    return {"ok": True, **job}


@app.get("/api/gate/jobs/{job_id}")
def get_gate_job_status(job_id: str):
    job = manager.get_gate_job(job_id)
    if job is None:
        raise HTTPException(status_code=404, detail="Gate job not found")
    return {"ok": True, **job}


@app.get("/api/gate/jobs/{job_id}/video")
def get_gate_job_video(job_id: str):
    replay_path = manager.get_gate_job_replay_path(job_id)
    if replay_path is None:
        raise HTTPException(status_code=404, detail="Replay video not ready")
    return FileResponse(str(replay_path), media_type="video/mp4", filename=replay_path.name)


@app.get("/api/gate/jobs/{job_id}/replay")
def stream_gate_job_replay(job_id: str, speed: float = 1.0, loop: bool = True):
    replay_path = manager.get_gate_job_replay_path(job_id)
    if replay_path is None:
        raise HTTPException(status_code=404, detail="Replay video not ready")
    job = manager.get_gate_job(job_id) or {}
    base_fps = float(job.get("replay_fps") or 10.0)
    play_fps = max(2.0, min(24.0, base_fps * max(0.25, min(2.0, speed))))
    interval = 1.0 / play_fps

    async def generate():
        cap = cv2.VideoCapture(str(replay_path))
        if not cap.isOpened():
            return
        try:
            while True:
                ok, frame = cap.read()
                if not ok or frame is None:
                    if not loop:
                        break
                    cap.set(cv2.CAP_PROP_POS_FRAMES, 0)
                    await asyncio.sleep(0.35)
                    continue
                ok_jpg, buf = cv2.imencode(".jpg", frame, [int(cv2.IMWRITE_JPEG_QUALITY), 76])
                if ok_jpg:
                    yield (
                        b"--frame\r\n"
                        b"Content-Type: image/jpeg\r\n\r\n" + buf.tobytes() + b"\r\n"
                    )
                await asyncio.sleep(interval)
        finally:
            cap.release()

    return StreamingResponse(generate(), media_type="multipart/x-mixed-replace; boundary=frame")


@app.get("/api/cameras/presets")
def get_camera_presets():
    return {"presets": CAMERA_PRESETS}


@app.post("/api/cameras/build-and-test")
def build_and_test_camera(req: CameraBuildRequest):
    try:
        url = build_camera_url(req)
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc
    res = test_camera_url(url)
    if res["ok"] and req.apply_immediately:
        if req.create_new:
            cam_id = f"cam_{uuid.uuid4().hex[:8]}"
            new_cam = CameraConfig(
                id=cam_id,
                name=req.camera_name.strip() or f"كاميرا {len(manager.workers) + 1}",
                role=req.role,
                video_source=url,
            )
            manager.add_camera(new_cam)
            res["camera_id"] = cam_id
        else:
            w = manager.get_worker(req.camera_id or None)
            if w is not None:
                updated = w.cam_cfg.model_copy(
                    update={
                        "video_source": url,
                        "name": req.camera_name.strip() or w.cam_cfg.name,
                        "role": req.role or w.cam_cfg.role,
                    }
                )
                manager.update_camera(w.cam_cfg.id, updated)
                res["camera_id"] = w.cam_cfg.id
    return res


@app.post("/api/upload-video")
async def upload_test_video(file: UploadFile = File(...), camera_id: Optional[str] = None):
    videos_dir = DATA_DIR / "videos"
    videos_dir.mkdir(parents=True, exist_ok=True)
    raw_ext = Path(file.filename or "test_video.mp4").suffix.lower()
    suffix = raw_ext if raw_ext in (".mp4", ".mov", ".mkv", ".avi", ".webm") else ".mp4"
    dest = videos_dir / f"cam_upload_{int(time.time() * 1000)}_{uuid.uuid4().hex[:6]}{suffix}"
    await _save_upload_capped(file, dest, MAX_VIDEO_BYTES)
    prune_old_files(videos_dir, "cam_upload_*", keep=3)

    w = manager.get_worker(camera_id)
    if w is not None:
        manager.update_camera(w.cam_cfg.id, w.cam_cfg.model_copy(update={"video_source": str(dest), "loop_video": True}))
    return {"ok": True, "video_source": str(dest)}


@app.get("/api/events")
def list_events(limit: int = 50, event_type: Optional[str] = None, camera_id: Optional[str] = None):
    return {"events": db.get_events(limit=limit, event_type=event_type, camera_id=camera_id)}


@app.get("/api/snapshots/{filename}")
def get_snapshot(filename: str):
    safe = Path(filename).name
    path = SNAPSHOTS_DIR / safe
    if not path.exists():
        raise HTTPException(status_code=404, detail="Snapshot not found")
    return FileResponse(str(path), media_type="image/jpeg")


def _stream_mjpeg_for_worker(cam_id: Optional[str] = None):
    worker = manager.get_worker(cam_id)
    if worker is None:
        raise HTTPException(status_code=404, detail="Camera not found")

    async def generate():
        worker.add_viewer()
        last_seq = -1
        try:
            while True:
                jpeg, seq = worker.get_latest_jpeg()
                if jpeg is not None and seq != last_seq:
                    last_seq = seq
                    yield (
                        b"--frame\r\n"
                        b"Content-Type: image/jpeg\r\n\r\n" + jpeg + b"\r\n"
                    )
                await asyncio.sleep(0.12)
        finally:
            worker.remove_viewer()

    return StreamingResponse(generate(), media_type="multipart/x-mixed-replace; boundary=frame")


@app.get("/api/stream")
def video_stream():
    return _stream_mjpeg_for_worker(None)


@app.get("/api/cameras/{cam_id}/stream")
def camera_video_stream(cam_id: str):
    return _stream_mjpeg_for_worker(cam_id)


@app.websocket("/ws")
async def websocket_endpoint(ws: WebSocket):
    tok = ws.query_params.get("token", "").strip()
    hdr = ws.headers.get("authorization", "")
    expected = _api_auth_token()
    if expected and not ((tok and hmac.compare_digest(tok, expected)) or _is_valid_bearer(hdr)):
        await ws.close(code=1008)
        return

    await notifier.connect(ws)
    try:
        await ws.send_json({"type": "status", "data": manager.get_summary_status()})
        while True:
            await ws.receive_text()
    except WebSocketDisconnect:
        notifier.disconnect(ws)
    except Exception:
        notifier.disconnect(ws)
