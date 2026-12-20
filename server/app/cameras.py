from __future__ import annotations

from typing import Any, Dict, List
import cv2
from pydantic import BaseModel


CAMERA_PRESETS: List[Dict[str, Any]] = [
    {
        "id": "hikvision",
        "name": "Hikvision / HiLook (الأكثر انتشاراً في الجزائر)",
        "default_port": 554,
        "default_user": "admin",
        "needs_channel": True,
        "guide_ar": (
            "1) تأكد أن الكاميرا أو جهاز DVR متصل بنفس شبكة الراوتر.\n"
            "2) أدخل عنوان IP للجهاز (مثال: 192.168.1.64) وكلمة مرور admin.\n"
            "3) القناة 1 في DVR تعني الكاميرا الأولى، والقناة 2 تعني الثانية.\n"
            "4) للدقة القصوى في العدّ اختر (جودة عالية Main)، وللإنترنت الضعيف اختر (خفيفة Sub)."
        ),
    },
    {
        "id": "dahua_imou",
        "name": "Dahua / IMOU (كاميرات المزارع و DVR)",
        "default_port": 554,
        "default_user": "admin",
        "needs_channel": True,
        "guide_ar": (
            "1) في كاميرات IMOU Wi-Fi (مثل Cruiser/Bullet)، كلمة المرور هي Safety Code المكتوبة على ملصق الكاميرا.\n"
            "2) في أجهزة DVR Dahua، اختر رقم القناة المطلوبة (1، 2، 3...)."
        ),
    },
    {
        "id": "ezviz",
        "name": "EZVIZ (C6N / H8c / C3TN)",
        "default_port": 554,
        "default_user": "admin",
        "needs_channel": False,
        "guide_ar": (
            "1) افتح تطبيق EZVIZ > الإعدادات > الشبكة المحلية (LAN Live View) وفعّل RTSP.\n"
            "2) كلمة المرور هي رمز التحقق (Verification Code) المكون من 6 أحرف كبيرة على ملصق الكاميرا."
        ),
    },
    {
        "id": "tapo",
        "name": "TP-Link Tapo (C200 / C310 / C320WS / C500)",
        "default_port": 554,
        "default_user": "",
        "needs_channel": False,
        "guide_ar": (
            "1) افتح تطبيق Tapo > إعدادات الكاميرا > الإعدادات المتقدمة > حساب الكاميرا (Camera Account).\n"
            "2) أنشئ اسم مستخدم وكلمة مرور خاصين بالبث، ثم أدخلهما هنا."
        ),
    },
    {
        "id": "yoosee_onvif",
        "name": "كاميرات صينية عامة / Yoosee / ONVIF",
        "default_port": 554,
        "default_user": "admin",
        "needs_channel": False,
        "guide_ar": (
            "1) من تطبيق الكاميرا فعّل RTSP أو ONVIF وحدد كلمة مرور للبث.\n"
            "2) ملاحظة: بعض كاميرات 4G/V380 الرخيصة تغلق البث المحلي؛ يُنصح بربط كاميرا IP عادية مع مودم 4G (Ooredoo / Djezzy / Mobilis)."
        ),
    },
    {
        "id": "ip_webcam",
        "name": "هاتف أندرويد قديم (تطبيق IP Webcam)",
        "default_port": 8080,
        "default_user": "",
        "needs_channel": False,
        "guide_ar": (
            "1) ثبّت تطبيق IP Webcam على هاتف قديم.\n"
            "2) اضغط Start server داخل التطبيق، ثم أدخل عنوان IP الظاهر على شاشة الهاتف (بدون كلمة مرور)."
        ),
    },
]


class CameraBuildRequest(BaseModel):
    brand: str
    ip: str
    port: int = 554
    username: str = "admin"
    password: str = ""
    channel: int = 1
    quality: str = "main"  # "main" or "sub"
    apply_immediately: bool = False
    camera_id: str = ""  # empty + create_new=True adds a new camera
    camera_name: str = ""
    role: str = "both"
    create_new: bool = False


def build_camera_url(req: CameraBuildRequest) -> str:
    ip = req.ip.strip()
    user = req.username.strip()
    pwd = req.password.strip()
    auth = f"{user}:{pwd}@" if user and pwd else (f"{user}@" if user else "")
    ch = max(1, req.channel)
    is_sub = req.quality == "sub"

    if req.brand == "hikvision":
        stream_id = f"{ch}02" if is_sub else f"{ch}01"
        return f"rtsp://{auth}{ip}:{req.port}/Streaming/Channels/{stream_id}"
    if req.brand == "dahua_imou":
        subtype = 1 if is_sub else 0
        return f"rtsp://{auth}{ip}:{req.port}/cam/realmonitor?channel={ch}&subtype={subtype}"
    if req.brand == "ezviz":
        return f"rtsp://{auth}{ip}:{req.port}/h264_stream"
    if req.brand == "tapo":
        stream_name = "stream2" if is_sub else "stream1"
        return f"rtsp://{auth}{ip}:{req.port}/{stream_name}"
    if req.brand == "yoosee_onvif":
        return f"rtsp://{auth}{ip}:{req.port}/onvif1"
    if req.brand == "ip_webcam":
        port = req.port or 8080
        return f"http://{ip}:{port}/video"
    return ip


def test_camera_url(url: str) -> Dict[str, Any]:
    cap = cv2.VideoCapture(url)
    cap.set(cv2.CAP_PROP_OPEN_TIMEOUT_MSEC, 4000)
    cap.set(cv2.CAP_PROP_READ_TIMEOUT_MSEC, 4000)
    if not cap.isOpened():
        cap.release()
        return {
            "ok": False,
            "url": url,
            "message": "تعذّر فتح البث — تأكد من عنوان IP والمنفذ وكلمة المرور واتصال الشبكة",
        }
    ok, frame = cap.read()
    cap.release()
    if not ok or frame is None:
        return {
            "ok": False,
            "url": url,
            "message": "تم الاتصال بالمنفذ لكن لم يصل أي إطار فيديو — تأكد من رقم القناة أو صيغة RTSP",
        }
    h, w = frame.shape[:2]
    return {
        "ok": True,
        "url": url,
        "width": w,
        "height": h,
        "message": f"نجح الاتصال بالكاميرا بنجاح (الدقة: {w}×{h})",
    }
