import React from 'react';
import { act, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import MultibuyList from './MultibuyList';

const TWO_ITEMS = [
  { typeId: 34, name: 'Tritanium', quantity: 100 },
  { typeId: 35, name: 'Pyerite', quantity: 1 },
];

function renderList(overrides = {}) {
  const props = {
    items: TWO_ITEMS,
    onQuantityChange: jest.fn(),
    onRemove: jest.fn(),
    onClear: jest.fn(),
    ...overrides,
  };
  render(<MultibuyList {...props} />);
  return props;
}

describe('MultibuyList', () => {
  let writeText;

  beforeEach(() => {
    writeText = jest.fn(() => Promise.resolve());
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true });
  });

  afterEach(() => {
    delete navigator.clipboard;
  });

  test('with no items it shows a hint and no copy button', () => {
    renderList({ items: [] });

    expect(screen.getByText(/use \+ on a row to add items/i)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /copy for multibuy/i })).not.toBeInTheDocument();
  });

  test('lists every item with an editable quantity', () => {
    renderList();

    expect(screen.getByText('Tritanium')).toBeInTheDocument();
    expect(screen.getByText('Pyerite')).toBeInTheDocument();
    expect(screen.getByRole('spinbutton', { name: /quantity of tritanium/i })).toHaveValue(100);
    expect(screen.getByRole('spinbutton', { name: /quantity of pyerite/i })).toHaveValue(1);
  });

  test('editing a quantity reports the new number for that item', () => {
    const { onQuantityChange } = renderList();

    userEvent.type(screen.getByRole('spinbutton', { name: /quantity of pyerite/i }), '5');

    expect(onQuantityChange).toHaveBeenLastCalledWith(35, 15);
  });

  test('the remove button removes that item, and Clear removes all', () => {
    const { onRemove, onClear } = renderList();

    userEvent.click(screen.getByRole('button', { name: /remove tritanium/i }));
    expect(onRemove).toHaveBeenCalledWith(34);

    userEvent.click(screen.getByRole('button', { name: /^clear$/i }));
    expect(onClear).toHaveBeenCalled();
  });

  test('Copy for Multibuy puts the "Name xQuantity" list on the clipboard and confirms it', async () => {
    renderList();

    userEvent.click(screen.getByRole('button', { name: /copy for multibuy/i }));

    expect(writeText).toHaveBeenCalledWith('Tritanium x100\nPyerite x1');
    expect(await screen.findByRole('status')).toHaveTextContent(/copied 2 items/i);
  });

  test('a clipboard failure is reported, not silently swallowed', async () => {
    writeText.mockImplementation(() => Promise.reject(new Error('denied')));
    renderList();

    await act(async () => {
      userEvent.click(screen.getByRole('button', { name: /copy for multibuy/i }));
    });

    expect(screen.getByRole('alert')).toHaveTextContent(/could not copy/i);
  });

  test('without the async Clipboard API (plain-http deployment) it falls back to execCommand copy', async () => {
    delete navigator.clipboard;
    document.execCommand = jest.fn(() => true);
    renderList();

    userEvent.click(screen.getByRole('button', { name: /copy for multibuy/i }));

    expect(document.execCommand).toHaveBeenCalledWith('copy');
    expect(await screen.findByRole('status')).toHaveTextContent(/copied 2 items/i);
    delete document.execCommand;
  });
});
