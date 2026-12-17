import { bestPrices, formatExpiresIn, formatInteger, formatIsk, formatRange } from './orderBook';

describe('formatExpiresIn', () => {
  const now = Date.parse('2026-12-16T12:00:00Z');

  test('days and hours left until issued + duration days', () => {
    expect(formatExpiresIn('2026-12-10T09:00:00Z', 90, now)).toBe('83d 21h');
    expect(formatExpiresIn('2026-12-16T11:00:00Z', 1, now)).toBe('0d 23h');
  });

  test('an order past its end reads Expired', () => {
    expect(formatExpiresIn('2026-01-01T00:00:00Z', 90, now)).toBe('Expired');
  });
});

describe('formatRange', () => {
  test('words are capitalised, jump counts get a unit', () => {
    expect(formatRange('station')).toBe('Station');
    expect(formatRange('region')).toBe('Region');
    expect(formatRange('solarsystem')).toBe('Solarsystem');
    expect(formatRange('1')).toBe('1 Jump');
    expect(formatRange('5')).toBe('5 Jumps');
  });
});

describe('number formatting', () => {
  test('ISK with 2 decimals and thousands separators; integers without decimals', () => {
    expect(formatIsk(1234567.891)).toBe('1,234,567.89');
    expect(formatInteger(6203771528)).toBe('6,203,771,528');
  });
});

describe('bestPrices', () => {
  test('uses only orders at the hub station', () => {
    const book = {
      sellOrders: [
        { price: 4.0, atHubStation: false },
        { price: 5.0, atHubStation: true },
        { price: 6.0, atHubStation: true },
      ],
      buyOrders: [
        { price: 4.5, atHubStation: false },
        { price: 4.0, atHubStation: true },
      ],
    };
    expect(bestPrices(book)).toEqual({ bestSell: 5.0, bestBuy: 4.0, spreadPercent: 20 });
  });

  test('a side with no hub-station orders is null, and so is the spread', () => {
    expect(bestPrices({ sellOrders: [], buyOrders: [{ price: 1, atHubStation: true }] })).toEqual({
      bestSell: null,
      bestBuy: 1,
      spreadPercent: null,
    });
  });
});
