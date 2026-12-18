import React from 'react';
import { formatInteger, formatIsk } from '../../market/orderBook';

const WIDTH = 800;
const HEIGHT = 240;
const PRICE_TOP = 16;
const PRICE_HEIGHT = 150;
const VOLUME_HEIGHT = 56;

// Daily average price as a line, daily volume as bars along the bottom (eve-035). Plain SVG -
// the project has no chart library, same as ItemDetailPage's history chart.
function PriceHistoryChart({ points }) {
  if (points.length === 0) {
    return <p className="market-chart__empty">No trades recorded for this item in this region.</p>;
  }
  const averages = points.map((point) => point.average);
  const high = Math.max(...points.map((point) => point.highest));
  const low = Math.min(...points.map((point) => point.lowest));
  const priceRange = high - low || 1;
  const maxVolume = Math.max(...points.map((point) => point.volume)) || 1;
  const step = points.length > 1 ? WIDTH / (points.length - 1) : 0;
  const barWidth = Math.max(1, (WIDTH / points.length) * 0.7);

  const linePoints = averages
    .map((average, index) => `${(index * step).toFixed(1)},${(PRICE_TOP + ((high - average) / priceRange) * PRICE_HEIGHT).toFixed(1)}`)
    .join(' ');
  const volumePath = points
    .map((point, index) => {
      const x = Math.min(WIDTH - barWidth, Math.max(0, index * step - barWidth / 2));
      const barHeight = (point.volume / maxVolume) * VOLUME_HEIGHT;
      return `M${x.toFixed(1)} ${HEIGHT}h${barWidth.toFixed(1)}v-${barHeight.toFixed(1)}h-${barWidth.toFixed(1)}z`;
    })
    .join('');
  const last = points[points.length - 1];

  return (
    <figure className="market-chart">
      <figcaption className="market-chart__caption">
        <span>
          Latest average <strong>{formatIsk(last.average)} ISK</strong> · volume {formatInteger(last.volume)}
        </span>
        <span>
          High {formatIsk(high)} · Low {formatIsk(low)}
        </span>
      </figcaption>
      <svg
        className="market-chart__svg"
        viewBox={`0 0 ${WIDTH} ${HEIGHT}`}
        preserveAspectRatio="none"
        role="img"
        aria-label={`Average price over ${points.length} days, from ${formatIsk(averages[0])} to ${formatIsk(last.average)} ISK`}
      >
        <path d={`M0 ${PRICE_TOP}H${WIDTH}M0 ${PRICE_TOP + PRICE_HEIGHT / 2}H${WIDTH}M0 ${PRICE_TOP + PRICE_HEIGHT}H${WIDTH}`} className="market-chart__grid" />
        <path d={volumePath} className="market-chart__volume" />
        <polyline points={linePoints} className="market-chart__line" vectorEffect="non-scaling-stroke" />
      </svg>
      <div className="market-chart__axis">
        <span>{points[0].date}</span>
        <span>Bars: daily volume</span>
        <span>{last.date}</span>
      </div>
    </figure>
  );
}

export default PriceHistoryChart;
