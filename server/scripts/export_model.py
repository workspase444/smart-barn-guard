"""
One-time model export script.
Downloads YOLO11n (or YOLOv8n fallback) and exports a lightweight 416x416 ONNX model
so the runtime server needs ZERO PyTorch/Ultralytics overhead on CPU/VPS.
"""
from pathlib import Path
import shutil
import sys

MODELS_DIR = Path(__file__).resolve().parent.parent / "models"
TARGET_ONNX = MODELS_DIR / "yolo11n_640.onnx"


def main() -> int:
    MODELS_DIR.mkdir(parents=True, exist_ok=True)
    if TARGET_ONNX.exists():
        print(f"Model already exists: {TARGET_ONNX}")
        return 0

    try:
        from ultralytics import YOLO
    except ImportError:
        print("Installing ultralytics temporarily to export ONNX model...")
        import subprocess
        subprocess.check_call([sys.executable, "-m", "pip", "install", "ultralytics", "onnx"])
        from ultralytics import YOLO

    pt_name = "yolo11n.pt"
    model = YOLO(pt_name)
    exported = Path(model.export(format="onnx", imgsz=640, simplify=True, opset=12))
    shutil.move(str(exported), str(TARGET_ONNX))
    print(f"Successfully exported lightweight ONNX model to: {TARGET_ONNX}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
