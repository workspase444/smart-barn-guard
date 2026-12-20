import { useEffect, useMemo, useState } from 'react'
import {
  Activity,
  Bell,
  Camera,
  CheckCircle2,
  Cpu,
  Eye,
  LayoutDashboard,
  RefreshCw,
  ShieldAlert,
  ShieldCheck,
  Sparkles,
  Upload,
  Wifi,
  WifiOff,
  X,
} from 'lucide-react'
import ZoneEditor from './components/ZoneEditor'

const STATUS_AR = {
  running: 'الكاميرا تعمل وتراقب الآن',
  on_demand_ready: 'جاهزة للعدّ عند الطلب (Modal GPU)',
  counted_on_demand: 'تم العدّ عند الطلب',
  disabled: 'معطّلة',
  no_source: 'لم يتم ربط كاميرا بعد',
  connecting: 'جاري الاتصال بالكاميرا...',
  reconnecting: 'انقطع البث، جاري إعادة الاتصال...',
  source_error: 'تعذّر فتح الكاميرا — تأكد من الإعدادات',
  idle: 'السيرفر في وضع الاستعداد',
}

const ROLE_AR = {
  count: 'عدّ فقط (عند الطلب)',
  barn: 'عدّ فقط (عند الطلب)',
  thief: 'حراسة وسرقة (24/7)',
  gate: 'حراسة البوابة',
  both: 'عدّ + حراسة',
  off: 'معطّلة',
}

export default function App() {
  const [tab, setTab] = useState('dashboard')
  const [connected, setConnected] = useState(false)
  const [status, setStatus] = useState({
    status: 'idle',
    model_ready: false,
    detector_backend: 'gpu_rtdetr',
    dense_flock_mode: false,
    point_mode: true,
    roi_y_min: 0.0,
    video_source: '',
    armed: true,
    live_sheep: 0,
    sheep_in: 0,
    sheep_out: 0,
    barn_balance: 0,
    intruder_active: false,
    last_inference_ms: 0,
    ai_frames_skipped: 0,
  })
  const [config, setConfig] = useState(null)
  const [events, setEvents] = useState([])
  const [eventFilter, setEventFilter] = useState('ALL')
  const [zoomedImg, setZoomedImg] = useState(null)
  const [presets, setPresets] = useState([])
  const [toast, setToast] = useState(null)

  // Camera Wizard State
  const [brand, setBrand] = useState('hikvision')
  const [camIp, setCamIp] = useState('192.168.1.64')
  const [camPort, setCamPort] = useState(554)
  const [camUser, setCamUser] = useState('admin')
  const [camPass, setCamPass] = useState('')
  const [camChannel, setCamChannel] = useState(1)
  const [camQuality, setCamQuality] = useState('main')
  const [camName, setCamName] = useState('كاميرا القطيع')
  const [camRole, setCamRole] = useState('count')
  const [createNewCam, setCreateNewCam] = useState(true)
  const [countingGpu, setCountingGpu] = useState(false)
  const [testingCam, setTestingCam] = useState(false)
  const [camTestResult, setCamTestResult] = useState(null)
  const [manualSource, setManualSource] = useState('')
  const [ntfyUrl, setNtfyUrl] = useState('')
  const [streamKey, setStreamKey] = useState(() => Date.now())

  const showToast = (msg) => {
    setToast(msg)
    setTimeout(() => setToast(null), 3200)
  }

  const loadAll = async () => {
    try {
      const [stRes, cfgRes, evRes, prRes] = await Promise.all([
        fetch('/api/status'),
        fetch('/api/config'),
        fetch('/api/events?limit=40'),
        fetch('/api/cameras/presets'),
      ])
      if (stRes.ok) setStatus(await stRes.json())
      if (cfgRes.ok) {
        const c = await cfgRes.json()
        setConfig(c)
        setManualSource(c.video_source || '')
        setNtfyUrl(c.ntfy_topic_url || '')
      }
      if (evRes.ok) setEvents((await evRes.json()).events || [])
      if (prRes.ok) setPresets((await prRes.json()).presets || [])
    } catch {
      // ignore initial errors
    }
  }

  useEffect(() => {
    loadAll()
    let ws
    let retryTimer
    const connectWs = () => {
      const proto = window.location.protocol === 'https:' ? 'wss' : 'ws'
      ws = new WebSocket(`${proto}://${window.location.host}/ws`)
      ws.onopen = () => setConnected(true)
      ws.onmessage = (ev) => {
        try {
          const payload = JSON.parse(ev.data)
          if (payload.type === 'status') {
            setStatus(payload.data)
          } else if (payload.type === 'thief_alert') {
            showToast(`🚨 ${payload.data.message}`)
            fetch('/api/events?limit=40')
              .then((r) => r.json())
              .then((d) => setEvents(d.events || []))
          }
        } catch {
          // ignore parse error
        }
      }
      ws.onclose = () => {
        setConnected(false)
        retryTimer = setTimeout(connectWs, 3000)
      }
      ws.onerror = () => ws.close()
    }
    connectWs()
    return () => {
      clearTimeout(retryTimer)
      ws?.close()
    }
  }, [])

  const updateMode = async (patch) => {
    const res = await fetch('/api/mode', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(patch),
    })
    if (res.ok) {
      const d = await res.json()
      setStatus(d.status)
    }
  }

  const toggleArmed = async () => {
    const next = !status.armed
    await fetch('/api/armed', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ armed: next }),
    })
    setStatus((s) => ({ ...s, armed: next }))
    showToast(next ? 'تم تفعيل الحراسة الليلية' : 'تم إيقاف الحراسة مؤقتاً')
  }

  const resetCounts = async () => {
    await fetch('/api/reset-counts', { method: 'POST' })
    showToast('تم تصفير عدّاد البوابة')
  }

  const saveZones = async (nextCfg) => {
    const res = await fetch('/api/config', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(nextCfg),
    })
    if (res.ok) {
      setConfig(nextCfg)
      showToast('تم حفظ حدود الزريبة وخط البوابة')
    }
  }

  const triggerOnDemandCount = async (camId = null) => {
    setCountingGpu(true)
    try {
      const url = camId ? `/api/cameras/${camId}/count?use_sahi=true` : '/count?use_sahi=true'
      const res = await fetch(url, { method: 'POST' })
      const data = await res.json().catch(() => ({}))
      if (!res.ok) {
        showToast(data.detail || 'تعذّر تشغيل العدّ الآن')
        return
      }
      showToast(`تم عدّ ${data.count ?? 0} رأس (${data.source || 'gpu'})`)
      setStreamKey(Date.now())
      await loadAll()
    } finally {
      setCountingGpu(false)
    }
  }

  const updateCameraRole = async (camId, role) => {
    const res = await fetch(`/api/cameras/${camId}/mode`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ role }),
    })
    if (res.ok) {
      showToast(`تم تحديث دور الكاميرا إلى: ${ROLE_AR[role] || role}`)
      await loadAll()
    }
  }

  const handleTestCamera = async () => {
    setTestingCam(true)
    setCamTestResult(null)
    try {
      const res = await fetch('/api/cameras/build-and-test', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          brand,
          ip: camIp,
          port: Number(camPort) || 554,
          username: camUser,
          password: camPass,
          channel: Number(camChannel) || 1,
          quality: camQuality,
          apply_immediately: true,
          camera_name: camName.trim(),
          role: camRole,
          create_new: createNewCam,
        }),
      })
      const data = await res.json()
      setCamTestResult(data)
      if (data.ok) {
        setManualSource(data.url)
        showToast('تم ربط الكاميرا وتشغيل المراقبة بنجاح')
      }
    } finally {
      setTestingCam(false)
    }
  }

  const handleUploadVideo = async (e) => {
    const file = e.target.files?.[0]
    if (!file) return
    const fd = new FormData()
    fd.append('file', file)
    const res = await fetch('/api/upload-video', { method: 'POST', body: fd })
    if (res.ok) {
      const d = await res.json()
      setManualSource(d.video_source)
      showToast('تم تشغيل الملف بنجاح')
    }
  }

  const handleManualSave = async () => {
    if (!config) return
    const next = { ...config, video_source: manualSource.trim(), ntfy_topic_url: ntfyUrl.trim() }
    await saveZones(next)
  }

  const activePreset = useMemo(() => presets.find((p) => p.id === brand) || presets[0], [presets, brand])

  const filteredEvents = useMemo(() => {
    if (eventFilter === 'THIEF') return events.filter((e) => e.event_type === 'thief_alert')
    if (eventFilter === 'SHEEP') return events.filter((e) => e.event_type === 'sheep_in' || e.event_type === 'sheep_out')
    return events
  }, [events, eventFilter])

  const navItems = [
    { id: 'dashboard', label: 'الرئيسية', icon: LayoutDashboard },
    { id: 'camera', label: 'الكاميرا', icon: Eye },
    { id: 'alerts', label: 'الإنذارات', icon: Bell },
    { id: 'setup', label: 'ربط كاميرا', icon: Camera },
  ]

  return (
    <div className="min-h-screen bg-[#090f1d] pb-24 md:pb-8">
      {/* Toast Notification */}
      {toast && (
        <div className="fixed top-4 left-1/2 z-50 -translate-x-1/2 rounded-2xl border border-sky-400/30 bg-slate-900/95 px-4 py-2.5 text-sm font-bold text-white shadow-2xl backdrop-blur">
          {toast}
        </div>
      )}

      {/* Lightbox Image Modal */}
      {zoomedImg && (
        <div
          onClick={() => setZoomedImg(null)}
          className="fixed inset-0 z-50 flex items-center justify-center bg-black/85 p-4 backdrop-blur-sm"
        >
          <div className="relative max-w-3xl overflow-hidden rounded-2xl border border-white/15 bg-slate-900 p-2">
            <button
              onClick={() => setZoomedImg(null)}
              className="absolute top-4 left-4 rounded-full bg-black/70 p-1.5 text-white hover:bg-black"
            >
              <X className="h-5 w-5" />
            </button>
            <img src={zoomedImg} alt="لقطة الإنذار" className="max-h-[80vh] w-auto rounded-xl" />
          </div>
        </div>
      )}

      {/* Top Header */}
      <header className="sticky top-0 z-30 border-b border-white/10 bg-[#0d1526]/90 backdrop-blur-md">
        <div className="mx-auto flex max-w-5xl items-center justify-between px-4 py-3">
          <div className="flex items-center gap-3">
            <div className="flex h-10 w-10 items-center justify-center rounded-xl bg-gradient-to-br from-sky-400 to-emerald-400 text-slate-950 shadow-lg shadow-sky-500/20">
              <ShieldCheck className="h-6 w-6" />
            </div>
            <div>
              <h1 className="text-base font-extrabold text-white md:text-lg">حارس الزريبة الذكي</h1>
              <div className="flex items-center gap-1.5 text-xs">
                {connected ? (
                  <span className="inline-flex items-center gap-1 font-semibold text-emerald-400">
                    <Wifi className="h-3.5 w-3.5" /> متصل ومراقب
                  </span>
                ) : (
                  <span className="inline-flex items-center gap-1 font-semibold text-amber-400">
                    <WifiOff className="h-3.5 w-3.5" /> جاري الاتصال...
                  </span>
                )}
              </div>
            </div>
          </div>

          {/* Desktop Navigation Pills */}
          <nav className="hidden items-center gap-1.5 md:flex">
            {navItems.map(({ id, label, icon: Icon }) => (
              <button
                key={id}
                onClick={() => setTab(id)}
                className={`inline-flex items-center gap-2 rounded-xl px-3.5 py-2 text-sm font-bold transition ${
                  tab === id
                    ? 'bg-sky-500 text-slate-950 shadow-lg shadow-sky-500/25'
                    : 'text-slate-300 hover:bg-white/5'
                }`}
              >
                <Icon className="h-4 w-4" />
                {label}
              </button>
            ))}
          </nav>
        </div>
      </header>

      <main className="mx-auto max-w-5xl space-y-5 px-4 pt-5">
        {status.intruder_active && (
          <div className="flex items-center justify-between rounded-2xl border border-rose-500/50 bg-rose-950/70 p-4 text-rose-100 shadow-lg shadow-rose-950/50">
            <div className="flex items-center gap-3">
              <ShieldAlert className="h-6 w-6 shrink-0 text-rose-400" />
              <p className="text-sm font-bold">تنبيه عاجل: يوجد شخص داخل المنطقة المحمية الآن!</p>
            </div>
            <button
              onClick={() => setTab('alerts')}
              className="rounded-xl bg-rose-500 px-3 py-1.5 text-xs font-bold text-white"
            >
              عرض اللقطة
            </button>
          </div>
        )}

        {/* TAB 1: DASHBOARD */}
        {tab === 'dashboard' && (
          <div className="space-y-4">
            {/* Hero Live Card */}
            <div className="relative overflow-hidden rounded-3xl border border-white/10 bg-gradient-to-br from-[#13223d] via-[#101c33] to-[#0b1324] p-5 shadow-2xl">
              <div className="flex flex-wrap items-center justify-between gap-4">
                <div>
                  <p className="text-xs font-semibold text-slate-400">الغنم الظاهرة أمام الكاميرا الآن</p>
                  <div className="mt-1 flex items-baseline gap-2">
                    <span className="text-5xl font-extrabold tracking-tight text-sky-400">
                      {status.live_sheep}
                    </span>
                    <span className="text-base font-bold text-slate-300">رأس</span>
                  </div>
                  <p className="mt-2 flex items-center gap-2 text-xs text-slate-300">
                    <Activity className="h-3.5 w-3.5 text-emerald-400" />
                    <span>{STATUS_AR[status.status] || status.status}</span>
                    {status.last_inference_ms > 0 && (
                      <span className="rounded-md bg-white/10 px-1.5 py-0.5 text-[11px] text-slate-200">
                        {Math.round(status.last_inference_ms)} ms
                      </span>
                    )}
                  </p>
                </div>

                <div className="flex flex-col gap-2">
                  <button
                    onClick={() => triggerOnDemandCount(null)}
                    disabled={countingGpu}
                    className="inline-flex items-center justify-center gap-2 rounded-2xl bg-emerald-400 px-5 py-3 text-sm font-extrabold text-slate-950 shadow-lg shadow-emerald-500/20 transition hover:bg-emerald-300 disabled:opacity-60"
                  >
                    <Sparkles className="h-4 w-4" />
                    {countingGpu ? 'جاري العدّ عبر Modal GPU...' : 'عدّ الأغنام الآن (عند الطلب)'}
                  </button>
                  <button
                    onClick={() => setTab('camera')}
                    className="inline-flex items-center justify-center gap-2 rounded-2xl bg-sky-400 px-5 py-2.5 text-sm font-extrabold text-slate-950 shadow-lg shadow-sky-500/25 transition hover:bg-sky-300"
                  >
                    <Eye className="h-4 w-4" />
                    مشاهدة البث والعدّ
                  </button>
                  {status.status === 'no_source' && (
                    <button
                      onClick={() => setTab('setup')}
                      className="rounded-xl border border-sky-400/40 px-4 py-2 text-xs font-bold text-sky-300 hover:bg-sky-500/10"
                    >
                      ربط كاميرا الزريبة
                    </button>
                  )}
                </div>
              </div>
            </div>

            {Array.isArray(status.cameras) && status.cameras.length > 0 && (
              <div className="space-y-2 rounded-2xl border border-white/10 bg-slate-900/80 p-4">
                <h2 className="text-sm font-bold text-slate-200">
                  الكاميرات وتخصيص الأدوار ({status.cameras.length})
                </h2>
                <div className="grid gap-3 md:grid-cols-2">
                  {status.cameras.map((cam) => (
                    <div key={cam.id} className="rounded-xl border border-white/10 bg-slate-950/70 p-3">
                      <div className="flex items-center justify-between gap-2">
                        <div>
                          <p className="text-sm font-bold text-white">{cam.name}</p>
                          <p className="text-[11px] text-slate-400">
                            {ROLE_AR[cam.role] || cam.role} • {STATUS_AR[cam.status] || cam.status}
                          </p>
                        </div>
                        <span className="rounded-lg bg-sky-500/20 px-2.5 py-1 text-xs font-extrabold text-sky-300">
                          {cam.live_sheep} رأس
                        </span>
                      </div>
                      <div className="mt-2.5 flex flex-wrap gap-1.5">
                        {[
                          { id: 'count', label: 'عدّ فقط (طلب)' },
                          { id: 'thief', label: 'سرقة فقط (24/7)' },
                          { id: 'both', label: 'كلاهما' },
                        ].map((r) => (
                          <button
                            key={r.id}
                            onClick={() => updateCameraRole(cam.id, r.id)}
                            className={`rounded-lg px-2.5 py-1 text-[11px] font-bold ${
                              cam.role === r.id ? 'bg-sky-500 text-slate-950' : 'bg-slate-800 text-slate-300 hover:bg-slate-700'
                            }`}
                          >
                            {r.label}
                          </button>
                        ))}
                        {cam.role !== 'thief' && (
                          <button
                            onClick={() => triggerOnDemandCount(cam.id)}
                            disabled={countingGpu}
                            className="rounded-lg bg-emerald-500/20 px-2.5 py-1 text-[11px] font-bold text-emerald-300 hover:bg-emerald-500/30"
                          >
                            عدّ الآن
                          </button>
                        )}
                      </div>
                    </div>
                  ))}
                </div>
              </div>
            )}

            {/* Gate Balance Cards */}
            <div className="space-y-2">
              <div className="flex items-center justify-between">
                <h2 className="text-sm font-bold text-slate-300">حساب البوابة اليومي (الداخل − الخارج)</h2>
                <button
                  onClick={resetCounts}
                  className="inline-flex items-center gap-1 rounded-lg bg-slate-800/80 px-2.5 py-1 text-xs font-semibold text-slate-300 hover:bg-slate-700"
                >
                  <RefreshCw className="h-3 w-3" /> تصفير
                </button>
              </div>
              <div className="grid grid-cols-3 gap-3">
                <div className="rounded-2xl border border-emerald-500/20 bg-slate-900/80 p-4 text-center">
                  <p className="text-xs text-slate-400">دخلوا</p>
                  <p className="mt-1 text-2xl font-extrabold text-emerald-400">{status.sheep_in}</p>
                </div>
                <div className="rounded-2xl border border-amber-500/20 bg-slate-900/80 p-4 text-center">
                  <p className="text-xs text-slate-400">خرجوا</p>
                  <p className="mt-1 text-2xl font-extrabold text-amber-400">{status.sheep_out}</p>
                </div>
                <div className="rounded-2xl border border-sky-500/20 bg-slate-900/80 p-4 text-center">
                  <p className="text-xs text-slate-400">الرصيد بالزريبة</p>
                  <p className="mt-1 text-2xl font-extrabold text-sky-400">{status.barn_balance}</p>
                </div>
              </div>
            </div>

            {/* Armed Mode + AI Modes Grid */}
            <div className="grid gap-4 md:grid-cols-2">
              {/* Guard Toggle */}
              <div
                className={`rounded-2xl border p-5 transition ${
                  status.armed
                    ? 'border-rose-500/30 bg-gradient-to-br from-rose-950/60 to-slate-900'
                    : 'border-white/10 bg-slate-900/80'
                }`}
              >
                <div className="flex items-start justify-between gap-3">
                  <div>
                    <h3 className="flex items-center gap-2 text-base font-extrabold text-white">
                      <ShieldAlert className={`h-5 w-5 ${status.armed ? 'text-rose-400' : 'text-slate-400'}`} />
                      {status.armed ? 'الحراسة الليلية مفعّلة' : 'الحراسة الليلية متوقفة'}
                    </h3>
                    <p className="mt-1 text-xs leading-relaxed text-slate-400">
                      عند دخول أي شخص للمنطقة المحمية، يُحفظ دليل مصوّر ويصلك إنذار فوري على الهاتف.
                    </p>
                  </div>
                </div>
                <button
                  onClick={toggleArmed}
                  className={`mt-4 w-full rounded-xl py-3 text-sm font-extrabold transition ${
                    status.armed
                      ? 'bg-rose-500 text-white hover:bg-rose-400'
                      : 'bg-emerald-500 text-slate-950 hover:bg-emerald-400'
                  }`}
                >
                  {status.armed ? 'إيقاف الحراسة مؤقتاً' : 'تفعيل الحراسة الآن'}
                </button>
              </div>

              {/* AI Accuracy Controls */}
              <div className="space-y-3 rounded-2xl border border-white/10 bg-slate-900/80 p-5">
                <h3 className="flex items-center gap-2 text-base font-extrabold text-white">
                  <Sparkles className="h-5 w-5 text-sky-400" />
                  طريقة العدّ وقوة الذكاء
                </h3>

                <label className="flex cursor-pointer items-center justify-between gap-3 rounded-xl bg-slate-950/60 p-3">
                  <div>
                    <p className="text-sm font-bold text-slate-100">العدّ النقطي (نقطة على كل خروف)</p>
                    <p className="text-[11px] text-slate-400">واضح جداً للأعداد الكبيرة بدل المربعات</p>
                  </div>
                  <input
                    type="checkbox"
                    checked={status.point_mode}
                    onChange={(e) => updateMode({ point_mode: e.target.checked })}
                    className="h-5 w-5 accent-sky-400"
                  />
                </label>

                <label className="flex cursor-pointer items-center justify-between gap-3 rounded-xl bg-slate-950/60 p-3">
                  <div>
                    <p className="text-sm font-bold text-slate-100">تقطيع الصورة للكثافة العالية (SAHI)</p>
                    <p className="text-[11px] text-slate-400">يرفع عدد الأغنام المرصودة في الزحام</p>
                  </div>
                  <input
                    type="checkbox"
                    checked={status.dense_flock_mode}
                    onChange={(e) => updateMode({ dense_flock_mode: e.target.checked })}
                    className="h-5 w-5 accent-sky-400"
                  />
                </label>

                <div>
                  <p className="mb-1.5 flex items-center gap-1.5 text-xs font-semibold text-slate-300">
                    <Cpu className="h-3.5 w-3.5 text-sky-400" /> المحرك النشط:
                  </p>
                  <div className="grid grid-cols-3 gap-2">
                    {[
                      { id: 'gpu_rtdetr', label: 'دقة قصوى RT-DETR' },
                      { id: 'gpu_yolo11m', label: 'سريع YOLO11m' },
                      { id: 'onnx_cpu', label: 'خفيف CPU' },
                    ].map((b) => (
                      <button
                        key={b.id}
                        onClick={() => updateMode({ detector_backend: b.id })}
                        className={`rounded-xl px-2 py-2 text-xs font-bold transition ${
                          status.detector_backend === b.id
                            ? 'bg-sky-500 text-slate-950'
                            : 'bg-slate-800 text-slate-300 hover:bg-slate-700'
                        }`}
                      >
                        {b.label}
                      </button>
                    ))}
                  </div>
                </div>
              </div>
            </div>
          </div>
        )}

        {/* TAB 2: CAMERA & INTERACTIVE ZONES */}
        {tab === 'camera' && config && (
          <div className="space-y-4 rounded-3xl border border-white/10 bg-slate-900/70 p-4">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div>
                <h2 className="text-base font-extrabold text-white">
                  البث المباشر — المرصود: <span className="text-sky-400">{status.live_sheep}</span> رأس
                </h2>
                <p className="text-xs text-slate-400">
                  يمكنك رسم خط البوابة أو تحديد المنطقة المحمية مباشرة باللمس فوق الصورة
                </p>
              </div>
              <div className="flex items-center gap-2">
                <button
                  onClick={() => updateMode({ point_mode: !status.point_mode })}
                  className="rounded-xl bg-slate-800 px-3 py-2 text-xs font-bold text-sky-300 hover:bg-slate-700"
                >
                  {status.point_mode ? 'نقطي ●' : 'مربعات ▢'}
                </button>
                <button
                  onClick={() => setStreamKey(Date.now())}
                  className="rounded-xl bg-slate-800 px-3 py-2 text-xs font-bold text-slate-200 hover:bg-slate-700"
                >
                  تحديث البث
                </button>
              </div>
            </div>

            <ZoneEditor
              config={config}
              streamUrl={`/api/stream?t=${streamKey}`}
              onSaveZones={saveZones}
            />

            <div className="rounded-2xl bg-slate-950/60 p-3">
              <div className="flex items-center justify-between text-xs">
                <span className="font-bold text-slate-300">
                  قص الجزء العلوي (لتجاهل السماء أو السقف): {Math.round((status.roi_y_min || 0) * 100)}%
                </span>
                <span className="text-slate-400">0% إلى 60%</span>
              </div>
              <input
                type="range"
                min="0"
                max="0.6"
                step="0.02"
                value={status.roi_y_min || 0}
                onChange={(e) => updateMode({ roi_y_min: Number(e.target.value) })}
                className="mt-2 w-full accent-sky-400"
              />
            </div>
          </div>
        )}

        {/* TAB 3: ALERTS */}
        {tab === 'alerts' && (
          <div className="space-y-4">
            <div className="flex flex-wrap gap-2">
              {[
                { id: 'ALL', label: 'الكل' },
                { id: 'THIEF', label: 'إنذارات السرقة 🚨' },
                { id: 'SHEEP', label: 'حركة الغنم 🐑' },
              ].map((f) => (
                <button
                  key={f.id}
                  onClick={() => setEventFilter(f.id)}
                  className={`rounded-xl px-4 py-2 text-xs font-bold transition ${
                    eventFilter === f.id
                      ? 'bg-sky-500 text-slate-950'
                      : 'bg-slate-800 text-slate-300 hover:bg-slate-700'
                  }`}
                >
                  {f.label}
                </button>
              ))}
            </div>

            {filteredEvents.length === 0 ? (
              <div className="rounded-2xl border border-white/10 bg-slate-900/60 p-10 text-center text-sm text-slate-400">
                لا توجد أحداث مسجلة في هذا القسم بعد
              </div>
            ) : (
              <div className="grid gap-3 md:grid-cols-2">
                {filteredEvents.map((ev) => {
                  const isThief = ev.event_type === 'thief_alert'
                  return (
                    <div
                      key={ev.id}
                      className={`rounded-2xl border p-4 ${
                        isThief ? 'border-rose-500/40 bg-rose-950/30' : 'border-white/10 bg-slate-900/80'
                      }`}
                    >
                      <p className="text-sm font-bold text-white">{ev.message}</p>
                      <p className="mt-1 text-xs text-slate-400">
                        {new Date(ev.created_at * 1000).toLocaleString('ar-DZ')}
                      </p>
                      {ev.snapshot_filename && (
                        <img
                          src={`/api/snapshots/${ev.snapshot_filename}`}
                          loading="lazy"
                          onClick={() => setZoomedImg(`/api/snapshots/${ev.snapshot_filename}`)}
                          alt="لقطة"
                          className="mt-3 h-48 w-full cursor-zoom-in rounded-xl object-cover"
                        />
                      )}
                    </div>
                  )
                })}
              </div>
            )}
          </div>
        )}

        {/* TAB 4: ALGERIA CAMERA WIZARD */}
        {tab === 'setup' && (
          <div className="grid gap-4 md:grid-cols-2">
            <div className="space-y-4 rounded-3xl border border-white/10 bg-slate-900/80 p-5">
              <div>
                <h2 className="text-base font-extrabold text-white">معالج ربط الكاميرات (الجزائر 🇩🇿)</h2>
                <p className="mt-0.5 text-xs text-slate-400">
                  اختر نوع الكاميرا ليتم بناء رابط البث واختباره تلقائياً
                </p>
              </div>

              <div className="flex flex-wrap gap-2">
                {presets.map((p) => (
                  <button
                    key={p.id}
                    onClick={() => {
                      setBrand(p.id)
                      setCamPort(p.default_port)
                      setCamUser(p.default_user)
                    }}
                    className={`rounded-xl px-3 py-2 text-xs font-bold transition ${
                      brand === p.id
                        ? 'bg-sky-500 text-slate-950'
                        : 'bg-slate-800 text-slate-300 hover:bg-slate-700'
                    }`}
                  >
                    {p.name.split(' (')[0]}
                  </button>
                ))}
              </div>

              {activePreset && (
                <div className="whitespace-pre-line rounded-2xl border border-sky-500/20 bg-slate-950/80 p-3.5 text-xs leading-relaxed text-sky-200">
                  {activePreset.guide_ar}
                </div>
              )}

              <div className="grid grid-cols-3 gap-2">
                <div className="col-span-2">
                  <label className="mb-1 block text-xs text-slate-400">عنوان IP الكاميرا</label>
                  <input
                    value={camIp}
                    onChange={(e) => setCamIp(e.target.value)}
                    className="w-full rounded-xl border border-white/10 bg-slate-950 px-3 py-2.5 text-sm text-white outline-none focus:border-sky-400"
                    placeholder="192.168.1.64"
                  />
                </div>
                <div>
                  <label className="mb-1 block text-xs text-slate-400">المنفذ</label>
                  <input
                    type="number"
                    value={camPort}
                    onChange={(e) => setCamPort(e.target.value)}
                    className="w-full rounded-xl border border-white/10 bg-slate-950 px-3 py-2.5 text-sm text-white outline-none focus:border-sky-400"
                  />
                </div>
              </div>

              {brand !== 'ip_webcam' && (
                <div className="grid grid-cols-2 gap-2">
                  <div>
                    <label className="mb-1 block text-xs text-slate-400">اسم المستخدم</label>
                    <input
                      value={camUser}
                      onChange={(e) => setCamUser(e.target.value)}
                      className="w-full rounded-xl border border-white/10 bg-slate-950 px-3 py-2.5 text-sm text-white outline-none focus:border-sky-400"
                    />
                  </div>
                  <div>
                    <label className="mb-1 block text-xs text-slate-400">كلمة المرور / الرمز</label>
                    <input
                      type="password"
                      value={camPass}
                      onChange={(e) => setCamPass(e.target.value)}
                      className="w-full rounded-xl border border-white/10 bg-slate-950 px-3 py-2.5 text-sm text-white outline-none focus:border-sky-400"
                    />
                  </div>
                </div>
              )}

              <div className="flex flex-wrap items-center gap-2">
                {activePreset?.needs_channel && (
                  <div className="w-24">
                    <label className="mb-1 block text-xs text-slate-400">القناة</label>
                    <input
                      type="number"
                      min="1"
                      value={camChannel}
                      onChange={(e) => setCamChannel(e.target.value)}
                      className="w-full rounded-xl border border-white/10 bg-slate-950 px-3 py-2 text-sm text-white"
                    />
                  </div>
                )}
                <button
                  onClick={() => setCamQuality('main')}
                  className={`rounded-xl px-3 py-2 text-xs font-bold ${
                    camQuality === 'main' ? 'bg-emerald-500 text-slate-950' : 'bg-slate-800 text-slate-300'
                  }`}
                >
                  جودة عالية (للعدّ)
                </button>
                <button
                  onClick={() => setCamQuality('sub')}
                  className={`rounded-xl px-3 py-2 text-xs font-bold ${
                    camQuality === 'sub' ? 'bg-emerald-500 text-slate-950' : 'bg-slate-800 text-slate-300'
                  }`}
                >
                  خفيفة (Sub)
                </button>
              </div>

              <div className="grid grid-cols-2 gap-2">
                <div>
                  <label className="mb-1 block text-xs text-slate-400">اسم الكاميرا</label>
                  <input
                    value={camName}
                    onChange={(e) => setCamName(e.target.value)}
                    className="w-full rounded-xl border border-white/10 bg-slate-950 px-3 py-2 text-sm text-white"
                    placeholder="كاميرا القطيع"
                  />
                </div>
                <div>
                  <label className="mb-1 block text-xs text-slate-400">الهدف</label>
                  <div className="flex gap-1.5">
                    <button
                      onClick={() => setCreateNewCam(true)}
                      className={`flex-1 rounded-xl px-2 py-2 text-xs font-bold ${
                        createNewCam ? 'bg-sky-500 text-slate-950' : 'bg-slate-800 text-slate-300'
                      }`}
                    >
                      + جديدة
                    </button>
                    <button
                      onClick={() => setCreateNewCam(false)}
                      className={`flex-1 rounded-xl px-2 py-2 text-xs font-bold ${
                        !createNewCam ? 'bg-sky-500 text-slate-950' : 'bg-slate-800 text-slate-300'
                      }`}
                    >
                      الأساسية
                    </button>
                  </div>
                </div>
              </div>

              <div>
                <label className="mb-1 block text-xs text-slate-400">دور الكاميرا</label>
                <div className="grid grid-cols-3 gap-2">
                  {[
                    { id: 'count', label: 'عدّ فقط (طلب)' },
                    { id: 'thief', label: 'سرقة فقط (24/7)' },
                    { id: 'both', label: 'كلاهما' },
                  ].map((r) => (
                    <button
                      key={r.id}
                      onClick={() => setCamRole(r.id)}
                      className={`rounded-xl px-2 py-2 text-xs font-bold ${
                        camRole === r.id ? 'bg-emerald-500 text-slate-950' : 'bg-slate-800 text-slate-300'
                      }`}
                    >
                      {r.label}
                    </button>
                  ))}
                </div>
              </div>

              <button
                onClick={handleTestCamera}
                disabled={testingCam}
                className="w-full rounded-xl bg-sky-400 py-3 text-sm font-extrabold text-slate-950 transition hover:bg-sky-300 disabled:opacity-50"
              >
                {testingCam ? 'جاري فحص الاتصال بالكاميرا...' : 'اختبار الكاميرا والربط الآن'}
              </button>

              {camTestResult && (
                <div
                  className={`rounded-2xl border p-3 text-xs ${
                    camTestResult.ok
                      ? 'border-emerald-500/40 bg-emerald-950/50 text-emerald-200'
                      : 'border-rose-500/40 bg-rose-950/50 text-rose-200'
                  }`}
                >
                  <p className="flex items-center gap-1.5 font-bold">
                    <CheckCircle2 className="h-4 w-4" />
                    {camTestResult.message}
                  </p>
                  {camTestResult.url && <p className="mt-1 break-all opacity-80">{camTestResult.url}</p>}
                </div>
              )}
            </div>

            {/* Manual source / Video upload / Internet Alerts */}
            <div className="space-y-4 rounded-3xl border border-white/10 bg-slate-900/80 p-5">
              <h2 className="text-base font-extrabold text-white">تجربة فيديو أو رابط مخصص</h2>

              <label className="flex cursor-pointer flex-col items-center justify-center gap-2 rounded-2xl border-2 border-dashed border-sky-400/30 bg-slate-950/60 p-5 text-center transition hover:border-sky-400/60">
                <Upload className="h-6 w-6 text-sky-400" />
                <span className="text-sm font-bold text-slate-200">اضغط لرفع فيديو أو صورة من جهازك للتجربة</span>
                <input type="file" accept="video/*,image/*" onChange={handleUploadVideo} className="hidden" />
              </label>

              <div>
                <label className="mb-1 block text-xs text-slate-400">مسار ملف أو رابط RTSP/HTTP</label>
                <input
                  value={manualSource}
                  onChange={(e) => setManualSource(e.target.value)}
                  className="w-full rounded-xl border border-white/10 bg-slate-950 px-3 py-2.5 text-sm text-white outline-none focus:border-sky-400"
                />
              </div>

              <div>
                <label className="mb-1 block text-xs text-slate-400">رابط تنبيهات الإنترنت (ntfy.sh اختياري)</label>
                <input
                  value={ntfyUrl}
                  onChange={(e) => setNtfyUrl(e.target.value)}
                  placeholder="https://ntfy.sh/my_farm_dz"
                  className="w-full rounded-xl border border-white/10 bg-slate-950 px-3 py-2.5 text-sm text-white outline-none focus:border-sky-400"
                />
              </div>

              <button
                onClick={handleManualSave}
                className="w-full rounded-xl bg-slate-800 py-3 text-sm font-bold text-white transition hover:bg-slate-700"
              >
                حفظ وتشغيل المصدر
              </button>
            </div>
          </div>
        )}
      </main>

      {/* Mobile Bottom Navigation */}
      <nav className="fixed right-0 bottom-0 left-0 z-40 border-t border-white/10 bg-[#0d1526]/95 px-2 py-2 backdrop-blur-md md:hidden">
        <div className="grid grid-cols-4 gap-1">
          {navItems.map(({ id, label, icon: Icon }) => {
            const active = tab === id
            return (
              <button
                key={id}
                onClick={() => setTab(id)}
                className={`flex flex-col items-center gap-1 rounded-xl py-1.5 text-[11px] font-bold transition ${
                  active ? 'bg-sky-500/15 text-sky-400' : 'text-slate-400'
                }`}
              >
                <Icon className="h-5 w-5" />
                <span>{label}</span>
              </button>
            )
          })}
        </div>
      </nav>
    </div>
  )
}
