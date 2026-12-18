import React from 'react';
import { formatCompactIsk, formatDay } from '../../market/interHub';

const WIDTH = 1000;
const HEIGHT = 260;
const LEFT = 70;
const BOTTOM = 30;
const PLOT_WIDTH = WIDTH - LEFT - 10;
const PLOT_HEIGHT = HEIGHT - BOTTOM - 10;

// Buy prices dashed, sell prices solid; the From hub blue, the To hub orange (told apart by
// lightness too, not hue alone).
export const SERIES = [
  { key: 'fromBuyPrice', hub: 'from', side: 'buy', color: '#8ab4ff', dashed: true },
  { key: 'fromSellPrice', hub: 'from', side: 'sell', color: '#3d6bff', dashed: false },
  { key: 'toBuyPrice', hub: 'to', side: 'buy', color: '#ffc98a', dashed: true },
  { key: 'toSellPrice', hub: 'to', side: 'sell', color: '#e8700f', dashed: false },
];

// Splits a series into runs of consecutive days that have a price, so a missing day leaves a gap
// instead of a line drawn across it.
function segments(points, key, x, y) {
  const runs = [];
  let current = [];
  points.forEach((point, index) => {
    const value = point[key];
    if (value === null || value === undefined) {
      if (current.length) runs.push(current);
      current = [];
    } else {
      current.push(`${x(index).toFixed(1)},${y(value).toFixed(1)}`);
    }
  });
  if (current.length) runs.push(current);
  return runs;
}

// eve-037: the route's four best prices per day. Plain SVG, like the project's other charts.
function InterHubChart({ points, fromName, toName }) {
  const values = points.flatMap((point) => SERIES.map((series) => point[series.key])).filter((value) => value != null);
  if (values.length === 0) {
    return <p className="inter-hub__chart-note">No prices recorded for this route in this period.</p>;
  }
  const min = Math.min(...values);
  const max = Math.max(...values);
  const pad = (max - min) * 0.08 || Math.abs(max) * 0.05 || 1;
  const low = min - pad;
  const high = max + pad;
  const x = (index) => LEFT + (points.length > 1 ? (index / (points.length - 1)) * PLOT_WIDTH : PLOT_WIDTH / 2);
  const y = (value) => 10 + ((high - value) / (high - low)) * PLOT_HEIGHT;
  const ticks = [0, 1, 2, 3, 4].map((step) => low + ((high - low) * step) / 4);
  const labelIndexes = Array.from(new Set([0, Math.floor((points.length - 1) / 2), points.length - 1]));
  const names = { from: fromName, to: toName };
  const description = SERIES.map((series) => {
    const last = [...points].reverse().find((point) => point[series.key] != null);
    return `${names[series.hub]} ${series.side} ${last ? formatCompactIsk(last[series.key]) : 'none'}`;
  }).join(', ');

  return (
    <svg
      className="inter-hub__chart"
      viewBox={`0 0 ${WIDTH} ${HEIGHT}`}
      role="img"
      aria-label={`Prices over ${points.length} days; latest: ${description}`}
    >
      {ticks.map((tick) => (
        <g key={tick}>
          <line x1={LEFT} x2={WIDTH - 10} y1={y(tick)} y2={y(tick)} stroke="#1d2147" />
          <text x={LEFT - 8} y={y(tick) + 4} fill="#9aa3c7" fontSize="12" textAnchor="end">
            {formatCompactIsk(tick)}
          </text>
        </g>
      ))}
      {labelIndexes.map((index) => (
        <text
          key={index}
          x={x(index)}
          y={HEIGHT - 8}
          fill="#9aa3c7"
          fontSize="12"
          textAnchor={points.length === 1 ? 'middle' : index === 0 ? 'start' : index === points.length - 1 ? 'end' : 'middle'}
        >
          {formatDay(points[index].date)}
        </text>
      ))}
      {SERIES.map((series) =>
        segments(points, series.key, x, y).map((run, runIndex) =>
          run.length === 1 ? (
            <circle
              key={`${series.key}-${runIndex}`}
              cx={run[0].split(',')[0]}
              cy={run[0].split(',')[1]}
              r="4"
              fill={series.color}
            />
          ) : (
            <polyline
              key={`${series.key}-${runIndex}`}
              points={run.join(' ')}
              fill="none"
              stroke={series.color}
              strokeWidth="2.5"
              strokeDasharray={series.dashed ? '7 4' : undefined}
            />
          ),
        ),
      )}
    </svg>
  );
}

export default InterHubChart;
