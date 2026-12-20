from __future__ import annotations

import os
from dataclasses import dataclass
from pathlib import Path
from typing import List, Optional, Tuple

import cv2
import numpy as np
import onnxruntime as ort

# COCO class IDs needed for sheep monitoring and intruder detection
TARGET_CLASSES = {
    0: "person",
    18: "sheep",
}


def _merge_boxes_nms_and_containment(
    candidates: List["Detection"],
    sheep_thr: float,
    person_thr: float,
    iou_thr: float,
    containment_thr: float = 0.65,
) -> List["Detection"]:
    """Applies class-aware NMS plus containment suppression to avoid tile-edge duplicates."""
    merged: List[Detection] = []
    for target_cid in TARGET_CLASSES:
        cls_cands = [c for c in candidates if c.class_id == target_cid]
        if not cls_cands:
            continue
        boxes = [[c.bbox[0], c.bbox[1], c.bbox[2] - c.bbox[0], c.bbox[3] - c.bbox[1]] for c in cls_cands]
        scores = [c.confidence for c in cls_cands]
        cls_thr = person_thr if target_cid == 0 else sheep_thr
        keep = cv2.dnn.NMSBoxes(boxes, scores, cls_thr, iou_thr)
        if len(keep) == 0:
            continue

        kept_cands = []
        for raw_idx in keep:
            idx = int(raw_idx[0]) if isinstance(raw_idx, (list, tuple, np.ndarray)) else int(raw_idx)
            kept_cands.append(cls_cands[idx])

        # Sort high-confidence first and drop smaller sub-boxes (e.g. sheep head) contained inside body boxes
        kept_cands.sort(key=lambda d: d.confidence, reverse=True)
        final_cls: List[Detection] = []
        for cand in kept_cands:
            x1, y1, x2, y2 = cand.bbox
            area_c = max(1, (x2 - x1) * (y2 - y1))
            suppressed = False
            replace_idx: Optional[int] = None
            for idx_k, kept in enumerate(final_cls):
                kx1, ky1, kx2, ky2 = kept.bbox
                ix1 = max(x1, kx1)
                iy1 = max(y1, ky1)
                ix2 = min(x2, kx2)
                iy2 = min(y2, ky2)
                if ix2 > ix1 and iy2 > iy1:
                    inter = (ix2 - ix1) * (iy2 - iy1)
                    area_k = max(1, (kx2 - kx1) * (ky2 - ky1))
                    if inter / float(area_c) >= containment_thr:
                        suppressed = True
                        break
                    if inter / float(area_k) >= containment_thr and cand.confidence >= 0.35:
                        replace_idx = idx_k
                        break
            if not suppressed:
                if replace_idx is not None:
                    final_cls[replace_idx] = cand
                else:
                    final_cls.append(cand)
        merged.extend(final_cls)
    return merged


@dataclass
class Detection:
    class_id: int
    label: str
    confidence: float
    # Bounding box in original image pixel coordinates [x1, y1, x2, y2]
    bbox: Tuple[int, int, int, int]
    # Normalized [0..1] center and bottom-center (feet) coordinates
    cx_norm: float
    cy_norm: float
    foot_x_norm: float
    foot_y_norm: float


class MotionGate:
    """
    Ultra-low-CPU motion detector on downscaled 320x180 grayscale frames.
    Skips AI inference completely when the scene is static.
    """

    def __init__(self, width: int = 320, height: int = 180) -> None:
        self.width = width
        self.height = height
        self._prev_blur: Optional[np.ndarray] = None

    def reset(self) -> None:
        self._prev_blur = None

    def check(self, frame_bgr: np.ndarray, threshold_ratio: float = 0.008) -> Tuple[bool, float]:
        small = cv2.resize(frame_bgr, (self.width, self.height), interpolation=cv2.INTER_AREA)
        gray = cv2.cvtColor(small, cv2.COLOR_BGR2GRAY)
        blur = cv2.GaussianBlur(gray, (9, 9), 0)

        if self._prev_blur is None:
            self._prev_blur = blur
            return True, 1.0

        diff = cv2.absdiff(self._prev_blur, blur)
        _, mask = cv2.threshold(diff, 22, 255, cv2.THRESH_BINARY)
        changed_ratio = float(np.count_nonzero(mask)) / float(self.width * self.height)

        # Smooth background adaptation so gradual lighting changes don't trigger false motion
        self._prev_blur = cv2.addWeighted(self._prev_blur, 0.75, blur, 0.25, 0)
        return changed_ratio >= threshold_ratio, changed_ratio


class OnnxYoloDetector:
    """
    Single-pass lightweight YOLOv8 / YOLO11 ONNX detector.
    Detects both 'person' and 'sheep' in one CPU-optimized pass with:
    - Optional fast CLAHE low-light enhancement for night CCTV footage
    - Separate per-class confidence thresholds & class-aware NMS
    """

    def __init__(
        self,
        model_path: str,
        input_size: int = 640,
        conf_threshold: float = 0.24,
        person_conf_threshold: float = 0.36,
        iou_threshold: float = 0.55,
        auto_night_enhance: bool = True,
        num_threads: int = 2,
    ) -> None:
        self.model_path = self._resolve_onnx_path(model_path)
        self.input_size = input_size
        self.conf_threshold = conf_threshold
        self.person_conf_threshold = person_conf_threshold
        self.iou_threshold = iou_threshold
        self.auto_night_enhance = auto_night_enhance
        self.session: Optional[ort.InferenceSession] = None
        self.input_name: str = ""
        self._num_threads = 1 if os.environ.get("RENDER", "").strip().lower() in ("1", "true", "yes") else num_threads
        self._clahe = cv2.createCLAHE(clipLimit=2.5, tileGridSize=(8, 8))
        self._load_model()

    @staticmethod
    def _resolve_onnx_path(model_path: str) -> Path:
        p = Path(model_path) if model_path else Path("")
        if p.exists() and p.suffix.lower() == ".onnx":
            return p
        models_dir = Path(__file__).resolve().parent.parent / "models"
        for name in ("yolo11n_640.onnx", "yolo11n_416.onnx"):
            cand = models_dir / name
            if cand.exists():
                return cand
        return p

    def _load_model(self) -> None:
        if not self.model_path.exists():
            self.session = None
            return
        opts = ort.SessionOptions()
        opts.intra_op_num_threads = self._num_threads
        opts.inter_op_num_threads = 1
        opts.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
        self.session = ort.InferenceSession(
            str(self.model_path),
            sess_options=opts,
            providers=["CPUExecutionProvider"],
        )
        self.input_name = self.session.get_inputs()[0].name
        # Sync input size if model specifies a fixed spatial size
        in_shape = self.session.get_inputs()[0].shape
        if len(in_shape) == 4 and isinstance(in_shape[2], int) and in_shape[2] > 0:
            self.input_size = int(in_shape[2])

    @property
    def is_ready(self) -> bool:
        return self.session is not None

    def reload_if_needed(self, model_path: str, input_size: int) -> None:
        resolved = self._resolve_onnx_path(model_path)
        if resolved != self.model_path or (self.session is None and resolved.exists()):
            self.model_path = resolved
            self.input_size = input_size
            self._load_model()

    def _letterbox(self, image: np.ndarray) -> Tuple[np.ndarray, float, float, float]:
        h, w = image.shape[:2]
        size = self.input_size
        scale = min(size / w, size / h)
        nw, nh = int(round(w * scale)), int(round(h * scale))
        resized = cv2.resize(image, (nw, nh), interpolation=cv2.INTER_LINEAR)

        canvas = np.full((size, size, 3), 114, dtype=np.uint8)
        pad_x = (size - nw) // 2
        pad_y = (size - nh) // 2
        canvas[pad_y : pad_y + nh, pad_x : pad_x + nw] = resized
        return canvas, scale, float(pad_x), float(pad_y)

    def _enhance_night_if_needed(self, image: np.ndarray) -> np.ndarray:
        if not self.auto_night_enhance:
            return image
        # Fast mean brightness check on strided subsample (< 0.1 ms)
        mean_luma = float(image[::8, ::8].mean())
        if mean_luma >= 95.0:
            return image
        lab = cv2.cvtColor(image, cv2.COLOR_BGR2LAB)
        l_ch, a_ch, b_ch = cv2.split(lab)
        l_enh = self._clahe.apply(l_ch)
        return cv2.cvtColor(cv2.merge((l_enh, a_ch, b_ch)), cv2.COLOR_LAB2BGR)

    def detect(
        self,
        frame_bgr: np.ndarray,
        conf_threshold: Optional[float] = None,
        person_conf_threshold: Optional[float] = None,
        iou_threshold: Optional[float] = None,
        target_classes: Optional[Tuple[int, ...]] = None,
    ) -> List[Detection]:
        if self.session is None:
            return []

        target_ids = [cid for cid in TARGET_CLASSES if target_classes is None or cid in target_classes]
        if not target_ids:
            return []

        sheep_thr = conf_threshold if conf_threshold is not None else self.conf_threshold
        person_thr = person_conf_threshold if person_conf_threshold is not None else self.person_conf_threshold
        min_thr = min([person_thr if c == 0 else sheep_thr for c in target_ids])
        iou_thr = iou_threshold if iou_threshold is not None else self.iou_threshold
        orig_h, orig_w = frame_bgr.shape[:2]

        proc_frame = self._enhance_night_if_needed(frame_bgr)
        img_padded, scale, pad_x, pad_y = self._letterbox(proc_frame)
        rgb = cv2.cvtColor(img_padded, cv2.COLOR_BGR2RGB)
        blob = np.transpose(rgb, (2, 0, 1)).astype(np.float32) / 255.0
        blob = np.expand_dims(blob, axis=0)

        outputs = self.session.run(None, {self.input_name: blob})
        pred = outputs[0]

        if pred.ndim == 3:
            pred = pred[0]

        # Standard Ultralytics YOLO11/YOLOv8 ONNX output: (84, N) -> transpose to (N, 84)
        if pred.shape[0] < pred.shape[1] and pred.shape[0] in (84, 85):
            pred = pred.T

        if pred.shape[1] < 6:
            return []

        boxes_xywh = pred[:, :4]
        class_scores = pred[:, 4:]

        target_scores = class_scores[:, target_ids]
        best_idx = np.argmax(target_scores, axis=1)
        best_scores = target_scores[np.arange(len(target_scores)), best_idx]

        mask = best_scores >= min_thr
        if not np.any(mask):
            return []

        filtered_boxes = boxes_xywh[mask]
        filtered_scores = best_scores[mask]
        filtered_classes = [target_ids[i] for i in best_idx[mask]]

        # Apply per-class confidence threshold before NMS
        keep_indices = [
            i for i, (cid, sc) in enumerate(zip(filtered_classes, filtered_scores))
            if sc >= (person_thr if cid == 0 else sheep_thr)
        ]
        if not keep_indices:
            return []

        filtered_boxes = filtered_boxes[keep_indices]
        filtered_scores = filtered_scores[keep_indices]
        filtered_classes = [filtered_classes[i] for i in keep_indices]

        # Convert center xywh (in letterbox space) -> top-left xywh in original image
        cx = (filtered_boxes[:, 0] - pad_x) / scale
        cy = (filtered_boxes[:, 1] - pad_y) / scale
        bw = filtered_boxes[:, 2] / scale
        bh = filtered_boxes[:, 3] / scale
        x1 = cx - bw / 2.0
        y1 = cy - bh / 2.0

        nms_boxes = np.stack([x1, y1, bw, bh], axis=1).tolist()

        # Class-aware NMS so a sheep box never suppresses an overlapping person (thief)
        detections: List[Detection] = []
        for target_cid in target_ids:
            cls_pos = [i for i, c in enumerate(filtered_classes) if c == target_cid]
            if not cls_pos:
                continue
            cls_boxes = [nms_boxes[i] for i in cls_pos]
            cls_scores = [float(filtered_scores[i]) for i in cls_pos]
            cls_thr = person_thr if target_cid == 0 else sheep_thr
            indices = cv2.dnn.NMSBoxes(cls_boxes, cls_scores, cls_thr, iou_thr)
            if len(indices) == 0:
                continue

            for raw_idx in indices:
                sub_idx = int(raw_idx[0]) if isinstance(raw_idx, (list, tuple, np.ndarray)) else int(raw_idx)
                score = cls_scores[sub_idx]
                bx, by, w_box, h_box = cls_boxes[sub_idx]
                ix1 = max(0, min(orig_w - 1, int(round(bx))))
                iy1 = max(0, min(orig_h - 1, int(round(by))))
                ix2 = max(0, min(orig_w - 1, int(round(bx + w_box))))
                iy2 = max(0, min(orig_h - 1, int(round(by + h_box))))

                if ix2 <= ix1 or iy2 <= iy1:
                    continue

                cx_norm = ((ix1 + ix2) * 0.5) / orig_w
                cy_norm = ((iy1 + iy2) * 0.5) / orig_h
                foot_x_norm = cx_norm
                foot_y_norm = iy2 / orig_h

                detections.append(
                    Detection(
                        class_id=target_cid,
                        label=TARGET_CLASSES[target_cid],
                        confidence=score,
                        bbox=(ix1, iy1, ix2, iy2),
                        cx_norm=cx_norm,
                        cy_norm=cy_norm,
                        foot_x_norm=foot_x_norm,
                        foot_y_norm=foot_y_norm,
                    )
                )

        return _merge_boxes_nms_and_containment(
            detections,
            sheep_thr=sheep_thr,
            person_thr=person_thr,
            iou_thr=iou_thr,
            containment_thr=0.65,
        )

    def detect_tiled(
        self,
        frame_bgr: np.ndarray,
        conf_threshold: Optional[float] = None,
        person_conf_threshold: Optional[float] = None,
        iou_threshold: Optional[float] = None,
        target_classes: Optional[Tuple[int, ...]] = None,
    ) -> List[Detection]:
        """
        Higher-recall mode for dense/large flocks: runs full-frame + 2x2 overlapping tiles
        and merges detections with class-aware NMS.
        """
        if self.session is None:
            return []

        sheep_thr = conf_threshold if conf_threshold is not None else self.conf_threshold
        person_thr = person_conf_threshold if person_conf_threshold is not None else self.person_conf_threshold
        iou_thr = iou_threshold if iou_threshold is not None else self.iou_threshold
        orig_h, orig_w = frame_bgr.shape[:2]

        candidates: List[Detection] = []
        candidates.extend(self.detect(frame_bgr, sheep_thr, person_thr, iou_thr, target_classes=target_classes))

        mw = max(1, int(orig_w * 0.58))
        mh = max(1, int(orig_h * 0.58))
        offsets = [(0, 0), (orig_w - mw, 0), (0, orig_h - mh), (orig_w - mw, orig_h - mh)]
        for ox, oy in offsets:
            tile = frame_bgr[oy : oy + mh, ox : ox + mw]
            for d in self.detect(tile, sheep_thr, person_thr, iou_thr, target_classes=target_classes):
                x1, y1, x2, y2 = d.bbox
                nx1 = max(0, min(orig_w - 1, x1 + ox))
                ny1 = max(0, min(orig_h - 1, y1 + oy))
                nx2 = max(0, min(orig_w - 1, x2 + ox))
                ny2 = max(0, min(orig_h - 1, y2 + oy))
                if nx2 <= nx1 or ny2 <= ny1:
                    continue
                candidates.append(
                    Detection(
                        class_id=d.class_id,
                        label=d.label,
                        confidence=d.confidence,
                        bbox=(nx1, ny1, nx2, ny2),
                        cx_norm=((nx1 + nx2) * 0.5) / orig_w,
                        cy_norm=((ny1 + ny2) * 0.5) / orig_h,
                        foot_x_norm=((nx1 + nx2) * 0.5) / orig_w,
                        foot_y_norm=ny2 / orig_h,
                    )
                )

        return _merge_boxes_nms_and_containment(
            candidates,
            sheep_thr=sheep_thr,
            person_thr=person_thr,
            iou_thr=iou_thr,
        )


class HighAccuracyGpuDetector:
    """
    CUDA-accelerated high-accuracy detector using Ultralytics RT-DETR-L or YOLO11m.
    Supports full-frame 960px inference and ROI-SAHI overlapping tile slicing.
    """

    def __init__(
        self,
        backend: str = "gpu_rtdetr",
        model_path: str = "",
        input_size: int = 960,
        conf_threshold: float = 0.26,
        person_conf_threshold: float = 0.36,
        iou_threshold: float = 0.55,
        auto_night_enhance: bool = True,
    ) -> None:
        self.backend = backend
        self.model_path = Path(model_path) if model_path else Path("")
        self.input_size = input_size
        self.conf_threshold = conf_threshold
        self.person_conf_threshold = person_conf_threshold
        self.iou_threshold = iou_threshold
        self.auto_night_enhance = auto_night_enhance
        self._clahe = cv2.createCLAHE(clipLimit=2.5, tileGridSize=(8, 8))
        self.model = None
        self.use_half = False
        self._load_model()

    def _load_model(self) -> None:
        try:
            import torch
            from ultralytics import RTDETR, YOLO

            self.use_half = torch.cuda.is_available()
            models_dir = Path(__file__).resolve().parent.parent / "models"
            if self.backend == "gpu_rtdetr":
                target = self.model_path if self.model_path.exists() and "rtdetr" in self.model_path.name else (models_dir / "rtdetr-l.pt")
                self.model = RTDETR(str(target))
            else:
                target = self.model_path if self.model_path.exists() and "yolo" in self.model_path.name else (models_dir / "yolo11m.pt")
                self.model = YOLO(str(target))
        except Exception:
            self.model = None

    @property
    def is_ready(self) -> bool:
        return self.model is not None

    def reload_if_needed(self, backend: str, model_path: str, input_size: int) -> None:
        new_path = Path(model_path) if model_path else Path("")
        if backend != self.backend or new_path != self.model_path or self.model is None:
            self.backend = backend
            self.model_path = new_path
            self.input_size = input_size
            self._load_model()
        else:
            self.input_size = input_size

    def _enhance_night_if_needed(self, image: np.ndarray) -> np.ndarray:
        if not self.auto_night_enhance:
            return image
        if float(image[::8, ::8].mean()) >= 95.0:
            return image
        lab = cv2.cvtColor(image, cv2.COLOR_BGR2LAB)
        l_ch, a_ch, b_ch = cv2.split(lab)
        return cv2.cvtColor(cv2.merge((self._clahe.apply(l_ch), a_ch, b_ch)), cv2.COLOR_LAB2BGR)

    def _run_raw(
        self,
        img: np.ndarray,
        imgsz: int,
        sheep_thr: float,
        person_thr: float,
        ox: int = 0,
        oy: int = 0,
        orig_w: int = 0,
        orig_h: int = 0,
        target_classes: Optional[Tuple[int, ...]] = None,
    ) -> List[Detection]:
        if self.model is None:
            return []
        target_ids = [cid for cid in TARGET_CLASSES if target_classes is None or cid in target_classes]
        if not target_ids:
            return []
        min_thr = min([person_thr if c == 0 else sheep_thr for c in target_ids])
        res = self.model.predict(
            img,
            imgsz=imgsz,
            conf=min_thr,
            classes=target_ids,
            half=self.use_half,
            verbose=False,
        )[0]
        h_full = orig_h or img.shape[0]
        w_full = orig_w or img.shape[1]
        out: List[Detection] = []
        for box in res.boxes:
            cid = int(box.cls[0])
            sc = float(box.conf[0])
            req_thr = person_thr if cid == 0 else sheep_thr
            if sc < req_thr or cid not in target_ids:
                continue
            bx1, by1, bx2, by2 = box.xyxy[0].tolist()
            ix1 = max(0, min(w_full - 1, int(round(bx1)) + ox))
            iy1 = max(0, min(h_full - 1, int(round(by1)) + oy))
            ix2 = max(0, min(w_full - 1, int(round(bx2)) + ox))
            iy2 = max(0, min(h_full - 1, int(round(by2)) + oy))
            if ix2 <= ix1 or iy2 <= iy1:
                continue
            cx_norm = ((ix1 + ix2) * 0.5) / w_full
            cy_norm = ((iy1 + iy2) * 0.5) / h_full
            out.append(
                Detection(
                    class_id=cid,
                    label=TARGET_CLASSES[cid],
                    confidence=sc,
                    bbox=(ix1, iy1, ix2, iy2),
                    cx_norm=cx_norm,
                    cy_norm=cy_norm,
                    foot_x_norm=cx_norm,
                    foot_y_norm=iy2 / h_full,
                )
            )
        return out

    def detect(
        self,
        frame_bgr: np.ndarray,
        conf_threshold: Optional[float] = None,
        person_conf_threshold: Optional[float] = None,
        iou_threshold: Optional[float] = None,
        roi_y_min: float = 0.0,
        target_classes: Optional[Tuple[int, ...]] = None,
    ) -> List[Detection]:
        if self.model is None:
            return []
        sheep_thr = conf_threshold if conf_threshold is not None else self.conf_threshold
        person_thr = person_conf_threshold if person_conf_threshold is not None else self.person_conf_threshold
        iou_thr = iou_threshold if iou_threshold is not None else self.iou_threshold
        h, w = frame_bgr.shape[:2]
        y_start = max(0, min(h - 10, int(h * roi_y_min)))
        crop = self._enhance_night_if_needed(frame_bgr[y_start:h, 0:w])
        cands = self._run_raw(crop, self.input_size, sheep_thr, person_thr, ox=0, oy=y_start, orig_w=w, orig_h=h, target_classes=target_classes)
        return _merge_boxes_nms_and_containment(cands, sheep_thr, person_thr, iou_thr)

    def detect_tiled(
        self,
        frame_bgr: np.ndarray,
        conf_threshold: Optional[float] = None,
        person_conf_threshold: Optional[float] = None,
        iou_threshold: Optional[float] = None,
        cols: int = 4,
        rows: int = 2,
        roi_y_min: float = 0.0,
        target_classes: Optional[Tuple[int, ...]] = None,
    ) -> List[Detection]:
        if self.model is None:
            return []
        sheep_thr = conf_threshold if conf_threshold is not None else self.conf_threshold
        person_thr = person_conf_threshold if person_conf_threshold is not None else self.person_conf_threshold
        iou_thr = iou_threshold if iou_threshold is not None else self.iou_threshold
        h, w = frame_bgr.shape[:2]
        y_start = max(0, min(h - 10, int(h * roi_y_min)))
        roi_h = h - y_start

        cands: List[Detection] = []
        # Enhance night/shadow contrast on the cropped pen region (excluding bright sky)
        roi_crop = self._enhance_night_if_needed(frame_bgr[y_start:h, 0:w])
        cands.extend(self._run_raw(roi_crop, self.input_size, sheep_thr, person_thr, ox=0, oy=y_start, orig_w=w, orig_h=h, target_classes=target_classes))

        # Overlapping tiles focused on barn floor for distant/crowded sheep
        tile_w = min(w, max(64, int(w / max(1, cols) * 1.25)))
        tile_h = min(roi_h, max(64, int(roi_h / max(1, rows) * 1.25)))
        x_steps = [int(i * (w - tile_w) / max(1, cols - 1)) for i in range(cols)] if cols > 1 else [0]
        y_steps = [y_start + int(j * (roi_h - tile_h) / max(1, rows - 1)) for j in range(rows)] if rows > 1 else [y_start]

        for yt in y_steps:
            for xt in x_steps:
                tile = roi_crop[yt - y_start : min(h, yt + tile_h) - y_start, xt : min(w, xt + tile_w)]
                cands.extend(self._run_raw(tile, 640, sheep_thr, person_thr, ox=xt, oy=yt, orig_w=w, orig_h=h, target_classes=target_classes))

        return _merge_boxes_nms_and_containment(cands, sheep_thr, person_thr, iou_thr)
