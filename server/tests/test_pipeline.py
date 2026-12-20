from __future__ import annotations

import os
import sys
import tempfile
import time
from pathlib import Path

os.environ.setdefault("DISABLE_REMOTE_CONFIG_SYNC", "1")

import numpy as np

SERVER_DIR = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(SERVER_DIR))

from app.config import AppConfig, GateLine, Point
from app.database import Database
from app.detector import Detection, MotionGate, OnnxYoloDetector
from app.tracker import SceneTracker


def test_motion_gate():
    gate = MotionGate()
    static_frame = np.zeros((480, 640, 3), dtype=np.uint8)
    moved, _ = gate.check(static_frame, threshold_ratio=0.01)
    assert moved is True  # first frame initializes background

    moved2, ratio2 = gate.check(static_frame, threshold_ratio=0.01)
    assert moved2 is False and ratio2 == 0.0

    moving_frame = static_frame.copy()
    moving_frame[100:260, 100:260] = 255
    moved3, ratio3 = gate.check(moving_frame, threshold_ratio=0.01)
    assert moved3 is True and ratio3 > 0.01


def test_tracker_counting_and_intruder():
    cfg = AppConfig(
        armed=True,
        min_intrusion_frames=2,
        alert_cooldown_sec=30,
        roi_polygon=[
            Point(x=0.1, y=0.1),
            Point(x=0.9, y=0.1),
            Point(x=0.9, y=0.9),
            Point(x=0.1, y=0.9),
        ],
        gate_line=GateLine(
            enabled=True,
            start=Point(x=0.5, y=0.1),
            end=Point(x=0.5, y=0.9),
            in_direction="left_to_right",
        ),
    )
    tracker = SceneTracker()

    # Frame 1: sheep on left (x=0.4) + person inside ROI
    d1 = [
        Detection(18, "sheep", 0.9, (220, 200, 290, 280), 0.40, 0.50, 0.40, 0.58),
        Detection(0, "person", 0.88, (300, 150, 360, 320), 0.52, 0.49, 0.52, 0.66),
    ]
    r1 = tracker.update(d1, cfg)
    assert r1.live_sheep_raw == 1
    assert r1.new_sheep_in == 0
    assert r1.intruder_detected is False  # needs min_intrusion_frames=2

    # Frame 2: sheep crosses gate line to right (x=0.6) + person stays -> alert triggers!
    d2 = [
        Detection(18, "sheep", 0.92, (350, 200, 420, 280), 0.60, 0.50, 0.60, 0.58),
        Detection(0, "person", 0.91, (302, 152, 362, 322), 0.52, 0.49, 0.52, 0.67),
    ]
    r2 = tracker.update(d2, cfg)
    assert r2.new_sheep_in == 1
    assert r2.new_sheep_out == 0
    assert r2.intruder_detected is True

    # Frame 3: cooldown prevents duplicate alert immediately
    r3 = tracker.update(d2, cfg)
    assert r3.intruder_detected is False


def test_database_roundtrip():
    with tempfile.TemporaryDirectory() as tmp:
        db = Database(Path(tmp) / "test.db")
        eid = db.add_event("thief_alert", "كشف شخص", snapshot_filename="a.jpg")
        assert eid > 0
        events = db.get_events(limit=10)
        assert len(events) == 1
        assert events[0]["snapshot_filename"] == "a.jpg"
        db.set_counter("sheep_in", 7)
        assert db.get_counters()["sheep_in"] == 7


def test_onnx_model_if_present():
    model_path = SERVER_DIR / "models" / "yolo11n_416.onnx"
    if not model_path.exists():
        print("SKIPPED ONNX test (model not exported yet)")
        return
    det = OnnxYoloDetector(str(model_path), input_size=416)
    assert det.is_ready
    blank = np.zeros((480, 640, 3), dtype=np.uint8)
    t0 = time.perf_counter()
    res = det.detect(blank)
    ms = (time.perf_counter() - t0) * 1000.0
    print(f"ONNX inference on CPU took {ms:.1f} ms (detections={len(res)})")
    assert isinstance(res, list)


def test_api_health_and_roles():
    from fastapi.testclient import TestClient
    import cv2
    import app.config as app_cfg_mod
    from app.main import app, manager

    orig_cfg_path = app_cfg_mod.CONFIG_PATH
    with tempfile.TemporaryDirectory() as tmp:
        app_cfg_mod.CONFIG_PATH = Path(tmp) / "test_config.json"
        try:
            with TestClient(app) as client:
                h = client.get("/health")
                assert h.status_code == 200
                body = h.json()
                assert body["status"] == "ok"
                assert "backend" in body

                r_count = client.post("/api/cameras", json={"name": "كاميرا القطيع", "role": "count"})
                assert r_count.status_code == 200
                assert r_count.json()["camera"]["role"] == "count"

                r_thief = client.post("/api/cameras", json={"name": "كاميرا البوابة", "role": "thief"})
                assert r_thief.status_code == 200
                assert r_thief.json()["camera"]["role"] == "thief"

                blank = np.zeros((320, 320, 3), dtype=np.uint8)
                ok_jpg, buf = cv2.imencode(".jpg", blank)
                assert ok_jpg
                c_resp = client.post("/count", files={"file": ("test.jpg", buf.tobytes(), "image/jpeg")})
                assert c_resp.status_code == 200
                assert c_resp.json()["status"] == "ok"
                assert "count" in c_resp.json()

                client.delete(f"/api/cameras/{r_count.json()['camera']['id']}")
                client.delete(f"/api/cameras/{r_thief.json()['camera']['id']}")
        finally:
            app_cfg_mod.CONFIG_PATH = orig_cfg_path
            _ = manager


def test_hysteresis_net_entry_no_duplicates():
    cfg = AppConfig(
        armed=False,
        gate_line=GateLine(
            enabled=True,
            start=Point(x=0.5, y=0.1),
            end=Point(x=0.5, y=0.9),
            in_direction="left_to_right",
        ),
    )
    tracker = SceneTracker()

    # 1) Sheep clearly outside (x=0.40), then enters inside (x=0.60) -> +1 IN
    r1 = tracker.update([Detection(18, "sheep", 0.9, (220, 200, 290, 280), 0.40, 0.50, 0.40, 0.58)], cfg)
    r2 = tracker.update([Detection(18, "sheep", 0.9, (340, 200, 410, 280), 0.60, 0.50, 0.60, 0.58)], cfg)
    assert (r1.new_sheep_in, r2.new_sheep_in, r2.new_sheep_out) == (0, 1, 0)

    # 2) Sheep hesitates/jitters right on the line (x=0.51 -> 0.49 -> 0.51) inside ±0.025 deadband -> 0 false counts!
    rj1 = tracker.update([Detection(18, "sheep", 0.9, (295, 200, 365, 280), 0.51, 0.50, 0.51, 0.58)], cfg)
    rj2 = tracker.update([Detection(18, "sheep", 0.9, (280, 200, 350, 280), 0.49, 0.50, 0.49, 0.58)], cfg)
    rj3 = tracker.update([Detection(18, "sheep", 0.9, (295, 200, 365, 280), 0.51, 0.50, 0.51, 0.58)], cfg)
    assert (rj1.new_sheep_in + rj2.new_sheep_in + rj3.new_sheep_in) == 0
    assert (rj1.new_sheep_out + rj2.new_sheep_out + rj3.new_sheep_out) == 0

    # 3) Sheep turns around and actually exits past deadband (x=0.40) -> +1 OUT, then enters again (x=0.60) -> +1 IN
    r_out = tracker.update([Detection(18, "sheep", 0.9, (220, 200, 290, 280), 0.40, 0.50, 0.40, 0.58)], cfg)
    r_reenter = tracker.update([Detection(18, "sheep", 0.9, (340, 200, 410, 280), 0.60, 0.50, 0.60, 0.58)], cfg)
    total_in = r2.new_sheep_in + r_out.new_sheep_in + r_reenter.new_sheep_in
    total_out = r2.new_sheep_out + r_out.new_sheep_out + r_reenter.new_sheep_out
    assert (total_in, total_out, max(0, total_in - total_out)) == (2, 1, 1)

    # 4) One-way mode ignores hind-leg downward jumps & never double-counts same sheep
    ow_cfg = AppConfig(
        armed=False,
        gate_line=GateLine(
            enabled=True,
            start=Point(x=0.1, y=0.6),
            end=Point(x=0.9, y=0.6),
            in_direction="right_to_left",
            one_way=True,
        ),
    )
    ow_trk = SceneTracker()
    ow1 = ow_trk.update([Detection(18, "sheep", 0.9, (120, 320, 220, 420), 0.50, 0.72, 0.50, 0.80)], ow_cfg)
    ow2 = ow_trk.update([Detection(18, "sheep", 0.9, (120, 200, 220, 300), 0.50, 0.52, 0.50, 0.60)], ow_cfg)
    ow3 = ow_trk.update([Detection(18, "sheep", 0.9, (120, 220, 220, 440), 0.50, 0.72, 0.50, 0.88)], ow_cfg)
    ow4 = ow_trk.update([Detection(18, "sheep", 0.9, (120, 200, 220, 300), 0.50, 0.52, 0.50, 0.60)], ow_cfg)
    assert (ow1.new_sheep_in, ow2.new_sheep_in, ow3.new_sheep_out, ow4.new_sheep_in) == (0, 1, 0, 0)


def test_gate_video_upload_and_direction_flip():
    from fastapi.testclient import TestClient
    import cv2
    import app.config as app_cfg_mod
    from app.main import app

    orig_cfg_path = app_cfg_mod.CONFIG_PATH
    with tempfile.TemporaryDirectory() as tmp:
        app_cfg_mod.CONFIG_PATH = Path(tmp) / "test_config.json"
        vid_path = Path(tmp) / "gate_sample.mp4"
        fourcc = cv2.VideoWriter_fourcc(*"mp4v")
        vw = cv2.VideoWriter(str(vid_path), fourcc, 10.0, (320, 240))
        for i in range(12):
            frame = np.zeros((240, 320, 3), dtype=np.uint8)
            cv2.rectangle(frame, (20 + i * 15, 90), (70 + i * 15, 160), (200, 200, 200), -1)
            vw.write(frame)
        vw.release()
        try:
            with TestClient(app) as client:
                r_flip = client.post("/api/cameras/cam_1/mode", json={"gate_in_direction": "right_to_left"})
                assert r_flip.status_code == 200
                assert r_flip.json()["camera"]["gate_in_direction"] == "right_to_left"

                with vid_path.open("rb") as fh:
                    r_job = client.post(
                        "/api/gate/count-video",
                        data={
                            "gate_start_x": "0.15",
                            "gate_start_y": "0.65",
                            "gate_end_x": "0.90",
                            "gate_end_y": "0.65",
                            "gate_in_direction": "right_to_left",
                            "one_way": "true",
                        },
                        files={"file": ("gate_sample.mp4", fh.read(), "video/mp4")},
                    )
                assert r_job.status_code == 200
                assert r_job.json()["bind_camera"] is False
                job_id = r_job.json()["job_id"]

                for _ in range(30):
                    jr = client.get(f"/api/gate/jobs/{job_id}")
                    assert jr.status_code == 200
                    if jr.json()["status"] in ("done", "error"):
                        break
                    time.sleep(0.1)
                final = client.get(f"/api/gate/jobs/{job_id}").json()
                assert final["status"] == "done"
                assert final["progress"] == 100
                assert final["replay_ready"] is True
                rv = client.get(f"/api/gate/jobs/{job_id}/video")
                assert rv.status_code == 200
                assert len(rv.content) > 0
                rr = client.get(f"/api/gate/jobs/{job_id}/replay?loop=false")
                assert rr.status_code == 200
                assert b"--frame" in rr.content
        finally:
            app_cfg_mod.CONFIG_PATH = orig_cfg_path


def test_config_persistence_env_and_url():
    import json
    import app.config as app_cfg_mod

    orig_cfg = app_cfg_mod.CONFIG_PATH
    with tempfile.TemporaryDirectory() as tmp:
        app_cfg_mod.CONFIG_PATH = Path(tmp) / "missing_config.json"
        os.environ["CAMERAS_CONFIG_JSON"] = json.dumps(
            [{"id": "cam_test", "name": "كاميرا الزريبة", "role": "thief", "video_source": "rtsp://1.2.3.4/cam"}]
        )
        try:
            loaded = app_cfg_mod.load_config()
            assert len(loaded.cameras) == 1
            assert loaded.cameras[0].video_source == "rtsp://1.2.3.4/cam"
            assert loaded.cameras[0].role == "thief"
            derived = app_cfg_mod.resolve_modal_config_url("https://workspase444--count-sheep.us-east.modal.run")
            assert derived == "https://workspase444--barn-config-sync.us-east.modal.run"
        finally:
            os.environ.pop("CAMERAS_CONFIG_JSON", None)
            app_cfg_mod.CONFIG_PATH = orig_cfg


if __name__ == "__main__":
    test_motion_gate()
    test_tracker_counting_and_intruder()
    test_hysteresis_net_entry_no_duplicates()
    test_database_roundtrip()
    test_onnx_model_if_present()
    test_api_health_and_roles()
    test_gate_video_upload_and_direction_flip()
    test_config_persistence_env_and_url()
    print("ALL TESTS PASSED")
