import { useRef, useState } from 'react'
import { Check, Eraser, GitCommitHorizontal, Pentagon } from 'lucide-react'

export default function ZoneEditor({ config, streamUrl, onSaveZones }) {
  const containerRef = useRef(null)
  const [drawMode, setDrawMode] = useState('none') // 'none' | 'gate' | 'roi'
  const [gatePoints, setGatePoints] = useState([])
  const [roiPoints, setRoiPoints] = useState(config?.roi_polygon || [])

  const currentGate =
    gatePoints.length === 2
      ? { start: gatePoints[0], end: gatePoints[1] }
      : config?.gate_line?.enabled
        ? { start: config.gate_line.start, end: config.gate_line.end }
        : null

  const handleTap = (e) => {
    if (drawMode === 'none' || !containerRef.current) return
    const rect = containerRef.current.getBoundingClientRect()
    const x = Math.max(0, Math.min(1, (e.clientX - rect.left) / rect.width))
    const y = Math.max(0, Math.min(1, (e.clientY - rect.top) / rect.height))
    const pt = { x: Number(x.toFixed(3)), y: Number(y.toFixed(3)) }

    if (drawMode === 'gate') {
      if (gatePoints.length >= 2) {
        setGatePoints([pt])
      } else {
        setGatePoints([...gatePoints, pt])
      }
    } else if (drawMode === 'roi') {
      setRoiPoints([...roiPoints, pt])
    }
  }

  const saveAll = () => {
    const nextCfg = { ...config }
    if (gatePoints.length === 2) {
      nextCfg.gate_line = {
        ...nextCfg.gate_line,
        enabled: true,
        start: gatePoints[0],
        end: gatePoints[1],
      }
    }
    nextCfg.roi_polygon = roiPoints
    onSaveZones(nextCfg)
    setDrawMode('none')
    setGatePoints([])
  }

  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex flex-wrap gap-2">
          <button
            onClick={() => {
              setDrawMode(drawMode === 'gate' ? 'none' : 'gate')
              setGatePoints([])
            }}
            className={`inline-flex items-center gap-1.5 rounded-xl px-3 py-2 text-xs font-bold transition ${
              drawMode === 'gate'
                ? 'bg-amber-400 text-slate-950'
                : 'bg-slate-800 text-slate-200 hover:bg-slate-700'
            }`}
          >
            <GitCommitHorizontal className="h-4 w-4" />
            رسم خط البوابة (نقطتان)
          </button>

          <button
            onClick={() => setDrawMode(drawMode === 'roi' ? 'none' : 'roi')}
            className={`inline-flex items-center gap-1.5 rounded-xl px-3 py-2 text-xs font-bold transition ${
              drawMode === 'roi'
                ? 'bg-rose-500 text-white'
                : 'bg-slate-800 text-slate-200 hover:bg-slate-700'
            }`}
          >
            <Pentagon className="h-4 w-4" />
            تحديد منطقة الحراسة (بالنقر)
          </button>
        </div>

        <div className="flex gap-2">
          {(roiPoints.length > 0 || gatePoints.length > 0) && (
            <button
              onClick={() => {
                setRoiPoints([])
                setGatePoints([])
                onSaveZones({
                  ...config,
                  roi_polygon: [],
                  gate_line: { ...config.gate_line, enabled: false },
                })
                setDrawMode('none')
              }}
              className="inline-flex items-center gap-1 rounded-xl bg-slate-800 px-3 py-2 text-xs font-semibold text-slate-300 hover:bg-slate-700"
            >
              <Eraser className="h-3.5 w-3.5" />
              مسح الحدود
            </button>
          )}
          {(drawMode !== 'none' || gatePoints.length === 2) && (
            <button
              onClick={saveAll}
              className="inline-flex items-center gap-1 rounded-xl bg-emerald-500 px-3 py-2 text-xs font-bold text-slate-950 hover:bg-emerald-400"
            >
              <Check className="h-4 w-4" />
              حفظ الحدود
            </button>
          )}
        </div>
      </div>

      {drawMode !== 'none' && (
        <div className="rounded-xl border border-sky-500/30 bg-sky-500/10 px-3 py-2 text-xs text-sky-200">
          {drawMode === 'gate'
            ? `انقر على نقطتين فوق باب الزريبة على الصورة لرسم خط الدخول والخروج (${gatePoints.length}/2)`
            : `انقر على زوايا الزريبة لرسم المنطقة المحمية من السارق (${roiPoints.length} نقاط)، ثم اضغط «حفظ الحدود»`}
        </div>
      )}

      <div
        ref={containerRef}
        onClick={handleTap}
        className={`relative w-full overflow-hidden rounded-2xl border border-white/10 bg-black shadow-2xl ${
          drawMode !== 'none' ? 'cursor-crosshair ring-2 ring-sky-400/60' : ''
        }`}
      >
        <img
          src={streamUrl}
          alt="البث المباشر للزريبة"
          className="block h-auto w-full select-none object-contain"
        />

        {drawMode !== 'none' && (
          <svg
            viewBox="0 0 100 100"
            preserveAspectRatio="none"
            className="pointer-events-none absolute inset-0 h-full w-full"
          >
            {roiPoints.length >= 2 && (
              <polygon
                points={roiPoints.map((p) => `${p.x * 100},${p.y * 100}`).join(' ')}
                fill="rgba(244,63,94,0.18)"
                stroke="#f43f5e"
                strokeWidth="0.6"
              />
            )}
            {roiPoints.map((p, idx) => (
              <circle key={idx} cx={p.x * 100} cy={p.y * 100} r="1.2" fill="#fb7185" />
            ))}
            {currentGate && (
              <>
                <line
                  x1={currentGate.start.x * 100}
                  y1={currentGate.start.y * 100}
                  x2={currentGate.end.x * 100}
                  y2={currentGate.end.y * 100}
                  stroke="#facc15"
                  strokeWidth="0.8"
                />
                <circle cx={currentGate.start.x * 100} cy={currentGate.start.y * 100} r="1.4" fill="#facc15" />
                <circle cx={currentGate.end.x * 100} cy={currentGate.end.y * 100} r="1.4" fill="#facc15" />
              </>
            )}
          </svg>
        )}
      </div>
    </div>
  )
}
