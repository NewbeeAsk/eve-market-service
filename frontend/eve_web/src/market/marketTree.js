// Pure helpers over the GET /market/groups tree (eve-022, items added in eve-035):
// [{ id, name, children: [...], items: [{ typeId, name }] }].

// One pass over the tree: typeId -> { typeId, name, groupIds (root first), path (group names) }.
// An item listed in several groups keeps the first place it was found.
export function indexMarketTree(roots) {
  const itemsById = new Map();
  function walk(node, ancestorIds, ancestorNames) {
    const groupIds = [...ancestorIds, node.id];
    const path = [...ancestorNames, node.name];
    (node.items || []).forEach((item) => {
      if (!itemsById.has(item.typeId)) {
        itemsById.set(item.typeId, { typeId: item.typeId, name: item.name, groupIds, path });
      }
    });
    (node.children || []).forEach((child) => walk(child, groupIds, path));
  }
  roots.forEach((root) => walk(root, [], []));
  return itemsById;
}

export const MIN_SEARCH_LENGTH = 2;
export const MAX_SEARCH_RESULTS = 100;

// Case-insensitive substring match on item names; names starting with the query come first,
// then alphabetical. Below MIN_SEARCH_LENGTH characters there is no search (the tree shows).
export function searchItems(itemsById, query) {
  const needle = query.trim().toLowerCase();
  if (needle.length < MIN_SEARCH_LENGTH) {
    return [];
  }
  const matches = [];
  itemsById.forEach((item) => {
    const name = item.name.toLowerCase();
    if (name.includes(needle)) {
      matches.push({ item, starts: name.startsWith(needle) });
    }
  });
  matches.sort((a, b) => (a.starts === b.starts ? a.item.name.localeCompare(b.item.name) : a.starts ? -1 : 1));
  return matches.slice(0, MAX_SEARCH_RESULTS).map((match) => match.item);
}
