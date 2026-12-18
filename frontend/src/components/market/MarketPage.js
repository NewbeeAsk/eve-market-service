import React, { useMemo, useState } from 'react';
import { useParams, useSearchParams } from 'react-router-dom';
import { useHubs } from '../../hooks/useHubs';
import { useMarketGroups } from '../../hooks/useMarketGroups';
import { useMultibuyList } from '../../hooks/useMultibuyList';
import { indexMarketTree } from '../../market/marketTree';
import MultibuyList from '../MultibuyList';
import MarketBrowser from './MarketBrowser';
import MarketItemPanel from './MarketItemPanel';
import './MarketPage.css';

// Must match the backend's EsiProperties.DEFAULT_HUB_SLUG, like the dashboard's own constant.
const DEFAULT_HUB = 'jita';

// eve-035: the in-game-style Market page. /market shows the browser alone; /market/:typeId
// opens that item on the right. The hub lives in the URL (?hub=, omitted for Jita) so a link or
// reload keeps it, matching the dashboard and item pages.
function MarketPage() {
  const { typeId: typeIdParam } = useParams();
  const [searchParams, setSearchParams] = useSearchParams();
  const hub = searchParams.get('hub') || DEFAULT_HUB;
  const selectedTypeId = typeIdParam && /^\d+$/.test(typeIdParam) ? Number(typeIdParam) : null;
  const { hubs } = useHubs();
  const groups = useMarketGroups();
  const itemsById = useMemo(() => indexMarketTree(groups.tree), [groups.tree]);
  const multibuy = useMultibuyList();
  const [sidebarTab, setSidebarTab] = useState('browse');

  const hubName = (hubs.find((h) => h.slug === hub) || { displayName: hub }).displayName;
  const itemHref = (typeId) => (hub === DEFAULT_HUB ? `/market/${typeId}` : `/market/${typeId}?hub=${encodeURIComponent(hub)}`);

  function handleHubChange(nextHub) {
    setSearchParams(nextHub === DEFAULT_HUB ? {} : { hub: nextHub });
  }

  // Sits in the item header when an item is open (saves a whole row of height), else on its own.
  const hubSelect = (
    <label className="market__hub-label">
      Trade Hub
      <select className="market__hub-select" value={hub} onChange={(event) => handleHubChange(event.target.value)}>
        {(hubs.length > 0 ? hubs : [{ slug: hub, displayName: hub }]).map((h) => (
          <option key={h.slug} value={h.slug}>
            {h.displayName}
          </option>
        ))}
      </select>
    </label>
  );

  return (
    <div className="market">
      <aside className="market__sidebar" aria-label="Market browser">
        <div className="market__sidebar-tabs" role="tablist" aria-label="Sidebar">
          <button
            type="button"
            role="tab"
            aria-selected={sidebarTab === 'browse'}
            className="market__sidebar-tab"
            onClick={() => setSidebarTab('browse')}
          >
            Browse
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={sidebarTab === 'multibuy'}
            className="market__sidebar-tab"
            onClick={() => setSidebarTab('multibuy')}
          >
            Multibuy ({multibuy.items.length})
          </button>
        </div>
        {sidebarTab === 'browse' ? (
          <MarketBrowser
            status={groups.status}
            error={groups.error}
            tree={groups.tree}
            itemsById={itemsById}
            selectedTypeId={selectedTypeId}
            itemHref={itemHref}
          />
        ) : (
          <MultibuyList
            items={multibuy.items}
            onQuantityChange={multibuy.setQuantity}
            onRemove={multibuy.removeItem}
            onClear={multibuy.clear}
          />
        )}
      </aside>

      <section className="market__content">
        {selectedTypeId === null ? (
          <>
            <div className="market__toolbar">{hubSelect}</div>
            <p className="market__placeholder">Pick an item in the market browser on the left, or search for it by name.</p>
          </>
        ) : (
          <MarketItemPanel
            key={`${selectedTypeId}-${hub}`}
            typeId={selectedTypeId}
            item={itemsById.get(selectedTypeId)}
            hub={hub}
            hubName={hubName}
            onAddToMultibuy={multibuy.addItem}
            hubSelect={hubSelect}
          />
        )}
      </section>
    </div>
  );
}

export default MarketPage;
