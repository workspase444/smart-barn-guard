from __future__ import annotations

import ipaddress
import re
from typing import Any, Dict, List
import cv2
from pydantic import BaseModel

from .config import mask_url_credentials

ALLOWED_BRANDS = {"hikvision", "dahua_imou", "ezviz", "tapo", "v380_bulb", "yoosee_onvif", "custom_rtsp"}
_HOST_RE = re.compile(r"^[A-Za-z0-9.\-:\[\]]+$")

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
        "id": "v380_bulb",
        "name": "V380 Pro / كاميرا اللمبة (منفذ 8800 مباشرة)",
        "default_port": 8800,
        "default_user": "admin",
        "needs_channel": False,
        "guide_ar": (
            "1) اربط الكاميرا أولاً بشبكة الواي فاي من تطبيق V380 Pro وأنشئ لها كلمة مرور.\n"
            "2) يتصل التطبيق مباشرة بها على الواي فاي عبر المنفذ 8800 باستخدام معرف الجهاز (ID) المكون من 8 أرقام.\n"
            "3) يمكنك الضغط على (بحث تلقائي) في التطبيق لالتقاط الـ IP والمعرف تلقائياً دون كتابة."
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


def _sanitize_host(raw_ip: str) -> str:
    host = raw_ip.strip()
    if not host:
        raise ValueError("عنوان IP أو النطاق فارغ")
    if "://" in host:
        raise ValueError("أدخل عنوان IP فقط بدون البروتوكول")
    if any(ch in host for ch in ("/", "@", "?", "#", " ", "\\")):
        raise ValueError("عنوان IP يحتوي على رموز غير صالحة")
    if not _HOST_RE.match(host):
        raise ValueError("صيغة عنوان الكاميرا غير صالحة")
    try:
        ip_obj = ipaddress.ip_address(host.strip("[]"))
        if ip_obj.is_loopback or ip_obj.is_link_local or ip_obj.is_unspecified:
            raise ValueError("عنوان IP غير مسموح به لأسباب أمنية")
    except ValueError as exc:
        if "أسباب أمنية" in str(exc):
            raise
    return host


def build_camera_url(req: CameraBuildRequest) -> str:
    brand = req.brand.strip().lower()
    if brand not in ALLOWED_BRANDS:
        raise ValueError(f"نوع كاميرا غير مدعوم: {req.brand}")
    if brand == "custom_rtsp":
        raw = req.ip.strip()
        if not raw.lower().startswith(("rtsp://", "rtsps://", "http://", "https://")):
            raise ValueError("رابط البث المخصص يجب أن يبدأ بـ rtsp:// أو http://")
        return raw

    ip = _sanitize_host(req.ip)
    port = max(1, min(65535, int(req.port or 554)))
    ch = max(1, min(64, int(req.channel or 1)))
    user = req.username.strip().replace("@", "").replace("/", "")
    pwd = req.password.strip().replace("@", "%40").replace("/", "%2F")
    auth = f"{user}:{pwd}@" if user and pwd else (f"{user}@" if user else "")
    is_sub = req.quality == "sub"

    if brand == "hikvision":
        stream_id = f"{ch}02" if is_sub else f"{ch}01"
        return f"rtsp://{auth}{ip}:{port}/Streaming/Channels/{stream_id}"
    if brand == "dahua_imou":
        subtype = 1 if is_sub else 0
        return f"rtsp://{auth}{ip}:{port}/cam/realmonitor?channel={ch}&subtype={subtype}"
    if brand == "ezviz":
        return f"rtsp://{auth}{ip}:{port}/h264_stream"
    if brand == "tapo":
        stream_name = "stream2" if is_sub else "stream1"
        return f"rtsp://{auth}{ip}:{port}/{stream_name}"
    if brand == "v380_bulb":
        stream_name = "live/ch00_0" if is_sub else "live/ch00_1"
        return f"rtsp://{auth}{ip}:{port}/{stream_name}"
    if brand == "yoosee_onvif":
        return f"rtsp://{auth}{ip}:{port}/onvif1"
    raise ValueError(f"نوع كاميرا غير مدعوم: {req.brand}")


def test_camera_url(url: str) -> Dict[str, Any]:
    masked = mask_url_credentials(url)
    cap = cv2.VideoCapture(url)
    cap.set(cv2.CAP_PROP_OPEN_TIMEOUT_MSEC, 4000)
    cap.set(cv2.CAP_PROP_READ_TIMEOUT_MSEC, 4000)
    if not cap.isOpened():
        cap.release()
        return {
            "ok": False,
            "url": masked,
            "message": "تعذّر فتح البث — تأكد من عنوان IP والمنفذ وكلمة المرور واتصال الشبكة",
        }
    ok, frame = cap.read()
    cap.release()
    if not ok or frame is None:
        return {
            "ok": False,
            "url": masked,
            "message": "تم الاتصال بالمنفذ لكن لم يصل أي إطار فيديو — تأكد من رقم القناة أو صيغة RTSP",
        }
    h, w = frame.shape[:2]
    return {
        "ok": True,
        "url": masked,
        "width": w,
        "height": h,
        "message": f"نجح الاتصال بالكاميرا بنجاح (الدقة: {w}×{h})",
    }
