from __future__ import annotations

import hmac
import os
import time
from pathlib import Path
from typing import Any, Dict, List, Optional

import modal

try:
    from fastapi import HTTPException, Request
except ImportError:  # pragma: no cover - local CLI deploy without fastapi installed
    HTTPException = Exception  # type: ignore[misc,assignment]
    Request = Any  # type: ignore[misc,assignment]

APP_NAME = "smart-barn-sheep-counter"
MODELS_DIR = "/opt/models"
SHEEP_CLASS_ID = 18  # COCO class_id for 'sheep'
MAX_IMAGE_BYTES = 12 * 1024 * 1024  # 12 MB safety cap

config_volume = modal.Volume.from_name("smart-barn-config", create_if_missing=True)
config_image = modal.Image.debian_slim(python_version="3.11").pip_install("fastapi[standard]>=0.115.0")

# Clean lean image without unused sahi/pillow deps
image = (
    modal.Image.debian_slim(python_version="3.11")
    .apt_install("libglib2.0-0", "libgl1")
    .pip_install(
        "fastapi[standard]>=0.115.0",
        "python-multipart>=0.0.12",
        "ultralytics>=8.3.50",
        "opencv-python-headless>=4.10.0",
        "numpy>=1.26.0,<2.3.0",
    )
    .run_commands(
        f"mkdir -p {MODELS_DIR}",
        f"python3 -c \"from ultralytics import RTDETR, YOLO; "
        f"RTDETR('{MODELS_DIR}/rtdetr-l.pt'); YOLO('{MODELS_DIR}/yolo11m.pt')\"",
    )
)

app = modal.App(APP_NAME)


def _check_modal_auth(request: Request) -> None:
    expected = os.environ.get("MODAL_AUTH_TOKEN", "").strip()
    if not expected:
        return
    auth_hdr = (request.headers.get("authorization") or "").strip()
    supplied = auth_hdr[7:].strip() if auth_hdr.lower().startswith("bearer ") else ""
    if not supplied or not hmac.compare_digest(supplied, expected):
        raise HTTPException(status_code=401, detail="Unauthorized")


def _enhance_night_bgr(image_bgr, roi_y_min: float = 0.0):
    """ROI-aware median luma check + IR denoise + gentle CLAHE."""
    import cv2
    import numpy as np

    h, _ = image_bgr.shape[:2]
    y0 = max(0, min(h - 1, int(h * max(roi_y_min, 0.35 if roi_y_min <= 0.0 else roi_y_min))))
    sample = image_bgr[y0:, ::4]
    if sample.size == 0:
        return image_bgr
    sat_mean = float(cv2.cvtColor(sample, cv2.COLOR_BGR2HSV)[:, :, 1].mean())
    p50 = float(np.median(cv2.cvtColor(sample, cv2.COLOR_BGR2GRAY)))
    is_ir = sat_mean < 14.0
    if p50 >= (95.0 if is_ir else 100.0):
        return image_bgr

    proc = cv2.medianBlur(image_bgr, 3) if is_ir else image_bgr
    clahe = cv2.createCLAHE(clipLimit=1.6 if is_ir else 2.0, tileGridSize=(8, 8))
    lab = cv2.cvtColor(proc, cv2.COLOR_BGR2LAB)
    l_ch, a_ch, b_ch = cv2.split(lab)
    return cv2.cvtColor(cv2.merge((clahe.apply(l_ch), a_ch, b_ch)), cv2.COLOR_LAB2BGR)


def _filter_fragment_boxes(
    boxes: List[Dict[str, Any]],
    containment_thr: float = 0.72,
    fragment_area_ratio: float = 0.30,
) -> List[Dict[str, Any]]:
    """Removes tiny internal sub-box fragments while preserving overlapping lambs beside ewes."""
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
                ios = inter / float(min(area_c, area_p))
                area_ratio = min(area_c, area_p) / float(max(area_c, area_p))
                if ios >= containment_thr and area_ratio < fragment_area_ratio:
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
        from ultralytics import RTDETR

        self.use_cuda = torch.cuda.is_available()
        self.yolo_path = f"{MODELS_DIR}/yolo11m.pt"
        self.rtdetr_path = f"{MODELS_DIR}/rtdetr-l.pt"
        # Preload RT-DETR only for fast cold start; lazy-load YOLO11m only if requested
        self.rtdetr_native = RTDETR(self.rtdetr_path)
        self.yolo_native: Optional[Any] = None

    def _get_model(self, model_name: str):
        if model_name == "yolo11m":
            if self.yolo_native is None:
                from ultralytics import YOLO

                self.yolo_native = YOLO(self.yolo_path)
            return self.yolo_native
        return self.rtdetr_native

    def _extract_batch(
        self,
        native_model,
        images: List[Any],
        offsets: List[tuple[int, int]],
        imgsz: int,
        conf: float,
        full_w: int,
        full_h: int,
    ) -> List[Dict[str, Any]]:
        if not images:
            return []
        results = native_model.predict(
            source=images,
            conf=conf,
            iou=0.50,
            imgsz=imgsz,
            classes=[SHEEP_CLASS_ID],
            max_det=300,
            batch=len(images),
            device=0 if self.use_cuda else "cpu",
            half=self.use_cuda,
            verbose=False,
        )
        out: List[Dict[str, Any]] = []
        for (ox, oy), res in zip(offsets, results):
            if res.boxes is None:
                continue
            for b in res.boxes:
                if int(b.cls.item()) != SHEEP_CLASS_ID:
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
        roi_y_min: float = 0.0,
        overlap: float = 0.25,
    ) -> Dict[str, Any]:
        import cv2
        import numpy as np

        t0 = time.perf_counter()
        proc_bgr = _enhance_night_bgr(img_bgr, roi_y_min=roi_y_min)
        h, w = proc_bgr.shape[:2]
        y_start = max(0, min(h - 20, int(h * max(0.0, min(0.85, roi_y_min)))))
        roi_crop = proc_bgr[y_start:h, :]
        roi_h = h - y_start

        native = self._get_model(model_name)
        candidates = self._extract_batch(native, [roi_crop], [(0, y_start)], 960, conf, w, h)

        # Batched 4x2 overlapping SAHI tiles focused purely on pen floor below roi_y_min
        if use_sahi:
            cols, rows = 4, 2
            ov = max(0.10, min(0.45, float(overlap)))
            tile_w = min(w, max(64, int(round(w / (cols - (cols - 1) * ov)))))
            tile_h = min(roi_h, max(64, int(round(roi_h / (rows - (rows - 1) * ov)))))
            step_x = tile_w * (1.0 - ov)
            step_y = tile_h * (1.0 - ov)
            tiles = []
            offsets: List[tuple[int, int]] = []
            for r in range(rows):
                for c in range(cols):
                    xt = min(max(0, w - tile_w), int(round(c * step_x)))
                    yt_rel = min(max(0, roi_h - tile_h), int(round(r * step_y)))
                    tiles.append(roi_crop[yt_rel : min(roi_h, yt_rel + tile_h), xt : min(w, xt + tile_w)])
                    offsets.append((xt, y_start + yt_rel))
            candidates.extend(self._extract_batch(native, tiles, offsets, 640, conf, w, h))

        boxes: List[Dict[str, Any]] = []
        if candidates:
            nms_boxes = [[c["x1"], c["y1"], c["x2"] - c["x1"], c["y2"] - c["y1"]] for c in candidates]
            scores = [c["conf"] for c in candidates]
            keep = cv2.dnn.NMSBoxes(nms_boxes, scores, conf, 0.50)
            for raw_idx in keep:
                idx = int(np.asarray(raw_idx).item())
                boxes.append(candidates[idx])
        boxes = _filter_fragment_boxes(boxes, containment_thr=0.72, fragment_area_ratio=0.30)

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
            "roi_y_min": roi_y_min,
            "model": model_name,
            "compute": "NVIDIA T4" if self.use_cuda else "CPU 4-vCPU (8GB)",
            "scaledown_window": 60,
            "inference_ms": elapsed_ms,
            "width": w,
            "height": h,
            "points": points,
            "boxes": boxes,
        }

    @modal.method()
    def infer_remote(
        self,
        img_bytes: bytes,
        use_sahi: bool = True,
        model_name: str = "rtdetr-l",
        conf: float = 0.24,
        roi_y_min: float = 0.0,
    ) -> Dict[str, Any]:
        import cv2
        import numpy as np

        img_bgr = cv2.imdecode(np.frombuffer(img_bytes, dtype=np.uint8), cv2.IMREAD_COLOR)
        if img_bgr is None:
            raise ValueError("Invalid image bytes")
        return self._run_inference(img_bgr, use_sahi=use_sahi, model_name=model_name, conf=conf, roi_y_min=roi_y_min)

    @modal.fastapi_endpoint(method="POST", label="count-sheep", docs=False)
    async def count_sheep(
        self,
        request: Request,
        use_sahi: bool = True,
        model_name: str = "rtdetr-l",
        conf: float = 0.24,
        roi_y_min: float = 0.0,
        overlap: float = 0.25,
    ) -> Dict[str, Any]:
        import cv2
        import numpy as np

        _check_modal_auth(request)
        content_type = (request.headers.get("content-type") or "").lower()
        img_bytes = b""

        if "multipart/form-data" in content_type or "application/x-www-form-urlencoded" in content_type:
            form = await request.form()
            upload = form.get("file") or form.get("image")
            if upload is not None and hasattr(upload, "read"):
                img_bytes = await upload.read(MAX_IMAGE_BYTES + 1)
            if "use_sahi" in form:
                use_sahi = str(form["use_sahi"]).strip().lower() not in ("0", "false", "no")
            if "model_name" in form and str(form["model_name"]).strip():
                model_name = str(form["model_name"]).strip()
            if "conf" in form:
                try:
                    conf = float(form["conf"])
                except ValueError:
                    pass
            if "roi_y_min" in form:
                try:
                    roi_y_min = float(form["roi_y_min"])
                except ValueError:
                    pass
        else:
            img_bytes = await request.body()

        if not img_bytes:
            raise HTTPException(status_code=400, detail="Missing image bytes or multipart 'file'/'image' field")
        if len(img_bytes) > MAX_IMAGE_BYTES:
            raise HTTPException(status_code=413, detail="Image too large (max 12 MB)")

        img_bgr = cv2.imdecode(np.frombuffer(img_bytes, dtype=np.uint8), cv2.IMREAD_COLOR)
        if img_bgr is None:
            raise HTTPException(status_code=400, detail="Invalid or corrupted image bytes")

        conf = max(0.05, min(0.95, float(conf)))
        roi_y_min = max(0.0, min(0.85, float(roi_y_min)))
        model_key = "yolo11m" if model_name.lower().startswith("yolo") else "rtdetr-l"
        return self._run_inference(
            img_bgr=img_bgr,
            use_sahi=use_sahi,
            model_name=model_key,
            conf=conf,
            roi_y_min=roi_y_min,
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
    """Free persistent config storage (Modal Volume) surviving Render Free restarts/redeploys."""

    @modal.fastapi_endpoint(method="POST", label="barn-config-sync", docs=False)
    async def sync_config(self, request: Request) -> Dict[str, Any]:
        import json

        _check_modal_auth(request)
        vol_file = Path("/vol/config.json")
        try:
            body = await request.json()
        except Exception:
            raise HTTPException(status_code=400, detail="Invalid JSON body")
        if not isinstance(body, dict):
            raise HTTPException(status_code=400, detail="Expected JSON object")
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
def main(image_path: str = "sheep.jpg", use_sahi: bool = True, roi_y_min: float = 0.35) -> None:
    p = Path(image_path)
    if not p.exists():
        raise FileNotFoundError(f"Image not found: {p}")
    svc = SheepCounterService()
    res = svc.infer_remote.remote(p.read_bytes(), use_sahi=use_sahi, model_name="rtdetr-l", conf=0.24, roi_y_min=roi_y_min)
    print({"status": res["status"], "count": res["count"], "inference_ms": res["inference_ms"], "model": res["model"]})
