// Pure helpers for the Market page's order book and stats (eve-035).

const DAY_MS = 24 * 60 * 60 * 1000;
const HOUR_MS = 60 * 60 * 1000;

// "12d 5h" left until an order issued at `issued` (ISO) with `duration` days expires.
export function formatExpiresIn(issued, duration, now = Date.now()) {
  const remaining = new Date(issued).getTime() + duration * DAY_MS - now;
  if (!(remaining > 0)) {
    return 'Expired';
  }
  const days = Math.floor(remaining / DAY_MS);
  const hours = Math.floor((remaining % DAY_MS) / HOUR_MS);
  return `${days}d ${hours}h`;
}

// ESI ranges as the in-game window writes them: "station" -> "Station", "5" -> "5 Jumps".
export function formatRange(range) {
  if (/^\d+$/.test(range)) {
    return range === '1' ? '1 Jump' : `${range} Jumps`;
  }
  return range.charAt(0).toUpperCase() + range.slice(1);
}

const iskFormatter = new Intl.NumberFormat('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
const integerFormatter = new Intl.NumberFormat('en-US', { maximumFractionDigits: 0 });

export function formatIsk(value) {
  return iskFormatter.format(value);
}

export function formatInteger(value) {
  return integerFormatter.format(value);
}

// Best prices at the hub's own station (atHubStation, set by the backend). null when that side
// has no order there.
export function bestPrices(orderBook) {
  const sells = orderBook.sellOrders.filter((order) => order.atHubStation).map((order) => order.price);
  const buys = orderBook.buyOrders.filter((order) => order.atHubStation).map((order) => order.price);
  const bestSell = sells.length > 0 ? Math.min(...sells) : null;
  const bestBuy = buys.length > 0 ? Math.max(...buys) : null;
  const spreadPercent = bestSell !== null && bestBuy !== null && bestSell > 0 ? ((bestSell - bestBuy) / bestSell) * 100 : null;
  return { bestSell, bestBuy, spreadPercent };
}
