from __future__ import annotations

import time
from pathlib import Path
import cv2
import numpy as np
import torch
from ultralytics import YOLO, RTDETR

MODELS_DIR = Path(__file__).resolve().parent.parent / "models"
VIDEOS_DIR = Path(__file__).resolve().parent.parent / "data" / "videos"
OUT_DIR = Path("/home/yassine/.gemini/antigravity/brain/7903d5b7-4250-4dca-8e87-c18f15a77a87/scratch")


def tiled_predict(model, img: np.ndarray, conf: float = 0.22, imgsz: int = 640, y_min_ratio: float = 0.0, cols: int = 3, rows: int = 2):
    h, w = img.shape[:2]
    y_start = int(h * y_min_ratio)
    roi_h = h - y_start

    # Generate overlapping tile coordinates
    tile_w = int(w / cols * 1.25)
    tile_h = int(roi_h / rows * 1.25)
    x_steps = [int(i * (w - tile_w) / max(1, cols - 1)) for i in range(cols)] if cols > 1 else [0]
    y_steps = [y_start + int(j * (roi_h - tile_h) / max(1, rows - 1)) for j in range(rows)] if rows > 1 else [y_start]

    cands = []
    # Also run 1 pass on the full cropped ROI for large foreground sheep
    roi_crop = img[y_start:h, 0:w]
    res_full = model.predict(roi_crop, imgsz=960, conf=conf, classes=[0, 18], half=True, verbose=False)[0]
    for b in res_full.boxes:
        x1, y1, x2, y2 = b.xyxy[0].tolist()
        cands.append((int(b.cls[0]), float(b.conf[0]), [int(x1), int(y1) + y_start, int(x2 - x1), int(y2 - y1)]))

    for yt in y_steps:
        for xt in x_steps:
            tile = img[yt : min(h, yt + tile_h), xt : min(w, xt + tile_w)]
            res = model.predict(tile, imgsz=imgsz, conf=conf, classes=[0, 18], half=True, verbose=False)[0]
            for b in res.boxes:
                x1, y1, x2, y2 = b.xyxy[0].tolist()
                cands.append((int(b.cls[0]), float(b.conf[0]), [int(x1) + xt, int(y1) + yt, int(x2 - x1), int(y2 - y1)]))

    final = []
    for cid in (0, 18):
        sub = [c for c in cands if c[0] == cid]
        if not sub:
            continue
        boxes = [c[2] for c in sub]
        scores = [c[1] for c in sub]
        keep = cv2.dnn.NMSBoxes(boxes, scores, conf, 0.50)
        if len(keep) == 0:
            continue
        for rk in keep:
            idx = int(rk[0]) if isinstance(rk, (list, tuple, np.ndarray)) else int(rk)
            final.append((cid, scores[idx], boxes[idx]))
    return final


def main():
    print("GPU:", torch.cuda.get_device_name(0))
    MODELS_DIR.mkdir(parents=True, exist_ok=True)
    OUT_DIR.mkdir(parents=True, exist_ok=True)

    yolo_m = YOLO(str(MODELS_DIR / "yolo11m.pt"))
    rtdetr_l = RTDETR(str(MODELS_DIR / "rtdetr-l.pt"))

    tests = [
        ("real_ir_night_barn.jpg", 0.0, 2, 2, 0.25),
        ("real_cctv_hikconnect.jpg", 0.34, 4, 2, 0.22),
    ]

    for fname, y_min, cols, rows, conf in tests:
        img = cv2.imread(str(VIDEOS_DIR / fname))
        print(f"\n=== {fname} ({img.shape[1]}x{img.shape[0]}) ===")
        for name, model in [("YOLO11m", yolo_m), ("RT-DETR-L", rtdetr_l)]:
            # Warmup
            _ = model.predict(img, imgsz=640, conf=conf, classes=[0, 18], half=True, verbose=False)
            t0 = time.perf_counter()
            r_single = model.predict(img, imgsz=960, conf=conf, classes=[0, 18], half=True, verbose=False)[0]
            t1 = time.perf_counter()
            sheep_s = sum(1 for b in r_single.boxes if int(b.cls[0]) == 18)

            t2 = time.perf_counter()
            r_tiled = tiled_predict(model, img, conf=conf, imgsz=640, y_min_ratio=y_min, cols=cols, rows=rows)
            t3 = time.perf_counter()
            sheep_t = sum(1 for c in r_tiled if c[0] == 18)

            print(f"  {name:10s} | Single-960: {sheep_s:3d} sheep ({(t1-t0)*1000:5.1f} ms) | ROI-SAHI ({cols}x{rows}): {sheep_t:3d} sheep ({(t3-t2)*1000:5.1f} ms)")

            vis = img.copy()
            for cid, sc, (x, y, bw, bh) in r_tiled:
                color = (0, 0, 255) if cid == 0 else (60, 220, 90)
                cv2.rectangle(vis, (x, y), (x + bw, y + bh), color, 2)
            cv2.imwrite(str(OUT_DIR / f"bench_{name}_{fname}"), vis)


if __name__ == "__main__":
    main()
