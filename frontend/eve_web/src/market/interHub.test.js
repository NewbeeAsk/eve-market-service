import {
  buildListSearchParams,
  buildTradesQuery,
  formatCompactIsk,
  formatDataTime,
  formatDay,
  formatPercent,
  parseListState,
  profitTone,
  routeQuery,
} from './interHub';

describe('interHub helpers', () => {
  test('formatCompactIsk shortens large ISK amounts and shows a dash for no price', () => {
    expect(formatCompactIsk(57.5)).toBe('57.50');
    expect(formatCompactIsk(810000)).toBe('810.00K');
    expect(formatCompactIsk(683100000)).toBe('683.10M');
    expect(formatCompactIsk(8819000000)).toBe('8.82B');
    expect(formatCompactIsk(null)).toBe('—');
  });

  test('formatPercent signs the value with a real minus and one decimal', () => {
    expect(formatPercent(20.123)).toBe('+20.1%');
    expect(formatPercent(-4.48)).toBe('−4.5%');
    expect(formatPercent(0.04)).toBe('0.0%');
    expect(formatPercent(null)).toBe('—');
    expect(profitTone(3)).toBe('profit');
    expect(profitTone(-3)).toBe('loss');
    expect(profitTone(0.01)).toBe('none');
    expect(profitTone(null)).toBe('none');
  });

  test('dates are shown in UTC', () => {
    expect(formatDataTime('2026-12-16T13:34:12Z')).toBe('16 Dec 13:34');
    expect(formatDataTime(null)).toBeNull();
    expect(formatDay('2026-12-05')).toBe('5 Dec 2026');
  });

  test('a fresh page has defaults and an empty URL', () => {
    const state = parseListState(new URLSearchParams(''));
    expect(state).toMatchObject({ from: 'jita', to: 'amarr', sort: 'orderProfitPct', order: null, page: 0, hideJunk: true, q: '' });
    expect(buildListSearchParams(state).toString()).toBe('');
  });

  test('the URL keeps every non-default choice and reads it back', () => {
    const url = 'from=dodixie&to=hek&q=trit&sort=name&order=desc&orderProfitPctMin=5&toTurnoverMax=1000&hideJunk=false&page=2';
    const state = parseListState(new URLSearchParams(url));
    expect(state.filters.orderProfitPctMin).toBe('5');
    expect(state.filters.toTurnoverMax).toBe('1000');
    expect(new URLSearchParams(buildListSearchParams(state)).toString()).toBe(
      new URLSearchParams('from=dodixie&to=hek&q=trit&sort=name&order=desc&orderProfitPctMin=5&toTurnoverMax=1000&hideJunk=false&page=2').toString()
    );
  });

  test('the API query is explicit about route, sort and order', () => {
    const state = parseListState(new URLSearchParams('sort=name&instantProfitPctMin=-5'));
    const query = buildTradesQuery(state, 20);
    expect(query.get('from')).toBe('jita');
    expect(query.get('to')).toBe('amarr');
    expect(query.get('sort')).toBe('name');
    expect(query.get('order')).toBe('asc');
    expect(query.get('hideJunk')).toBe('true');
    expect(query.get('instantProfitPctMin')).toBe('-5');
    expect(query.get('size')).toBe('20');
  });

  test('routeQuery leaves default hubs out', () => {
    expect(routeQuery('jita', 'amarr')).toBe('');
    expect(routeQuery('amarr', 'jita')).toBe('?from=amarr&to=jita');
  });
});
