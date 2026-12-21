from __future__ import annotations

import math
import time
from collections import deque
from dataclasses import dataclass, field
from typing import Deque, Dict, List, Optional, Tuple

from .config import AppConfig, Point
from .detector import Detection


@dataclass
class TrackedObject:
    track_id: int
    class_id: int
    label: str
    bbox: Tuple[int, int, int, int]
    cx_norm: float
    cy_norm: float
    foot_x_norm: float
    foot_y_norm: float
    confidence: float
    prev_cx_norm: Optional[float] = None
    prev_cy_norm: Optional[float] = None
    vx_norm: float = 0.0
    vy_norm: float = 0.0
    confirmed_side: Optional[int] = None
    has_entered: bool = False
    prev_gate_y_norm: Optional[float] = None
    gate_y_norm: Optional[float] = None
    last_seen: float = field(default_factory=time.time)
    missed_frames: int = 0
    intrusion_frames: int = 0
    last_crossed_at: float = 0.0


@dataclass
class AnalysisResult:
    tracks: List[TrackedObject]
    live_sheep_raw: int
    live_sheep_smoothed: int
    new_sheep_in: int
    new_sheep_out: int
    intruder_detected: bool
    intruder_count: int


def _iou(a: Tuple[int, int, int, int], b: Tuple[int, int, int, int]) -> float:
    x1 = max(a[0], b[0])
    y1 = max(a[1], b[1])
    x2 = min(a[2], b[2])
    y2 = min(a[3], b[3])
    iw = max(0, x2 - x1)
    ih = max(0, y2 - y1)
    inter = iw * ih
    if inter <= 0:
        return 0.0
    area_a = max(1, (a[2] - a[0]) * (a[3] - a[1]))
    area_b = max(1, (b[2] - b[0]) * (b[3] - b[1]))
    return inter / float(area_a + area_b - inter)


def _point_in_polygon(x: float, y: float, polygon: List[Point]) -> bool:
    if len(polygon) < 3:
        return True
    inside = False
    n = len(polygon)
    j = n - 1
    for i in range(n):
        xi, yi = polygon[i].x, polygon[i].y
        xj, yj = polygon[j].x, polygon[j].y
        if ((yi > y) != (yj > y)) and (x < (xj - xi) * (y - yi) / ((yj - yi) + 1e-12) + xi):
            inside = not inside
        j = i
    return inside


def _segments_cross(
    p1: Tuple[float, float],
    p2: Tuple[float, float],
    a: Tuple[float, float],
    b: Tuple[float, float],
) -> Optional[int]:
    """
    Checks if movement segment p1->p2 crosses canonicalized gate segment a->b.
    Returns +1 for left-to-right (vertical gate) / top-to-bottom (horizontal gate),
    -1 for the opposite direction, or None if no crossing.
    """
    ax, ay = a
    bx, by = b
    dx, dy = bx - ax, by - ay
    seg_len_sq = dx * dx + dy * dy
    if seg_len_sq < 1e-9:
        return None

    # Canonicalize segment orientation so +1 is consistently left->right or top->bottom
    if abs(dy) >= abs(dx):
        if ay > by:
            ax, ay, bx, by = bx, by, ax, ay
            dx, dy = -dx, -dy
    else:
        if ax > bx:
            ax, ay, bx, by = bx, by, ax, ay
            dx, dy = -dx, -dy

    def side(p: Tuple[float, float]) -> float:
        return dx * (p[1] - ay) - dy * (p[0] - ax)

    s1 = side(p1)
    s2 = side(p2)
    if s1 == 0.0 or s2 == 0.0 or (s1 > 0) == (s2 > 0):
        return None

    # Ensure the intersection point lies near/on the finite gate segment [0..1]
    t_cross = abs(s1) / (abs(s1) + abs(s2) + 1e-12)
    ix = p1[0] + t_cross * (p2[0] - p1[0])
    iy = p1[1] + t_cross * (p2[1] - p1[1])
    proj = ((ix - ax) * dx + (iy - ay) * dy) / seg_len_sq
    if -0.05 <= proj <= 1.05:
        if abs(dy) >= abs(dx):
            # dy > 0: left (s>0) -> right (s<0) is +1
            return 1 if s1 > 0 > s2 else -1
        # dx > 0: top (s<0) -> bottom (s>0) is +1
        return 1 if s1 < 0 < s2 else -1
    return None


def _gate_side(
    p: Tuple[float, float],
    a: Tuple[float, float],
    b: Tuple[float, float],
    deadband: float = 0.025,
) -> Optional[int]:
    """
    Returns -1 (before/left/top) or +1 (after/right/bottom) when point p is
    clearly outside the hysteresis deadband strip around finite segment a->b.
    Returns None inside the deadband or outside segment span so hesitating
    sheep never trigger jitter double-counts.
    """
    ax, ay = a
    bx, by = b
    dx, dy = bx - ax, by - ay
    seg_len_sq = dx * dx + dy * dy
    if seg_len_sq < 1e-9:
        return None
    seg_len = math.sqrt(seg_len_sq)

    is_vertical = abs(dy) >= abs(dx)
    if is_vertical:
        if ay > by:
            ax, ay, bx, by = bx, by, ax, ay
            dx, dy = -dx, -dy
    else:
        if ax > bx:
            ax, ay, bx, by = bx, by, ax, ay
            dx, dy = -dx, -dy

    proj = ((p[0] - ax) * dx + (p[1] - ay) * dy) / seg_len_sq
    if proj < -0.12 or proj > 1.12:
        return None

    signed_dist = (dx * (p[1] - ay) - dy * (p[0] - ax)) / seg_len
    if abs(signed_dist) < deadband:
        return None

    if is_vertical:
        # Left (signed_dist > 0) -> -1, Right (signed_dist < 0) -> +1
        return -1 if signed_dist > 0 else 1
    # Top (signed_dist < 0) -> -1, Bottom (signed_dist > 0) -> +1
    return -1 if signed_dist < 0 else 1


class SceneTracker:
    """
    Lightweight IoU+velocity+centroid tracker with:
    - Smoothed live sheep count
    - Hysteresis gate line crossing (IN / OUT with anti-jitter deadband)
    - Intruder zone verification & alert cooldown
    """

    def __init__(self, max_missed: int = 12) -> None:
        self.max_missed = max_missed
        self._next_id = 1
        self._tracks: Dict[int, TrackedObject] = {}
        self._sheep_count_history: Deque[int] = deque(maxlen=5)
        self._last_alert_time: float = 0.0

    def reset(self) -> None:
        self._tracks.clear()
        self._sheep_count_history.clear()

    @property
    def has_active_tracks(self) -> bool:
        return len(self._tracks) > 0

    def update(self, detections: List[Detection], cfg: AppConfig) -> AnalysisResult:
        now = time.time()
        matched_det = set()
        matched_trk = set()

        def _associate_stage(cand_det_indices: List[int], min_iou: float, max_dist: float) -> None:
            pairs: List[Tuple[float, int, int]] = []
            for tid, trk in self._tracks.items():
                if tid in matched_trk:
                    continue
                trk_area = max(1, (trk.bbox[2] - trk.bbox[0]) * (trk.bbox[3] - trk.bbox[1]))
                lookahead = min(4, trk.missed_frames + 1)
                pred_cx = trk.cx_norm + trk.vx_norm * lookahead
                pred_cy = trk.cy_norm + trk.vy_norm * lookahead
                for di in cand_det_indices:
                    if di in matched_det:
                        continue
                    det = detections[di]
                    if det.class_id != trk.class_id:
                        continue
                    det_area = max(1, (det.bbox[2] - det.bbox[0]) * (det.bbox[3] - det.bbox[1]))
                    area_ratio = det_area / float(trk_area)
                    iou_val = _iou(trk.bbox, det.bbox)
                    raw_dist = math.hypot(det.cx_norm - trk.cx_norm, det.cy_norm - trk.cy_norm)
                    pred_dist = math.hypot(det.cx_norm - pred_cx, det.cy_norm - pred_cy)
                    dist = pred_dist if trk.missed_frames > 0 else min(raw_dist, pred_dist)
                    if iou_val >= min_iou or (dist <= max_dist and 0.35 <= area_ratio <= 2.85):
                        score = iou_val + max(0.0, max_dist - dist)
                        pairs.append((score, tid, di))

            pairs.sort(key=lambda x: x[0], reverse=True)
            for _, tid, di in pairs:
                if tid in matched_trk or di in matched_det:
                    continue
                matched_trk.add(tid)
                matched_det.add(di)
                det = detections[di]
                trk = self._tracks[tid]
                trk.prev_cx_norm = trk.cx_norm
                trk.prev_cy_norm = trk.cy_norm
                trk.prev_gate_y_norm = trk.gate_y_norm
                step_frames = max(1, trk.missed_frames + 1)
                inst_vx = max(-0.20, min(0.20, (det.cx_norm - trk.cx_norm) / step_frames))
                inst_vy = max(-0.20, min(0.20, (det.cy_norm - trk.cy_norm) / step_frames))
                trk.vx_norm = 0.65 * inst_vx + 0.35 * trk.vx_norm
                trk.vy_norm = 0.65 * inst_vy + 0.35 * trk.vy_norm
                trk.bbox = det.bbox
                trk.cx_norm = det.cx_norm
                trk.cy_norm = det.cy_norm
                trk.foot_x_norm = det.foot_x_norm
                trk.foot_y_norm = det.foot_y_norm
                trk.gate_y_norm = max(0.0, det.cy_norm - 0.44 * max(0.0, det.foot_y_norm - det.cy_norm))
                trk.confidence = det.confidence
                trk.last_seen = now
                trk.missed_frames = 0

        # True ByteTrack Two-Stage Association:
        # Stage 1 matches strong confident detections; Stage 2 recovers occluded tracks via weaker boxes ONLY.
        high_det = [i for i, d in enumerate(detections) if d.confidence >= 0.30]
        low_det = [i for i, d in enumerate(detections) if d.confidence < 0.30]
        _associate_stage(high_det, min_iou=0.14, max_dist=0.22)
        if low_det:
            _associate_stage(low_det, min_iou=0.18, max_dist=0.15)

        # Age unmatched tracks
        to_delete = []
        for tid, trk in self._tracks.items():
            if tid not in matched_trk:
                trk.missed_frames += 1
                if trk.missed_frames > self.max_missed:
                    to_delete.append(tid)
        for tid in to_delete:
            del self._tracks[tid]

        # Only high-confidence unmatched detections may spawn new tracks (never ghost low-conf tracks)
        for di in high_det:
            if di in matched_det:
                continue
            det = detections[di]
            tid = self._next_id
            self._next_id += 1
            self._tracks[tid] = TrackedObject(
                track_id=tid,
                class_id=det.class_id,
                label=det.label,
                bbox=det.bbox,
                cx_norm=det.cx_norm,
                cy_norm=det.cy_norm,
                foot_x_norm=det.foot_x_norm,
                foot_y_norm=det.foot_y_norm,
                gate_y_norm=max(0.0, det.cy_norm - 0.44 * max(0.0, det.foot_y_norm - det.cy_norm)),
                confidence=det.confidence,
                last_seen=now,
            )

        active_tracks = [t for t in self._tracks.values() if t.missed_frames == 0]

        # 1. Live sheep counting (raw + smoothed median)
        live_sheep_raw = sum(1 for t in active_tracks if t.label == "sheep")
        self._sheep_count_history.append(live_sheep_raw)
        sorted_hist = sorted(self._sheep_count_history)
        live_sheep_smoothed = sorted_hist[len(sorted_hist) // 2]

        # 2. Hysteresis gate-line crossing for sheep using upper-shoulder anchor on horizontal gates
        new_in = 0
        new_out = 0
        if cfg.gate_line.enabled:
            a = (cfg.gate_line.start.x, cfg.gate_line.start.y)
            b = (cfg.gate_line.end.x, cfg.gate_line.end.y)
            is_horizontal_gate = abs(b[0] - a[0]) >= abs(b[1] - a[1])
            for trk in active_tracks:
                if trk.label != "sheep":
                    continue
                cur_y = trk.gate_y_norm if (is_horizontal_gate and trk.gate_y_norm is not None) else trk.cy_norm
                prev_y = trk.prev_gate_y_norm if (is_horizontal_gate and trk.prev_gate_y_norm is not None) else trk.prev_cy_norm
                side = _gate_side((trk.cx_norm, cur_y), a, b, deadband=0.025)
                direction: Optional[int] = None
                if side is not None:
                    if trk.confirmed_side is None:
                        if trk.prev_cx_norm is not None and prev_y is not None:
                            prev_cross = _segments_cross(
                                (trk.prev_cx_norm, prev_y),
                                (trk.cx_norm, cur_y),
                                a,
                                b,
                            )
                            if prev_cross is not None:
                                direction = prev_cross
                        trk.confirmed_side = side
                    elif trk.confirmed_side != side:
                        direction = 1 if (trk.confirmed_side == -1 and side == 1) else -1
                        trk.confirmed_side = side

                if direction is not None:
                    trk.last_crossed_at = now
                    is_in = (
                        (direction == 1 and cfg.gate_line.in_direction == "left_to_right")
                        or (direction == -1 and cfg.gate_line.in_direction == "right_to_left")
                    )
                    if is_in:
                        if not (cfg.gate_line.one_way and trk.has_entered):
                            new_in += 1
                            trk.has_entered = True
                    elif not cfg.gate_line.one_way:
                        new_out += 1

        # 3. Intruder detection (person inside ROI polygon when armed)
        intruder_confirmed = False
        intruder_count = 0
        for trk in active_tracks:
            if trk.label != "person":
                continue
            in_zone = _point_in_polygon(trk.foot_x_norm, trk.foot_y_norm, cfg.roi_polygon)
            if cfg.armed and in_zone:
                trk.intrusion_frames += 1
                intruder_count += 1
                if trk.intrusion_frames >= cfg.min_intrusion_frames:
                    if (now - self._last_alert_time) >= cfg.alert_cooldown_sec:
                        intruder_confirmed = True
            else:
                trk.intrusion_frames = 0

        if intruder_confirmed:
            self._last_alert_time = now

        return AnalysisResult(
            tracks=active_tracks,
            live_sheep_raw=live_sheep_raw,
            live_sheep_smoothed=live_sheep_smoothed,
            new_sheep_in=new_in,
            new_sheep_out=new_out,
            intruder_detected=intruder_confirmed,
            intruder_count=intruder_count,
        )
