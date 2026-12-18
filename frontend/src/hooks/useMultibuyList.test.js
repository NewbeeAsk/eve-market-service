import { act, renderHook } from '@testing-library/react';
import { formatMultibuyList, MULTIBUY_STORAGE_KEY, useMultibuyList } from './useMultibuyList';

describe('formatMultibuyList', () => {
  test('formats one "Name xQuantity" line per item, in list order, for EVE\'s Multibuy import', () => {
    expect(
      formatMultibuyList([
        { typeId: 34, name: 'Tritanium', quantity: 100 },
        { typeId: 98278, name: 'Cryostorm Mapper', quantity: 1 },
      ])
    ).toBe('Tritanium x100\nCryostorm Mapper x1');
  });

  test('an empty list formats to an empty string', () => {
    expect(formatMultibuyList([])).toBe('');
  });
});

describe('useMultibuyList', () => {
  afterEach(() => {
    window.localStorage.clear();
  });

  test('starts empty when nothing is stored', () => {
    const { result } = renderHook(() => useMultibuyList());
    expect(result.current.items).toEqual([]);
  });

  test('addItem appends a new item with quantity 1', () => {
    const { result } = renderHook(() => useMultibuyList());

    act(() => result.current.addItem({ typeId: 34, name: 'Tritanium' }));

    expect(result.current.items).toEqual([{ typeId: 34, name: 'Tritanium', quantity: 1 }]);
  });

  test('adding an item already in the list increments its quantity instead of duplicating it', () => {
    const { result } = renderHook(() => useMultibuyList());

    act(() => result.current.addItem({ typeId: 34, name: 'Tritanium' }));
    act(() => result.current.addItem({ typeId: 35, name: 'Pyerite' }));
    act(() => result.current.addItem({ typeId: 34, name: 'Tritanium' }));

    expect(result.current.items).toEqual([
      { typeId: 34, name: 'Tritanium', quantity: 2 },
      { typeId: 35, name: 'Pyerite', quantity: 1 },
    ]);
  });

  test('setQuantity changes one item\'s quantity', () => {
    const { result } = renderHook(() => useMultibuyList());
    act(() => result.current.addItem({ typeId: 34, name: 'Tritanium' }));

    act(() => result.current.setQuantity(34, 250));

    expect(result.current.items).toEqual([{ typeId: 34, name: 'Tritanium', quantity: 250 }]);
  });

  test('setQuantity ignores values that are not a whole number of at least 1', () => {
    const { result } = renderHook(() => useMultibuyList());
    act(() => result.current.addItem({ typeId: 34, name: 'Tritanium' }));

    act(() => result.current.setQuantity(34, 0));
    act(() => result.current.setQuantity(34, -5));
    act(() => result.current.setQuantity(34, 2.5));
    act(() => result.current.setQuantity(34, NaN));

    expect(result.current.items[0].quantity).toBe(1);
  });

  test('removeItem and clear remove one item / every item', () => {
    const { result } = renderHook(() => useMultibuyList());
    act(() => result.current.addItem({ typeId: 34, name: 'Tritanium' }));
    act(() => result.current.addItem({ typeId: 35, name: 'Pyerite' }));

    act(() => result.current.removeItem(34));
    expect(result.current.items).toEqual([{ typeId: 35, name: 'Pyerite', quantity: 1 }]);

    act(() => result.current.clear());
    expect(result.current.items).toEqual([]);
  });

  test('the list is saved to localStorage and restored by a fresh mount (survives a page reload)', () => {
    const first = renderHook(() => useMultibuyList());
    act(() => first.result.current.addItem({ typeId: 34, name: 'Tritanium' }));
    act(() => first.result.current.setQuantity(34, 7));
    first.unmount();

    const second = renderHook(() => useMultibuyList());

    expect(second.result.current.items).toEqual([{ typeId: 34, name: 'Tritanium', quantity: 7 }]);
  });

  test('unreadable stored data starts an empty list instead of crashing the dashboard', () => {
    const warn = jest.spyOn(console, 'warn').mockImplementation(() => {});
    window.localStorage.setItem(MULTIBUY_STORAGE_KEY, '{not json');

    const { result } = renderHook(() => useMultibuyList());

    expect(result.current.items).toEqual([]);
    expect(warn).toHaveBeenCalled();
    warn.mockRestore();
  });
});
