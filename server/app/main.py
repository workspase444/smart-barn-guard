from __future__ import annotations

import asyncio
import base64
import os
import shutil
import threading
import time
from contextlib import asynccontextmanager
from pathlib import Path
from typing import Any, Dict, Optional

import cv2
import httpx
import numpy as np
from fastapi import FastAPI, File, Form, HTTPException, Request, Response, UploadFile, WebSocket, WebSocketDisconnect
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import FileResponse, HTMLResponse, StreamingResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel

from .cameras import CAMERA_PRESETS, CameraBuildRequest, build_camera_url, test_camera_url
from .config import (
    AppConfig,
    BASE_DIR,
    CameraConfig,
    DATA_DIR,
    GateLine,
    MODELS_DIR,
    Point,
    SNAPSHOTS_DIR,
    ensure_dirs,
    load_config,
    resolve_modal_config_url,
)
from .database import Database
from .notifier import Notifier
from .pipeline import MultiCameraManager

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


app = FastAPI(title="Sheep Guard & Counter Multi-Camera Server", version="2.0.0", lifespan=lifespan)

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_methods=["*"],
    allow_headers=["*"],
)


class ArmedUpdate(BaseModel):
    armed: bool


class DeviceRegister(BaseModel):
    token: str
    platform: str = "android"
    device_name: str = ""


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


WEB_DIST_DIR = BASE_DIR.parent / "web" / "dist"
if (WEB_DIST_DIR / "assets").exists():
    app.mount("/assets", StaticFiles(directory=str(WEB_DIST_DIR / "assets")), name="react-assets")


@app.get("/", response_class=HTMLResponse)
def index():
    react_index = WEB_DIST_DIR / "index.html"
    if react_index.exists():
        return HTMLResponse(react_index.read_text(encoding="utf-8"))
    html_path = BASE_DIR / "static" / "index.html"
    if not html_path.exists():
        return HTMLResponse("<h1>Sheep Guard Server Running</h1>")
    return HTMLResponse(html_path.read_text(encoding="utf-8"))


def _resolve_modal_url() -> str:
    return (os.environ.get("MODAL_COUNT_URL") or manager.cfg.modal_count_url or "").strip()


@app.get("/health")
def health_check():
    modal_url = _resolve_modal_url()
    cams = manager.list_cameras_status()
    return {
        "status": "ok",
        "service": "smart-barn-guard",
        "backend": manager.cfg.detector_backend,
        "model_ready": manager.detector_mgr.is_ready,
        "modal_configured": bool(modal_url),
        "config_sync_configured": bool(resolve_modal_config_url(modal_url)),
        "thief_detection": "MotionGate + YOLO11n ONNX (CPU)",
        "cameras_total": len(cams),
        "cameras_thief": sum(1 for c in cams if c.get("role") in ("thief", "gate", "both")),
        "cameras_count": sum(1 for c in cams if c.get("role") in ("count", "barn", "both")),
    }


@app.get("/api/export-config-env")
def export_config_env():
    """Returns compact JSON string suitable for optional Render CAMERAS_CONFIG_JSON env var."""
    cams = [c.model_dump() for c in manager.cfg.cameras]
    import json

    return {"cameras_count": len(cams), "CAMERAS_CONFIG_JSON": json.dumps(cams, ensure_ascii=False)}


@app.get("/api/status")
def get_status():
    summary = manager.get_summary_status()
    summary["modal_configured"] = bool(_resolve_modal_url())
    return summary


@app.get("/api/config")
def get_config():
    return manager.cfg.model_dump()


@app.post("/api/config")
def update_config(new_cfg: AppConfig):
    manager.update_global_config(new_cfg)
    return {"ok": True, "config": manager.cfg.model_dump()}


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
    updates = {}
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
        cu = {}
        if payload.dense_flock_mode is not None:
            cu["dense_flock_mode"] = payload.dense_flock_mode
        if payload.point_mode is not None:
            cu["point_mode"] = payload.point_mode
        if payload.roi_y_min is not None:
            cu["roi_y_min"] = max(0.0, min(0.8, payload.roi_y_min))
        updated_cams.append(c.model_copy(update=cu))

    if payload.dense_flock_mode is not None:
        updates["dense_flock_mode"] = payload.dense_flock_mode
    if payload.point_mode is not None:
        updates["point_mode"] = payload.point_mode
    if payload.roi_y_min is not None:
        updates["roi_y_min"] = max(0.0, min(0.8, payload.roi_y_min))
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
    cam_id = f"cam_{int(time.time() * 1000) % 100000}"
    cam = CameraConfig(
        id=cam_id,
        name=req.name.strip() or f"كاميرا {len(manager.workers) + 1}",
        role=req.role,
        video_source=req.video_source.strip(),
        armed=req.armed,
        point_mode=req.point_mode,
        dense_flock_mode=req.dense_flock_mode,
        roi_y_min=req.roi_y_min,
    )
    created = manager.add_camera(cam)
    return {"ok": True, "camera": created.model_dump()}


@app.put("/api/cameras/{cam_id}")
def update_camera(cam_id: str, new_cam: CameraConfig):
    updated = manager.update_camera(cam_id, new_cam)
    if updated is None:
        raise HTTPException(status_code=404, detail="Camera not found")
    return {"ok": True, "camera": updated.model_dump()}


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
    cu = {}
    if payload.dense_flock_mode is not None:
        cu["dense_flock_mode"] = payload.dense_flock_mode
    if payload.point_mode is not None:
        cu["point_mode"] = payload.point_mode
    if payload.roi_y_min is not None:
        cu["roi_y_min"] = max(0.0, min(0.8, payload.roi_y_min))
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
) -> Dict[str, Any]:
    modal_url = _resolve_modal_url()
    worker = manager.get_counting_worker(cam_id) if apply_to_worker else None

    if modal_url:
        async with httpx.AsyncClient(timeout=120.0) as client:
            try:
                resp = await client.post(
                    modal_url,
                    files={"file": ("frame.jpg", img_bytes, "image/jpeg")},
                    params={"use_sahi": str(use_sahi).lower(), "model_name": model_name},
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
@app.post("/api/count")
async def count_sheep_on_demand(
    request: Request,
    use_sahi: bool = True,
    model_name: str = "rtdetr-l",
    camera_id: Optional[str] = None,
):
    content_type = (request.headers.get("content-type") or "").lower()
    img_bytes = b""
    from_camera = False

    if "multipart/form-data" in content_type or "application/x-www-form-urlencoded" in content_type:
        form = await request.form()
        upload = form.get("file") or form.get("image")
        if upload is not None and hasattr(upload, "read"):
            img_bytes = await upload.read()
        if "use_sahi" in form:
            use_sahi = str(form["use_sahi"]).strip().lower() not in ("0", "false", "no")
        if "model_name" in form and str(form["model_name"]).strip():
            model_name = str(form["model_name"]).strip()
        if "camera_id" in form and str(form["camera_id"]).strip():
            camera_id = str(form["camera_id"]).strip()
    elif content_type.startswith(("image/", "application/octet-stream")):
        img_bytes = await request.body()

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
def upload_and_count_gate_video(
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
    suffix = Path(file.filename or "gate_entry.mp4").suffix or ".mp4"
    dest = videos_dir / f"gate_upload_{int(time.time() * 1000) % 1000000}{suffix}"
    with dest.open("wb") as f:
        shutil.copyfileobj(file.file, f)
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
    url = build_camera_url(req)
    res = test_camera_url(url)
    if res["ok"] and req.apply_immediately:
        if req.create_new:
            cam_id = f"cam_{int(time.time() * 1000) % 100000}"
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
def upload_test_video(file: UploadFile = File(...), camera_id: Optional[str] = None):
    videos_dir = DATA_DIR / "videos"
    videos_dir.mkdir(parents=True, exist_ok=True)
    safe_name = Path(file.filename or "test_video.mp4").name
    dest = videos_dir / safe_name
    with dest.open("wb") as f:
        shutil.copyfileobj(file.file, f)

    w = manager.get_worker(camera_id)
    if w is not None:
        manager.update_camera(w.cam_cfg.id, w.cam_cfg.model_copy(update={"video_source": str(dest), "loop_video": True}))
    return {"ok": True, "video_source": str(dest)}


@app.get("/api/events")
def list_events(limit: int = 50, event_type: Optional[str] = None, camera_id: Optional[str] = None):
    return {"events": db.get_events(limit=limit, event_type=event_type, camera_id=camera_id)}


@app.post("/api/edge/intruder-alert")
def push_edge_intruder_alert(
    file: UploadFile = File(...),
    camera_name: str = Form("هاتف الحراسة"),
    intruder_count: int = Form(1),
):
    raw = file.file.read()
    arr = np.frombuffer(raw, dtype=np.uint8)
    frame = cv2.imdecode(arr, cv2.IMREAD_COLOR)
    if frame is None:
        raise HTTPException(status_code=400, detail="صورة غير صالحة")
    snap_name = manager.notifier.save_snapshot(frame, prefix="edge_thief")
    msg = f"تحذير [{camera_name}]! تم رصد شخص داخل الحظيرة (العدد: {intruder_count})"
    event_id = db.add_event(
        "thief_alert",
        msg,
        snapshot_filename=snap_name,
        metadata={"intruder_count": intruder_count, "source": "edge_phone"},
        camera_id="edge_phone",
    )
    manager.notifier.broadcast_from_thread(
        {
            "type": "thief_alert",
            "data": {
                "id": event_id,
                "camera_id": "edge_phone",
                "camera_name": camera_name,
                "message": msg,
                "snapshot_filename": snap_name,
                "timestamp": time.time(),
            },
        }
    )
    threading.Thread(
        target=manager.notifier.send_external_alert,
        args=(manager.cfg, f"إنذار سرقة - {camera_name}", msg, snap_name),
        daemon=True,
    ).start()
    return {"ok": True, "event_id": event_id, "snapshot_filename": snap_name, "message": msg}


@app.get("/api/snapshots/{filename}")
def get_snapshot(filename: str):
    safe = Path(filename).name
    path = SNAPSHOTS_DIR / safe
    if not path.exists():
        raise HTTPException(status_code=404, detail="Snapshot not found")
    return FileResponse(str(path), media_type="image/jpeg")


@app.post("/api/devices/register")
def register_device(payload: DeviceRegister):
    db.register_device(payload.token, payload.platform, payload.device_name)
    return {"ok": True}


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


@app.get("/api/cameras/{cam_id}/frame.jpg")
def camera_single_frame(cam_id: str):
    worker = manager.get_worker(cam_id)
    if worker is None:
        raise HTTPException(status_code=404, detail="Camera not found")
    jpeg, _ = worker.get_latest_jpeg()
    if jpeg is None:
        raise HTTPException(status_code=404, detail="No frame ready yet")
    return Response(content=jpeg, media_type="image/jpeg")


@app.websocket("/ws/stream/{cam_id}")
async def camera_ws_stream(ws: WebSocket, cam_id: str):
    worker = manager.get_worker(cam_id)
    await ws.accept()
    if worker is None:
        await ws.close(code=1008)
        return
    worker.add_viewer()
    last_seq = -1
    try:
        while True:
            jpeg, seq = worker.get_latest_jpeg()
            if jpeg is not None and seq != last_seq:
                last_seq = seq
                b64 = base64.b64encode(jpeg).decode("ascii")
                await ws.send_text(b64)
            await asyncio.sleep(0.15)
    except WebSocketDisconnect:
        pass
    except Exception:
        pass
    finally:
        worker.remove_viewer()


@app.websocket("/ws")
async def websocket_endpoint(ws: WebSocket):
    await notifier.connect(ws)
    try:
        await ws.send_json({"type": "status", "data": manager.get_summary_status()})
        while True:
            await ws.receive_text()
    except WebSocketDisconnect:
        notifier.disconnect(ws)
    except Exception:
        notifier.disconnect(ws)
