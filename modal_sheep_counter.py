from __future__ import annotations

import os
import time
from pathlib import Path
from typing import Any, Dict, List

import modal

try:
    from fastapi import HTTPException, Request
except ImportError:  # pragma: no cover - local CLI deploy without fastapi installed
    HTTPException = Exception  # type: ignore[misc,assignment]
    Request = Any  # type: ignore[misc,assignment]

APP_NAME = "smart-barn-sheep-counter"
MODELS_DIR = "/opt/models"
SHEEP_CLASS_ID = 18  # COCO class_id for 'sheep'

config_volume = modal.Volume.from_name("smart-barn-config", create_if_missing=True)
config_image = modal.Image.debian_slim(python_version="3.11").pip_install("fastapi[standard]>=0.115.0")

image = (
    modal.Image.debian_slim(python_version="3.11")
    .apt_install("libglib2.0-0", "libgl1")
    .pip_install(
        "fastapi[standard]>=0.115.0",
        "python-multipart>=0.0.12",
        "ultralytics>=8.3.50",
        "sahi>=0.11.20",
        "opencv-python-headless>=4.10.0",
        "numpy>=1.26.0,<2.3.0",
        "pillow>=10.4.0",
    )
    .run_commands(
        f"mkdir -p {MODELS_DIR}",
        f"python3 -c \"from ultralytics import RTDETR, YOLO; "
        f"RTDETR('{MODELS_DIR}/rtdetr-l.pt'); YOLO('{MODELS_DIR}/yolo11m.pt')\"",
    )
)

app = modal.App(APP_NAME)


def _enhance_night_bgr(image_bgr):
    """Applies fast CLAHE brightness/contrast boost on dark night barn imagery."""
    import cv2

    mean_luma = float(image_bgr[::8, ::8].mean())
    if mean_luma >= 95.0:
        return image_bgr
    lab = cv2.cvtColor(image_bgr, cv2.COLOR_BGR2LAB)
    l_ch, a_ch, b_ch = cv2.split(lab)
    clahe = cv2.createCLAHE(clipLimit=2.5, tileGridSize=(8, 8))
    l_enh = clahe.apply(l_ch)
    return cv2.cvtColor(cv2.merge((l_enh, a_ch, b_ch)), cv2.COLOR_LAB2BGR)


def _is_sheep(category_id: int | None, category_name: str | None) -> bool:
    if category_id is not None and int(category_id) == SHEEP_CLASS_ID:
        return True
    if category_name and category_name.strip().lower() == "sheep":
        return True
    return False


def _filter_nested_boxes(boxes: List[Dict[str, Any]], containment_thr: float = 0.68) -> List[Dict[str, Any]]:
    """Removes duplicate boxes heavily contained inside higher-confidence boxes."""
    ordered = sorted(boxes, key=lambda b: b["conf"], reverse=True)
    kept: List[Dict[str, Any]] = []
    for cand in ordered:
        x1, y1, x2, y2 = cand["x1"], cand["y1"], cand["x2"], cand["y2"]
        area_c = max(1, (x2 - x1) * (y2 - y1))
        dup = False
        for prev in kept:
            px1, py1, px2, py2 = prev["x1"], prev["y1"], prev["x2"], prev["y2"]
            ix1, iy1 = max(x1, px1), max(y1, py1)
            ix2, iy2 = min(x2, px2), min(y2, py2)
            if ix2 > ix1 and iy2 > iy1:
                inter = (ix2 - ix1) * (iy2 - iy1)
                area_p = max(1, (px2 - px1) * (py2 - py1))
                if inter / float(min(area_c, area_p)) >= containment_thr:
                    dup = True
                    break
        if not dup:
            kept.append(cand)
    return kept


@app.cls(
    image=image,
    gpu=os.environ.get("MODAL_GPU") or None,
    cpu=4.0,
    memory=8192,
    scaledown_window=60,
    timeout=180,
)
class SheepCounterService:
    @modal.enter()
    def load_models(self) -> None:
        import torch
        from sahi import AutoDetectionModel
        from sahi.models.ultralytics import UltralyticsDetectionModel
        from ultralytics import RTDETR, YOLO

        self.device_str = "cuda:0" if torch.cuda.is_available() else "cpu"
        self.use_cuda = torch.cuda.is_available()
        self.yolo_path = f"{MODELS_DIR}/yolo11m.pt"
        self.rtdetr_path = f"{MODELS_DIR}/rtdetr-l.pt"

        # Preload Ultralytics models cleanly on CUDA T4 (if enabled) or 4-vCPU container
        self.yolo_native = YOLO(self.yolo_path)
        self.rtdetr_native = RTDETR(self.rtdetr_path)

        self.sahi_yolo = AutoDetectionModel.from_pretrained(
            model_type="ultralytics",
            model_path=self.yolo_path,
            confidence_threshold=0.28,
            device=self.device_str,
        )
        # Try SAHI wrapper with preloaded RT-DETR; fall back to SAHI YOLO11m if wrapper differs
        try:
            self.sahi_rtdetr = UltralyticsDetectionModel(
                model=self.rtdetr_native,
                confidence_threshold=0.28,
                device=self.device_str,
            )
        except Exception:
            self.sahi_rtdetr = None

    def _predict_native_region(
        self,
        native_model,
        crop_bgr,
        imgsz: int,
        conf: float,
        ox: int,
        oy: int,
        full_w: int,
        full_h: int,
    ) -> List[Dict[str, Any]]:
        results = native_model.predict(
            source=crop_bgr,
            conf=conf,
            iou=0.55,
            imgsz=imgsz,
            classes=[SHEEP_CLASS_ID],
            device=0 if self.use_cuda else "cpu",
            half=self.use_cuda,
            verbose=False,
        )
        out: List[Dict[str, Any]] = []
        if results and results[0].boxes is not None:
            for b in results[0].boxes:
                cid = int(b.cls.item())
                if cid != SHEEP_CLASS_ID:
                    continue
                score = float(b.conf.item())
                if score < conf:
                    continue
                x1, y1, x2, y2 = [int(round(v)) for v in b.xyxy[0].tolist()]
                nx1 = max(0, min(full_w - 1, x1 + ox))
                ny1 = max(0, min(full_h - 1, y1 + oy))
                nx2 = max(0, min(full_w - 1, x2 + ox))
                ny2 = max(0, min(full_h - 1, y2 + oy))
                if nx2 > nx1 and ny2 > ny1:
                    out.append({"x1": nx1, "y1": ny1, "x2": nx2, "y2": ny2, "conf": round(score, 4)})
        return out

    def _run_inference(
        self,
        img_bgr,
        use_sahi: bool,
        model_name: str,
        conf: float,
        slice_size: int,
        overlap: float,
    ) -> Dict[str, Any]:
        import cv2
        import numpy as np

        t0 = time.perf_counter()
        proc_bgr = _enhance_night_bgr(img_bgr)
        h, w = proc_bgr.shape[:2]

        used_model = model_name
        native = self.rtdetr_native if model_name == "rtdetr-l" else self.yolo_native
        candidates: List[Dict[str, Any]] = []

        # Full-frame high-res pass
        candidates.extend(self._predict_native_region(native, proc_bgr, 960, conf, 0, 0, w, h))

        # 4x2 overlapping SAHI tile pass (identical to local HighAccuracyGpuDetector)
        if use_sahi:
            cols, rows = 4, 2
            tile_w = min(w, max(64, int(w / cols * 1.25)))
            tile_h = min(h, max(64, int(h / rows * 1.25)))
            x_steps = [int(i * (w - tile_w) / (cols - 1)) for i in range(cols)]
            y_steps = [int(j * (h - tile_h) / (rows - 1)) for j in range(rows)]
            for yt in y_steps:
                for xt in x_steps:
                    tile = proc_bgr[yt : min(h, yt + tile_h), xt : min(w, xt + tile_w)]
                    candidates.extend(
                        self._predict_native_region(native, tile, 640, conf, xt, yt, w, h)
                    )

        # Class-aware NMS + containment filter
        boxes: List[Dict[str, Any]] = []
        if candidates:
            nms_boxes = [[c["x1"], c["y1"], c["x2"] - c["x1"], c["y2"] - c["y1"]] for c in candidates]
            scores = [c["conf"] for c in candidates]
            keep = cv2.dnn.NMSBoxes(nms_boxes, scores, conf, 0.55)
            for raw_idx in keep:
                idx = int(np.asarray(raw_idx).item())
                boxes.append(candidates[idx])
        boxes = _filter_nested_boxes(boxes, containment_thr=0.65)
        points = []
        for b in boxes:
            cx = int(round((b["x1"] + b["x2"]) * 0.5))
            cy = int(round(b["y1"] + (b["y2"] - b["y1"]) * 0.42))
            points.append(
                {
                    "x": round(cx / max(1, w), 4),
                    "y": round(cy / max(1, h), 4),
                    "cx": cx,
                    "cy": cy,
                    "conf": b["conf"],
                }
            )

        elapsed_ms = round((time.perf_counter() - t0) * 1000.0, 1)
        return {
            "status": "ok",
            "count": len(boxes),
            "class": "sheep",
            "class_id": SHEEP_CLASS_ID,
            "use_sahi": use_sahi,
            "model": used_model,
            "compute": "NVIDIA T4" if self.use_cuda else "CPU 4-vCPU (8GB)",
            "scaledown_window": 60,
            "inference_ms": elapsed_ms,
            "width": w,
            "height": h,
            "points": points,
            "boxes": boxes,
        }

    @modal.fastapi_endpoint(method="POST", label="count-sheep", docs=True)
    async def count_sheep(
        self,
        request: Request,
        use_sahi: bool = True,
        model_name: str = "rtdetr-l",
        conf: float = 0.24,
        slice_size: int = 640,
        overlap: float = 0.25,
    ) -> Dict[str, Any]:
        import cv2
        import numpy as np

        content_type = (request.headers.get("content-type") or "").lower()
        img_bytes = b""

        if "multipart/form-data" in content_type or "application/x-www-form-urlencoded" in content_type:
            form = await request.form()
            upload = form.get("file") or form.get("image")
            if upload is not None and hasattr(upload, "read"):
                img_bytes = await upload.read()
            if "use_sahi" in form:
                use_sahi = str(form["use_sahi"]).strip().lower() not in ("0", "false", "no")
            if "model_name" in form and str(form["model_name"]).strip():
                model_name = str(form["model_name"]).strip()
            if "conf" in form:
                try:
                    conf = float(form["conf"])
                except ValueError:
                    pass
        else:
            img_bytes = await request.body()

        if not img_bytes:
            raise HTTPException(status_code=400, detail="Missing image bytes or multipart 'file'/'image' field")

        arr = np.frombuffer(img_bytes, dtype=np.uint8)
        img_bgr = cv2.imdecode(arr, cv2.IMREAD_COLOR)
        if img_bgr is None:
            raise HTTPException(status_code=400, detail="Invalid or corrupted image bytes")

        conf = max(0.05, min(0.95, float(conf)))
        model_key = "yolo11m" if model_name.lower().startswith("yolo") else "rtdetr-l"
        return self._run_inference(
            img_bgr=img_bgr,
            use_sahi=use_sahi,
            model_name=model_key,
            conf=conf,
            slice_size=slice_size,
            overlap=overlap,
        )


@app.cls(
    image=config_image,
    cpu=0.25,
    memory=256,
    scaledown_window=15,
    timeout=30,
    volumes={"/vol": config_volume},
)
class ConfigSyncService:
    """Free persistent config storage (Modal 1 TiB Volume) surviving Render Free restarts/redeploys."""

    @modal.fastapi_endpoint(method="POST", label="barn-config-sync")
    async def sync_config(self, request: Request) -> Dict[str, Any]:
        import json

        vol_file = Path("/vol/config.json")
        body = await request.json()
        action = str(body.get("action", "get")).strip().lower()

        if action == "set":
            cfg_obj = body.get("config")
            if not isinstance(cfg_obj, dict):
                raise HTTPException(status_code=400, detail="Missing 'config' dict")
            vol_file.parent.mkdir(parents=True, exist_ok=True)
            tmp = vol_file.with_suffix(".tmp")
            tmp.write_text(json.dumps(cfg_obj, ensure_ascii=False, indent=2), encoding="utf-8")
            tmp.replace(vol_file)
            config_volume.commit()
            cams = cfg_obj.get("cameras") or []
            return {"ok": True, "action": "set", "saved_cameras": len(cams)}

        config_volume.reload()
        if not vol_file.exists():
            return {"ok": True, "action": "get", "found": False, "config": None}
        try:
            data = json.loads(vol_file.read_text(encoding="utf-8"))
        except Exception:
            return {"ok": True, "action": "get", "found": False, "config": None}
        return {"ok": True, "action": "get", "found": True, "config": data}


@app.local_entrypoint()
def main(image_path: str = "sheep.jpg", use_sahi: bool = True) -> None:
    p = Path(image_path)
    if not p.exists():
        raise FileNotFoundError(f"Image not found: {p}")
    import cv2

    img_bgr = cv2.imread(str(p))
    svc = SheepCounterService()
    res = svc._run_inference.local(
        img_bgr=img_bgr,
        use_sahi=use_sahi,
        model_name="rtdetr-l",
        conf=0.28,
        slice_size=640,
        overlap=0.25,
    )
    print({"status": res["status"], "count": res["count"], "inference_ms": res["inference_ms"], "model": res["model"]})
