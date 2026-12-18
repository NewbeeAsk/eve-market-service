import { indexMarketTree, MAX_SEARCH_RESULTS, searchItems } from './marketTree';

const TREE = [
  {
    id: 475,
    name: 'Manufacture & Research',
    children: [
      {
        id: 1857,
        name: 'Minerals',
        children: [],
        items: [
          { typeId: 35, name: 'Pyerite' },
          { typeId: 34, name: 'Tritanium' },
        ],
      },
    ],
    items: [],
  },
  {
    id: 4,
    name: 'Ships',
    children: [{ id: 61, name: 'Caldari', children: [], items: [{ typeId: 603, name: 'Merlin' }] }],
    items: [],
  },
];

describe('indexMarketTree', () => {
  test('indexes every item with its group ids and group-name path, root first', () => {
    const index = indexMarketTree(TREE);

    expect(index.size).toBe(3);
    expect(index.get(34)).toEqual({
      typeId: 34,
      name: 'Tritanium',
      groupIds: [475, 1857],
      path: ['Manufacture & Research', 'Minerals'],
    });
    expect(index.get(603).path).toEqual(['Ships', 'Caldari']);
  });

  test('tolerates groups without items or children arrays', () => {
    expect(indexMarketTree([{ id: 1, name: 'Empty' }]).size).toBe(0);
  });
});

describe('searchItems', () => {
  const index = indexMarketTree(TREE);

  test('needs at least 2 characters', () => {
    expect(searchItems(index, 't')).toEqual([]);
    expect(searchItems(index, '  ')).toEqual([]);
  });

  test('matches case-insensitively anywhere in the name, names starting with the query first', () => {
    const names = searchItems(index, 'ri').map((item) => item.name);
    // "Pyerite" contains "ri" too, but neither starts with it -> alphabetical.
    expect(names).toEqual(['Pyerite', 'Tritanium']);
    expect(searchItems(index, 'TRI').map((item) => item.name)).toEqual(['Tritanium']);
    expect(searchItems(index, 'mer').map((item) => item.name)).toEqual(['Merlin']);
  });

  test('caps the result list', () => {
    const many = [{ id: 1, name: 'G', children: [], items: Array.from({ length: 150 }, (_, i) => ({ typeId: i + 1, name: `Item ${i}` })) }];
    expect(searchItems(indexMarketTree(many), 'item')).toHaveLength(MAX_SEARCH_RESULTS);
  });
});
