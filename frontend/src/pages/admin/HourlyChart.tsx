import { useState } from 'react';
import type { AdminOverview } from '../../api';

type Bucket = AdminOverview['hourly'][number];

// Geometry (SVG user units). Bars are capped at 20 (spec: <= 24px) and sit on one shared baseline.
const W = 720, H = 240, M = { l: 44, r: 12, t: 20, b: 28 };
const PW = W - M.l - M.r, PH = H - M.t - M.b;
const BAR = 20, GAP = 2, MIN_SEG = 3;

const hourLabel = (iso: string) => new Date(iso).toLocaleTimeString('en-IN', { hour: '2-digit', minute: '2-digit', hour12: false });
const rangeLabel = (iso: string) =>
  new Date(iso).toLocaleString('en-IN', { weekday: 'short', day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit', hour12: false });

/** A "nice" axis maximum and tick step (1, 2, 5 x 10^n) with at most ~4 intervals. */
function niceScale(max: number): { top: number; step: number } {
  if (max <= 0) return { top: 4, step: 1 };
  const raw = max / 4;
  const pow = Math.pow(10, Math.floor(Math.log10(raw)));
  const step = [1, 2, 5, 10].map((m) => m * pow).find((s) => s >= raw) ?? pow * 10;
  return { top: Math.ceil(max / step) * step, step };
}

/** Rectangle with the top corners rounded to r (the data end) and a square bottom (the baseline end). */
function roundedTop(x: number, y: number, w: number, h: number, r: number): string {
  const rr = Math.min(r, w / 2, h);
  return `M${x},${y + h} L${x},${y + rr} Q${x},${y} ${x + rr},${y} L${x + w - rr},${y} Q${x + w},${y} ${x + w},${y + rr} L${x + w},${y + h} Z`;
}

export default function HourlyChart({ data }: { data: Bucket[] }) {
  const [hover, setHover] = useState<number | null>(null);
  const [table, setTable] = useState(false);

  const totals = data.map((d) => d.imps + d.neft);
  const peak = Math.max(0, ...totals);
  const { top, step } = niceScale(peak);
  const slot = PW / Math.max(data.length, 1);
  const y = (v: number) => M.t + PH - (v / top) * PH;
  const ticks = Array.from({ length: Math.round(top / step) + 1 }, (_, i) => i * step);
  const peakIdx = peak > 0 ? totals.indexOf(peak) : -1;
  const sum = (k: 'imps' | 'neft') => data.reduce((s, d) => s + d[k], 0);

  return (
    <div className="viz-root">
      <div className="viz-head">
        <div>
          <h3>Transfers per hour</h3>
          <p className="muted small">Last 24 hours · {sum('imps') + sum('neft')} transfers</p>
        </div>
        <div className="viz-legend" aria-label="Legend">
          <span><i className="swatch s1" />IMPS <b>{sum('imps')}</b></span>
          <span><i className="swatch s2" />NEFT <b>{sum('neft')}</b></span>
          <button className="linklike" onClick={() => setTable((t) => !t)}>{table ? 'View as chart' : 'View as table'}</button>
        </div>
      </div>

      {table ? (
        <div className="table-wrap viz-table">
          <table>
            <thead><tr><th>Hour</th><th className="num">IMPS</th><th className="num">NEFT</th><th className="num">Total</th></tr></thead>
            <tbody>
              {[...data].reverse().map((d) => (
                <tr key={d.hour}><td>{rangeLabel(d.hour)}</td><td className="num">{d.imps}</td><td className="num">{d.neft}</td><td className="num">{d.imps + d.neft}</td></tr>
              ))}
            </tbody>
          </table>
        </div>
      ) : peak === 0 ? (
        <p className="muted viz-empty">No transfers in the last 24 hours.</p>
      ) : (
        <div className="viz-plot">
          <svg viewBox={`0 0 ${W} ${H}`} role="img"
               aria-label={`Stacked columns of IMPS and NEFT transfers per hour over the last 24 hours. Busiest hour: ${peak} transfers.`}
               onPointerLeave={() => setHover(null)}>
            {ticks.map((t) => (
              <g key={t}>
                <line x1={M.l} x2={W - M.r} y1={y(t)} y2={y(t)} className={t === 0 ? 'viz-axis' : 'viz-grid'} />
                <text x={M.l - 8} y={y(t) + 4} textAnchor="end" className="viz-tick">{t}</text>
              </g>
            ))}

            {data.map((d, i) => {
              const cx = M.l + slot * i + slot / 2;
              const x = cx - BAR / 2;
              const base = y(0);
              const impsH = d.imps > 0 ? Math.max(MIN_SEG, (d.imps / top) * PH) : 0;
              const neftH = d.neft > 0 ? Math.max(MIN_SEG, (d.neft / top) * PH) : 0;
              const neftY = base - impsH - neftH - (impsH > 0 && neftH > 0 ? GAP : 0);
              return (
                <g key={d.hour} opacity={hover === null || hover === i ? 1 : 0.55}>
                  {impsH > 0 && (neftH > 0
                    ? <rect x={x} y={base - impsH} width={BAR} height={impsH} className="viz-s1" />
                    : <path d={roundedTop(x, base - impsH, BAR, impsH, 4)} className="viz-s1" />)}
                  {neftH > 0 && <path d={roundedTop(x, neftY, BAR, neftH, 4)} className="viz-s2" />}
                  {i === peakIdx && (
                    <text x={cx} y={neftY - 6} textAnchor="middle" className="viz-value">{peak}</text>
                  )}
                  {i % 4 === 0 && <text x={cx} y={H - 8} textAnchor="middle" className="viz-tick">{hourLabel(d.hour)}</text>}
                  {/* hit target = the whole slot column (much larger than the mark), also reachable by keyboard */}
                  <rect x={M.l + slot * i} y={M.t} width={slot} height={PH} fill="transparent" tabIndex={0}
                        aria-label={`${rangeLabel(d.hour)}: ${d.imps} IMPS, ${d.neft} NEFT`}
                        onPointerMove={() => setHover(i)} onFocus={() => setHover(i)} onBlur={() => setHover(null)}
                        className="viz-hit" />
                </g>
              );
            })}
          </svg>

          {hover !== null && (
            <div className="viz-tip" style={{ left: `${((M.l + slot * hover + slot / 2) / W) * 100}%` }} role="status">
              <div className="viz-tip-title">{rangeLabel(data[hover].hour)}</div>
              <div className="viz-tip-row"><i className="key k1" /><b>{data[hover].imps}</b><span>IMPS</span></div>
              <div className="viz-tip-row"><i className="key k2" /><b>{data[hover].neft}</b><span>NEFT</span></div>
            </div>
          )}
        </div>
      )}
    </div>
  );
}
