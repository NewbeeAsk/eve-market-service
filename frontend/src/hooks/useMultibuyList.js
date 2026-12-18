import { useCallback, useEffect, useState } from 'react';

export const MULTIBUY_STORAGE_KEY = 'eve.multibuyList';

// EVE's market Multibuy window imports a clipboard list of one item per line: the exact English
// item name, then the quantity. "Name xN" is the form pyfa and other community tools export for
// Multibuy (CCP publishes no official spec for this window; whitespace-separated "Name N" is also
// reported to work). Item names come from ESI, so they are already the English names it expects.
export function formatMultibuyList(items) {
  return items.map((item) => `${item.name} x${item.quantity}`).join('\n');
}

function isValidQuantity(quantity) {
  return Number.isInteger(quantity) && quantity >= 1;
}

function isValidItem(item) {
  return (
    item !== null &&
    typeof item === 'object' &&
    Number.isInteger(item.typeId) &&
    typeof item.name === 'string' &&
    isValidQuantity(item.quantity)
  );
}

function readStoredItems() {
  const raw = window.localStorage.getItem(MULTIBUY_STORAGE_KEY);
  if (raw === null) {
    return [];
  }
  try {
    const parsed = JSON.parse(raw);
    if (Array.isArray(parsed) && parsed.every(isValidItem)) {
      return parsed;
    }
    console.warn(`Ignoring malformed Multibuy list in localStorage["${MULTIBUY_STORAGE_KEY}"]`);
  } catch (error) {
    console.warn(`Ignoring unreadable Multibuy list in localStorage["${MULTIBUY_STORAGE_KEY}"]`, error);
  }
  return [];
}

// A browser-local shopping list for EVE's Multibuy window: no backend involved, persisted in
// localStorage so it survives reloads and navigating to an item page and back.
export function useMultibuyList() {
  const [items, setItems] = useState(readStoredItems);

  useEffect(() => {
    window.localStorage.setItem(MULTIBUY_STORAGE_KEY, JSON.stringify(items));
  }, [items]);

  // Adding an item that is already listed bumps its quantity rather than adding a second line -
  // Multibuy would otherwise show the same item twice.
  const addItem = useCallback(({ typeId, name }) => {
    setItems((current) => {
      if (current.some((item) => item.typeId === typeId)) {
        return current.map((item) => (item.typeId === typeId ? { ...item, quantity: item.quantity + 1 } : item));
      }
      return [...current, { typeId, name, quantity: 1 }];
    });
  }, []);

  const setQuantity = useCallback((typeId, quantity) => {
    if (!isValidQuantity(quantity)) {
      return;
    }
    setItems((current) => current.map((item) => (item.typeId === typeId ? { ...item, quantity } : item)));
  }, []);

  const removeItem = useCallback((typeId) => {
    setItems((current) => current.filter((item) => item.typeId !== typeId));
  }, []);

  const clear = useCallback(() => setItems([]), []);

  return { items, addItem, setQuantity, removeItem, clear };
}
