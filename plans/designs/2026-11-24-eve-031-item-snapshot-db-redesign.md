# eve-031: Item/ItemSnapshot DB Redesign Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Split the flat `Item` table into a static `Item` master (type_id/name/group_id, one row per type_id forever) and an append-only `ItemSnapshot` history table, so `GET /market/profits` shows exactly one row per item instead of one row per historical sync snapshot — and add a one-time, idempotent startup seeder that populates the `Item` master from ESI's full universe/types list instead of relying on the market sync's lazy, page-range-bounded discovery.

**Architecture:** `Item` becomes an immutable-after-creation master row (`type_id` is the primary key). `ItemSnapshot` is a new `@ManyToOne`-FK'd, append-only table carrying everything that varies per sync (date, buy/sell price, spread %, order count, volume, cash flow) — structurally identical to what `Item` held before, minus the static fields. `MarketItemSyncRunner` stops calling ESI's per-type item-detail endpoint entirely (3 ESI calls per type_id instead of 4) and instead looks up the pre-seeded master `Item` by `type_id`; a missing master fails that type_id exactly like any other per-type_id ESI failure does today. `GET /market/profits` and `GET /market/items/{type_id}/history` move from reading `Item` to reading `ItemSnapshot` (joined to `Item` for name/type_id), with a new "only the latest snapshot per item" predicate added to the existing `ItemProfitSpecifications`. A new `ItemMasterSeeder` component, triggered once via `ApplicationReadyEvent`, walks ESI's paginated `GET /universe/types/` list and calls the existing `getItemDetail` for every type_id (published or not — user's explicit choice), gated through the same `EsiRateLimiter`/`EsiCallRetrier` machinery `MarketItemSyncRunner` already uses, and is idempotent by skipping entirely whenever the `Item` table is already non-empty (user's explicit choice) — run on a dedicated background thread so a multi-minute seed never blocks application startup/readiness.

**Tech Stack:** Spring Boot 3.1, Java 17, Spring Data JPA (Hibernate, `ddl-auto=update`), Postgres (`eve_db_test` for all testing in this plan), JUnit 5 + AssertJ + Mockito, Maven (`JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 ./mvnw -o test`).

**Spec:** Trello card eve-031 ("Backend — split Item into static master + ItemSnapshot history table (DB redesign)", board "EVE ONLINE SERVICE") plus the two decisions made resuming that brainstorming session on 2026-11-24: (1) the seeder stores **all** type_ids from ESI's universe list, published or not; (2) the seeder reuses `EsiRateLimiter`/`EsiCallRetrier` and is idempotent — it skips entirely whenever `Item` already has rows.

## Global Constraints

- No data migration: the user explicitly approved starting fresh (eve-031 card, "можемо почати з нуля"). Every existing `eve_db`/`eve_db_test` `item` table must be dropped manually before first boot against the new schema — `ddl-auto=update` cannot alter an existing table's primary key column, and will otherwise either fail to start or leave a broken schema.
- Seed scope is **all** type_ids (published and unpublished) — do not add a `published` filter or column.
- Seeder idempotency is table-emptiness-based (`itemRepository.count() > 0` skips entirely) — do not build a per-type_id existence check or a partial-resume mechanism; this is the user's explicit choice, not an oversight.
- Seeder must reuse `EsiRateLimiter` and `EsiCallRetrier` exactly as `MarketItemSyncRunner`/`MarketGroupService` already do (fresh instances per run, gating inside the retried lambda, logging before propagating) — do not invent a different rate-limiting approach.
- Anti-Mock rule: fake only the external ESI HTTP boundary (hand-written `EsiMarketClient` test doubles, matching `FakeEsiMarketClient`/`FakeMarketGroupEsiMarketClient` conventions); exercise real Postgres (`eve_db_test`) in every `@DataJpaTest`/`@SpringBootTest` the way this project already does.
- No frontend changes: `ItemProfitDto`, `ItemHistoryPointDto`, and `ItemProfitsPageDto`'s wire shapes are unchanged — only what backs them changes. eve-030 (dashboard duplicate-row/React-key bug) is closed as a side effect, verified live in Task 5, not by any frontend edit.
- Current backend baseline is 221 passing tests (per `CLAUDE.md`, 2026-11-23); this plan nets new tests while deleting two that test an invariant the new schema makes structurally impossible (see Task 2) — the final count must be reported, not assumed.
- Build/test command for every verification step: `cd Eve_service/backend && JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 ./mvnw -o test`.

## Review Focus

- **Tie on "latest snapshot per item"**: two `ItemSnapshot` rows for the same item sharing an identical millisecond-precision `date` (plausible in a fast automated test, or two sync runs starting within the same millisecond) must not both satisfy "latest" and resurrect the duplicate-row bug this whole redesign exists to fix. Fixed by keying the "latest" predicate on `MAX(id)` (a strictly-increasing, tie-free surrogate key) rather than `MAX(date)` — see Task 3's dedicated test with two same-`date` snapshots.
- **Lazy-loading the `Item` association outside an open session**: every DTO mapping (`GetItemProfits`, `ItemHistoryService`) immediately dereferences `snapshot.getItem()` after the repository call returns, and neither service method is `@Transactional` — a `LAZY` association would throw `LazyInitializationException` once the session closes. Fixed by declaring `ItemSnapshot.item` as `FetchType.EAGER` — see Task 1's test asserting the association is readable with no open transaction.
- **Missing master `Item` during sync**: a `type_id` the market sync discovers that has no corresponding seeded `Item` master (seeder hasn't run yet, or ESI lists a type_id this run that the universe list never returned) must fail that one `type_id` (logged, counted) exactly like any other per-type_id ESI failure — never a silent skip, never an NPE, never a fabricated stub master. Covered in Task 2.
- **Seeder blocking application startup**: ~54,000 per-type-id ESI calls (even bounded-concurrent) can take minutes; running that inline on the `ApplicationReadyEvent` dispatch thread would delay the app becoming responsive. Fixed by dispatching the actual seed work to a dedicated background thread and returning immediately from the event listener — covered in Task 4's test asserting the listener returns promptly regardless of simulated per-call ESI delay.
- **Partial-seed-then-crash leaves seeding permanently skipped**: if the process dies mid-seed, `Item` is non-empty but incomplete, and every future boot's `count() > 0` check will skip seeding forever — this is the direct, accepted consequence of the user's explicit idempotency choice, not a bug. Task 4 includes a test proving the skip fires on ANY non-zero count (not just a "fully seeded" count), so this accepted behavior is pinned, not accidentally "fixed" into something smarter later without a conscious decision.

---

## Task 1: Add `ItemSnapshot` entity + `ItemSnapshotRepository` (additive)

**Files:**
- Create: `backend/src/main/java/com/eve/eve/models/ItemSnapshot.java`
- Create: `backend/src/main/java/com/eve/eve/repositories/ItemSnapshotRepository.java`
- Test: `backend/src/test/java/com/eve/eve/repositories/ItemSnapshotRepositoryTest.java`

**Interfaces:**
- Consumes: existing `Item` entity (`backend/src/main/java/com/eve/eve/models/Item.java`), unchanged in this task.
- Produces: `ItemSnapshot(Item item, Date date, Double buyPrice, Double sellPrice, Double percentageProfit, Integer order_count, Double volume, Double cashFlow)` constructor; getters `getId()`, `getItem()`, `getDate()`, `getBuyPrice()`, `getSellPrice()`, `getPercentageProfit()`, `getCashFlow()` (mirrors `Item`'s current getter set exactly — `order_count`/`volume` stay ungettered, matching `Item`'s existing asymmetry). `ItemSnapshotRepository extends JpaRepository<ItemSnapshot, Integer>, JpaSpecificationExecutor<ItemSnapshot>` with `List<ItemSnapshot> findHistorySince(Integer typeId, Date since)`. Tasks 2 and 3 depend on both.

- [ ] **Step 1: Write the failing repository tests**

```java
// backend/src/test/java/com/eve/eve/repositories/ItemSnapshotRepositoryTest.java
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ItemSnapshotRepositoryTest {

    @Autowired private ItemRepository itemRepository;
    @Autowired private ItemSnapshotRepository itemSnapshotRepository;

    @Test
    void save_succeeds_whenSameItemAndDateDuplicateAnExistingSnapshot() {
        Item item = itemRepository.save(new Item(42, "Rifter", 1));
        Date sameDate = new Date(1_700_000_000_000L);
        itemSnapshotRepository.save(new ItemSnapshot(item, sameDate, 10.0, 20.0, 100.0, 1, 1.0, 10.0));

        ItemSnapshot second = itemSnapshotRepository.save(
                new ItemSnapshot(item, sameDate, 11.0, 21.0, 90.0, 1, 1.0, 11.0));

        assertThat(second.getItem().getType_id()).isEqualTo(42);
        assertThat(itemSnapshotRepository.findAll()).hasSize(2);
    }

    @Test
    void getItem_isReadableWithNoOpenTransaction_provingTheAssociationIsEager() {
        Item item = itemRepository.save(new Item(7, "Scout", 1));
        ItemSnapshot saved = itemSnapshotRepository.save(
                new ItemSnapshot(item, new Date(), 1.0, 2.0, 100.0, 1, 1.0, 1.0));
        Integer snapshotId = saved.getId();
        TestTransaction.end(); // Spring Test's TestTransaction; ends this test's transaction/session

        ItemSnapshot reloaded = itemSnapshotRepository.findById(snapshotId).orElseThrow();
        assertThat(reloaded.getItem().getName()).isEqualTo("Scout");
    }

    @Test
    void findHistorySince_returnsOnlyMatchingTypeId_orderedOldestFirst() {
        Item rifter = itemRepository.save(new Item(1, "Rifter", 1));
        Item rookieShip = itemRepository.save(new Item(2, "Rookie Ship", 1));
        itemSnapshotRepository.save(new ItemSnapshot(rifter, daysAgo(2), 10.0, 20.0, 100.0, 1, 1.0, 10.0));
        itemSnapshotRepository.save(new ItemSnapshot(rifter, daysAgo(1), 11.0, 21.0, 90.0, 1, 1.0, 11.0));
        itemSnapshotRepository.save(new ItemSnapshot(rifter, daysAgo(0), 12.0, 22.0, 80.0, 1, 1.0, 12.0));
        itemSnapshotRepository.save(new ItemSnapshot(rookieShip, daysAgo(0), 5.0, 6.0, 20.0, 1, 1.0, 1.0));

        List<ItemSnapshot> result = itemSnapshotRepository.findHistorySince(1, daysAgo(10));

        assertThat(result).hasSize(3);
        assertThat(result).extracting(ItemSnapshot::getBuyPrice).containsExactly(10.0, 11.0, 12.0);
        assertThat(result).allMatch(s -> s.getItem().getType_id() == 1);
    }

    @Test
    void findHistorySince_excludesRowsOlderThanTheCutoff() {
        Item item = itemRepository.save(new Item(3, "Old Item", 1));
        itemSnapshotRepository.save(new ItemSnapshot(item, daysAgo(30), 1.0, 2.0, 100.0, 1, 1.0, 1.0));
        itemSnapshotRepository.save(new ItemSnapshot(item, daysAgo(1), 2.0, 3.0, 50.0, 1, 1.0, 2.0));

        List<ItemSnapshot> result = itemSnapshotRepository.findHistorySince(3, daysAgo(7));

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getBuyPrice()).isEqualTo(2.0);
    }

    @Test
    void findHistorySince_returnsEmptyList_whenTypeIdHasNoRows() {
        assertThat(itemSnapshotRepository.findHistorySince(999, daysAgo(7))).isEmpty();
    }

    private static Date daysAgo(int days) {
        return Date.from(Instant.now().minus(days, ChronoUnit.DAYS).truncatedTo(ChronoUnit.DAYS));
    }
}
```

Note: this test file assumes Task 2's `Item(Integer type_id, String name, Integer group_id)` constructor already exists. If executing Task 1 strictly before Task 2, temporarily construct `Item` via its *current* 10-arg constructor instead (values for the now-to-be-removed fields are irrelevant) and revisit these call sites once Task 2 lands — or simply do Task 1's `Item`-shape assumption and Task 2 together in one sitting, since they are this tightly coupled. Either way, by the end of Task 2 this test file must compile against the new 3-arg `Item` constructor exactly as written above.

- [ ] **Step 2: Run the tests to verify they fail**

Run: `cd Eve_service/backend && JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 ./mvnw -o test -Dtest=ItemSnapshotRepositoryTest`
Expected: compile failure (`ItemSnapshot`/`ItemSnapshotRepository` don't exist yet).

- [ ] **Step 3: Implement `ItemSnapshot`**

`backend/src/main/java/com/eve/eve/models/ItemSnapshot.java` — `@Entity @Table(name = "item_snapshot", indexes = @Index(name = "idx_item_snapshot_item_date", columnList = "item_type_id, date"))`. Fields: `@Id @GeneratedValue(strategy = GenerationType.IDENTITY) @Column(name="id") Integer id`; `@ManyToOne(fetch = FetchType.EAGER, optional = false) @JoinColumn(name = "item_type_id", nullable = false) Item item` — **EAGER, not LAZY** (see Review Focus: both consumer services dereference `getItem()` outside any open transaction). Remaining fields (`date`, `buyPrice`, `sellPrice`, `percentageProfit`, `order_count`, `volume`, `cashFlow`) exactly mirror `Item`'s current column names/types/`@Getter` placement (see `Item.java` for the precise set — `order_count`/`volume` get no `@Getter`, matching today's asymmetry). Constructor and no-arg constructor as declared in the Interfaces block above.

- [ ] **Step 4: Implement `ItemSnapshotRepository`**

`backend/src/main/java/com/eve/eve/repositories/ItemSnapshotRepository.java`:
```java
public interface ItemSnapshotRepository extends JpaRepository<ItemSnapshot, Integer>, JpaSpecificationExecutor<ItemSnapshot> {
    @Query("SELECT s FROM ItemSnapshot s WHERE s.item.type_id = :typeId AND s.date >= :since ORDER BY s.date ASC")
    List<ItemSnapshot> findHistorySince(@Param("typeId") Integer typeId, @Param("since") Date since);
}
```
(Hand-written `@Query`, not a derived name — same reasoning `ItemRepository.findHistorySince`'s Javadoc already documents: `type_id` has a literal underscore Spring Data's derived-query parser would otherwise mis-parse as a nested-property separator.)

- [ ] **Step 5: Run the tests to verify they pass**

Run: `cd Eve_service/backend && JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 ./mvnw -o test -Dtest=ItemSnapshotRepositoryTest`
Expected: PASS (5/5). Requires the real `eve_db_test` Postgres database reachable, and (if run before Task 2 lands) `Item`'s constructor already migrated — see this task's Step 1 note.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/com/eve/eve/models/ItemSnapshot.java backend/src/main/java/com/eve/eve/repositories/ItemSnapshotRepository.java backend/src/test/java/com/eve/eve/repositories/ItemSnapshotRepositoryTest.java
git commit -m "Add ItemSnapshot entity and repository (eve-031)"
```

---

## Task 2: Shrink `Item` to a static master and migrate every read/write path to `ItemSnapshot`

This is one atomic task: Java's compiler forces `Item`'s shape change, `ItemRepository`'s cleanup, `MarketItemSyncRunner`, `ManageMarketInformationService.GetItemProfits`, `ItemProfitSpecifications`, and `ItemHistoryService` to land together — none of it compiles with only one piece done.

**Files:**
- Modify: `backend/src/main/java/com/eve/eve/models/Item.java`
- Modify: `backend/src/main/java/com/eve/eve/repositories/ItemRepository.java`
- Modify: `backend/src/main/java/com/eve/eve/services/MarketItemSyncRunner.java`
- Modify: `backend/src/main/java/com/eve/eve/services/ManageMarketInformationService.java`
- Modify: `backend/src/main/java/com/eve/eve/services/ItemProfitSpecifications.java` (the "latest per item" predicate itself is Task 3 — this task only repoints it at `ItemSnapshot`)
- Modify: `backend/src/main/java/com/eve/eve/services/ItemHistoryService.java`
- Delete: `backend/src/test/java/com/eve/eve/repositories/ItemRepositoryConstraintsTest.java` (the invariant it proves — duplicate `(type_id, date)` rows allowed — is now structurally impossible on `Item`; Task 1's `ItemSnapshotRepositoryTest` already proves the equivalent on the right table)
- Delete: `backend/src/test/java/com/eve/eve/repositories/ItemRepositoryHistoryQueryTest.java` (superseded by Task 1's `ItemSnapshotRepositoryTest`)
- Modify: `backend/src/test/java/com/eve/eve/services/MarketItemSyncRunnerTest.java`
- Modify: `backend/src/test/java/com/eve/eve/services/MarketItemSyncRunnerSameDayIntegrationTest.java`
- Modify: `backend/src/test/java/com/eve/eve/services/ManageMarketInformationServiceGetItemIdListTest.java`
- Modify: `backend/src/test/java/com/eve/eve/services/ManageMarketInformationServiceGetItemProfitsTest.java`
- Modify: `backend/src/test/java/com/eve/eve/services/ItemHistoryServiceTest.java`
- Modify: `backend/src/test/java/com/eve/eve/controllers/MarketControllerItemHistoryIntegrationTest.java`
- Modify: `backend/src/test/java/com/eve/eve/controllers/MarketControllerProfitsIntegrationTest.java`

**Interfaces:**
- Consumes: `ItemSnapshot`/`ItemSnapshotRepository` from Task 1.
- Produces: `Item(Integer type_id, String name, Integer group_id)` (3-arg, `type_id` is now `@Id`, no `@GeneratedValue`); `ItemRepository extends JpaRepository<Item, Integer>` (no more `JpaSpecificationExecutor`, no more `findHistorySince`); `MarketItemSyncRunner`'s constructor becomes `(EsiMarketClient, ItemProfitCalculator, ItemRepository, ItemSnapshotRepository, EsiProperties)`; `ManageMarketInformationService`'s constructor becomes `(RegionRepository, ItemSnapshotRepository, MarketItemSyncRunner, SyncRunRepository)`; `ItemHistoryService`'s constructor becomes `(ItemSnapshotRepository)`. Task 4 depends on the final `Item`/`ItemRepository` shape here.

- [ ] **Step 1: Rewrite `Item.java`**

```java
@Entity
@Table(name = "item")
public class Item {
    @Id
    @Column(name = "type_id")
    @Getter
    Integer type_id;

    @Getter
    @Column(name = "name", nullable = false)
    String name;

    @Getter
    @Column(name = "group_id")
    Integer group_id;

    public Item(Integer type_id, String name, Integer group_id) {
        this.type_id = type_id;
        this.name = name;
        this.group_id = group_id;
    }

    public Item() {}
}
```
Drop the old 10-arg constructor and every field it no longer needs (`buyPrice`, `sellPrice`, `percentageProfit`, `date`, `order_count`, `volume`, `cashFlow`) and the `@Table(indexes=...)` (that index moved to `ItemSnapshot` in Task 1).

- [ ] **Step 2: Rewrite `ItemRepository.java`**

```java
public interface ItemRepository extends JpaRepository<Item, Integer> {
}
```

- [ ] **Step 3: Rewrite `ItemProfitSpecifications.java`**

Change `Specification<Item>` → `Specification<ItemSnapshot>` throughout. The name-search predicate's path changes from `root.get("name")` to `root.get("item").get("name")`. `addRangePredicates` calls are unchanged (still `buyPrice`/`sellPrice`/`percentageProfit`/`cashFlow`, now `ItemSnapshot`'s own fields, same names). Do **not** add the "latest per item" predicate here yet — that is Task 3, Step 3, since it is the one genuinely new piece of logic in this redesign and deserves its own dedicated test-first step.

- [ ] **Step 4: Rewrite `MarketItemSyncRunner.pullAndSaveTypeId`**

Remove the `detailResponse`/`callAndRecordErrorLimit(... esiMarketClient.getItemDetail(typeId))` block entirely (3 ESI calls remain: buy, sell, history). After computing `profit` and `historyDataToday`, look up the master:
```java
Optional<Item> masterItem = itemRepository.findById(typeId);
if (masterItem.isEmpty()) {
    log.error("No seeded Item master found for type_id {} - skipping snapshot (seeder has not yet run for it)", typeId);
    failureCount.incrementAndGet();
    return;
}
ItemSnapshot snapshot = new ItemSnapshot(masterItem.get(), syncDate, profit.buyPrice(), profit.sellPrice(),
        profit.percentageProfit(), historyDataToday.getOrder_count(), historyDataToday.getVolume(), profit.cashFlow());
itemSnapshotRepository.save(snapshot);
log.info("Synced type_id {} ({})", typeId, masterItem.get().getName());
```
Add the `ItemSnapshotRepository itemSnapshotRepository` constructor parameter/field alongside the existing `ItemRepository itemRepository` (which stays, now used only for the `findById` master lookup). Remove the now-unused `ItemDetail` import.

- [ ] **Step 5: Rewrite `ManageMarketInformationService.GetItemProfits` + constructor**

Replace the `itemRepository` field/constructor param with `itemSnapshotRepository` (`ItemSnapshotRepository`). `GetItemProfits`:
```java
Specification<ItemSnapshot> spec = ItemProfitSpecifications.build(trimmedQ, buyPriceMin, buyPriceMax,
        sellPriceMin, sellPriceMax, spreadPercentMin, spreadPercentMax, cashFlowMin, cashFlowMax);
Page<ItemSnapshot> snapshotPage = itemSnapshotRepository.findAll(spec, pageable);
List<ItemProfitDto> content = snapshotPage.getContent().stream()
        .map(s -> new ItemProfitDto(s.getItem().getType_id(), s.getItem().getName(),
                s.getBuyPrice(), s.getSellPrice(), s.getPercentageProfit(), s.getCashFlow()))
        .collect(Collectors.toList());
return new ItemProfitsPageDto(content, snapshotPage.getNumber(), snapshotPage.getSize(), snapshotPage.getTotalElements());
```
`buildProfitsSort`/`SORT_FIELD_MAP`/`validateRange` are unchanged (sort field names `percentageProfit`/`cashFlow`/`id` all still exist, now on `ItemSnapshot`).

- [ ] **Step 6: Rewrite `ItemHistoryService`**

Constructor takes `ItemSnapshotRepository` instead of `ItemRepository`. `getHistory`'s `itemRepository.findHistorySince(...)` → `itemSnapshotRepository.findHistorySince(...)`; `reduceToLatestPerUtcCalendarDay(List<Item>)` → `List<ItemSnapshot>` (body unchanged otherwise — still keys by `item.getDate()`'s UTC calendar day). `toDto(ItemSnapshot snapshot)`: `snapshot.getItem().getName()` for `name`, everything else (`getDate()`, `getBuyPrice()`, `getSellPrice()`, `getPercentageProfit()`, `getCashFlow()`) read directly off `snapshot` exactly as before.

- [ ] **Step 7: Delete the two superseded repository test files**

```bash
git rm backend/src/test/java/com/eve/eve/repositories/ItemRepositoryConstraintsTest.java
git rm backend/src/test/java/com/eve/eve/repositories/ItemRepositoryHistoryQueryTest.java
```

- [ ] **Step 8: Update `MarketItemSyncRunnerTest`**

Every test constructs `ItemRepository itemRepository = mock(ItemRepository.class);` with no `findById` stub — since `findById` on an unstubbed `Optional`-returning Mockito mock now returns `Optional.empty()` (master "missing"), every happy-path test needs a stub. Add one private helper:
```java
private ItemRepository mockItemRepositoryWithMastersForAnyTypeId() {
    ItemRepository itemRepository = mock(ItemRepository.class);
    when(itemRepository.findById(any())).thenAnswer(invocation -> {
        int typeId = invocation.getArgument(0);
        return Optional.of(new Item(typeId, "Item-" + typeId, typeId + 1000));
    });
    return itemRepository;
}
```
and use it in place of every bare `mock(ItemRepository.class)` call site except where a test specifically wants a missing master. Add `ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);` to every test's setup and pass it as `MarketItemSyncRunner`'s new 4th constructor arg (after `itemRepository`, before `properties`). Every assertion currently capturing/verifying `Item` saves via `itemRepository` (e.g. `run_persistsOneItemPerTypeId_acrossConfiguredPageRange`, `run_continuesAndStillSavesOtherTypeIds_whenOneTypeIdFails`, `run_usesTheLastHistoryEntry_...`, `run_setsItemDateToTheSyncRunInstant_...`, `run_usesTheIdenticalDateForEveryItemSavedInTheSameRun`, `run_savesZeroCashFlowAndDefaultHistory_whenHistoryIsEmpty`) must instead `verify(itemSnapshotRepository, times(N)).save(captor.capture())` with `ArgumentCaptor.forClass(ItemSnapshot.class)`, reading `snapshot.getItem().getType_id()`/`.getItem().getName()` in place of the old `item.getType_id()`/`.getName()`, and `snapshot.getBuyPrice()`/etc. unchanged.

The concurrency-cap proof (`run_neverExceedsConfiguredConcurrencyCap_andDoesNotCorruptResultsAcrossThreads`) and the interrupted-workers proof (`run_waitsForInterruptedWorkersToActuallyStop_beforeReturning_afterATimeout`) rely on `FakeEsiMarketClient`'s artificial delay + concurrency tracking, which today lives in `getItemDetail` (`concurrentItemDetailCalls`/`peakConcurrentItemDetailCalls`/`sleepSilently()`). Since `getItemDetail` is no longer called by `MarketItemSyncRunner`, move that exact mechanism (rename freely, e.g. `concurrentHistoryCalls`/`peakConcurrentHistoryCalls`) into `FakeEsiMarketClient.getHistory`, which remains in the per-type_id call sequence and is gated through the identical `callAndRecordErrorLimit` path `getItemDetail` used. Likewise, the generic retry-then-succeed / header-override / failure-override tests that target `getItemDetail` today (`withDetailFailuresThenSuccess`, `withDetailFailure`, `withDetailGenericFailure`, `withDetailRateLimitHeaders`, `detailCallCount`, `detailCallTimestampsNanos`) have no remaining subject on that call — re-point each one at `getHistory` instead (add `withHistoryFailuresThenSuccess`/`withHistoryGenericFailure`/`historyCallCount`/`historyCallTimestampsNanos` to `FakeEsiMarketClient`, mirroring the existing `withHistoryOverride`/`withHistoryRateLimitHeaders` methods already there), and update every test currently named/worded around "detail" accordingly (e.g. `run_recoversTypeId_whenItsCallFailsWith429OnFirstAttempt_thenSucceedsOnRetry` and its 520/503/400/exhausted/header-recording siblings at lines 419–614 of the current file). Leave the sell-orders-specific tests (lines 615–666, the order-route `Retry-After`/420-reset-window proofs) untouched — they already target `getSellOrders`, which is unaffected by this migration.

Add `@Override public EsiResponse<List<Integer>> getUniverseTypeIds(int page) { throw new UnsupportedOperationException("not used by MarketItemSyncRunnerTest"); }` to `FakeEsiMarketClient` (purely to satisfy the `EsiMarketClient` interface once Task 3 adds this method — if Task 3 lands after this step, add it there instead; either order works as long as it exists before the full suite compiles).

- [ ] **Step 9: Update `MarketItemSyncRunnerSameDayIntegrationTest`**

Autowire `ItemSnapshotRepository` alongside the existing `ItemRepository`. Before calling `runner.run()`, pre-seed the master: `itemRepository.save(new Item(555, "Item-555", 1));` (the test's `FakeEsiMarketClient` no longer needs type_id 555 to have `getItemDetail` succeed, since that call is gone — the master is seeded directly in the test instead). Update the constructor call to `new MarketItemSyncRunner(fakeClient, new ItemProfitCalculatorImpl(), itemRepository, itemSnapshotRepository, properties())`. Change the final assertion from "2 `Item` rows for type_id 555" to: `Item` table still has exactly 1 row for type_id 555 (the master, never duplicated — structurally guaranteed now, but assert it anyway as a regression pin), and `itemSnapshotRepository.findAll()` filtered to that item has size 2 (the two runs' snapshots). `@AfterEach` must `deleteAll()` on both repositories (snapshots first, to satisfy the FK before deleting the master).

- [ ] **Step 10: Update `ManageMarketInformationServiceGetItemIdListTest`**

The test's `Set.of(2)` passed as `FakeEsiMarketClient`'s `failingTypeIds` constructor arg no longer causes a failure (nothing calls `getItemDetail` for type_id 2 anymore). Replace that failure trigger with the new missing-master path instead: change the mocked `itemRepository` from a bare `mock(ItemRepository.class)` to one stubbed so `findById(1)` returns `Optional.of(new Item(1, "Item-1", 1))` and `findById(2)` returns `Optional.empty()` (leave `Set.of(2)` as `Set.of()` in the `FakeEsiMarketClient` constructor call, since the failure now comes from the missing master, not a simulated ESI error). Add a mocked `ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);` to the `MarketItemSyncRunner` constructor call, and replace `new ManageMarketInformationService(null, itemRepository, runner, syncRunRepository)` with `new ManageMarketInformationService(null, mock(ItemSnapshotRepository.class), runner, syncRunRepository)` (this service's own `itemRepository` param is gone — the mocked `ItemRepository` stays only as `MarketItemSyncRunner`'s dependency). The test's assertion (that the sync run is reported as failed) is otherwise unchanged.

- [ ] **Step 11: Rewrite `ManageMarketInformationServiceGetItemProfitsTest`**

`@Autowired private ItemRepository itemRepository;` → also autowire `ItemSnapshotRepository itemSnapshotRepository`. Every seed call of the shape `itemRepository.save(new Item(typeId, groupId, name, buy, sell, pct, date, orderCount, volume, cashFlow));` becomes two calls:
```java
Item item = itemRepository.save(new Item(typeId, name, groupId));
itemSnapshotRepository.save(new ItemSnapshot(item, date, buy, sell, pct, orderCount, volume, cashFlow));
```
(argument order changes: `Item`'s constructor is now `(type_id, name, group_id)`, not `(type_id, group_id, name, ...)` — mind the swap.) `@BeforeEach`/`@AfterEach` must `deleteAll()` on `itemSnapshotRepository` before `itemRepository` (FK ordering). All assertions on `ItemProfitDto` fields are unchanged.

- [ ] **Step 12: Rewrite `ItemHistoryServiceTest`**

Mock `ItemSnapshotRepository` instead of `ItemRepository`; construct a shared `Item masterItem = new Item(42, "Rifter", 1);` and build `ItemSnapshot` fixtures from it (e.g. `new ItemSnapshot(masterItem, date1, 10.0, 20.0, 100.0, 1, 1.0, 10.0)`) in place of the old direct `Item` fixtures. `when(itemSnapshotRepository.findHistorySince(anyInt(), any())).thenReturn(List.of(...))`. `new ItemHistoryService(itemSnapshotRepository)`. All DTO assertions (`getName()`, `getBuyPrice()`, etc.) are unchanged since `toDto` still exposes the same fields.

- [ ] **Step 13: Rewrite `MarketControllerItemHistoryIntegrationTest` and `MarketControllerProfitsIntegrationTest`**

Same mechanical transform as Step 11: every `itemRepository.save(new Item(typeId, groupId, name, ...))` becomes an `Item` save (3-arg constructor) followed by an `ItemSnapshot` save via a newly-autowired `ItemSnapshotRepository`. These two files also need `MarketController`'s other constructor dependencies unaffected (they already mock/autowire `ItemHistoryService`/`MarketGroupService`/`ItemOrderBookService` as needed today — unchanged).

- [ ] **Step 14: Run the full backend test suite**

Run: `cd Eve_service/backend && JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 ./mvnw -o test`
Expected: PASS, 0 failures. **Before running this for the first time against `eve_db_test`, drop the old `item` table** (`psql` against `eve_db_test`: `DROP TABLE IF EXISTS item CASCADE;`) — `ddl-auto=update` cannot change `item`'s primary key column from the surrogate `id` to `type_id` on an existing table, and the user has already approved starting fresh (see Global Constraints).

- [ ] **Step 15: Commit**

```bash
git add -A
git commit -m "Migrate Item to a static master and move price/profit history to ItemSnapshot (eve-031)"
```

---

## Task 3: Add the "latest snapshot per item" predicate to `ItemProfitSpecifications`

**Files:**
- Modify: `backend/src/main/java/com/eve/eve/services/ItemProfitSpecifications.java`
- Modify: `backend/src/test/java/com/eve/eve/services/ManageMarketInformationServiceGetItemProfitsTest.java` (add new cases; this file already exists post-Task-2)

**Interfaces:**
- Consumes: `ItemSnapshotRepository`/`ItemSnapshot` (Tasks 1–2).
- Produces: `ItemProfitSpecifications.build(...)` now additionally restricts results to one row per item (the one with the greatest `id` for that item). No signature change — purely an added predicate inside the existing method.

- [ ] **Step 1: Write the failing tests**

Add to `ManageMarketInformationServiceGetItemProfitsTest`:
```java
@Test
void returnsOnlyTheLatestSnapshot_whenAnItemHasMultipleSnapshotsAcrossDays() {
    Item item = itemRepository.save(new Item(42, "Rifter", 1));
    itemSnapshotRepository.save(new ItemSnapshot(item, daysAgo(2), 10.0, 20.0, 50.0, 1, 1.0, 100.0));
    itemSnapshotRepository.save(new ItemSnapshot(item, daysAgo(0), 12.0, 24.0, 100.0, 1, 1.0, 200.0));

    ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
            null, null, null, null, null, null, null, null);

    assertThat(result.getContent()).hasSize(1);
    assertThat(result.getContent().get(0).getBuyPrice()).isEqualTo(12.0);
    assertThat(result.getTotalElements()).isEqualTo(1);
}

@Test
void returnsExactlyOneRowPerItem_whenTwoSnapshotsShareAnIdenticalMillisecondDate() {
    // Regression pin for the Review Focus tie case: MAX(id), not MAX(date), must break the tie.
    Item item = itemRepository.save(new Item(43, "Scout", 1));
    Date sameInstant = new Date(1_700_000_000_000L);
    itemSnapshotRepository.save(new ItemSnapshot(item, sameInstant, 1.0, 2.0, 50.0, 1, 1.0, 10.0));
    ItemSnapshot secondSameInstant = itemSnapshotRepository.save(
            new ItemSnapshot(item, sameInstant, 3.0, 4.0, 60.0, 1, 1.0, 20.0));

    ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
            null, null, null, null, null, null, null, null);

    assertThat(result.getContent()).hasSize(1);
    assertThat(result.getContent().get(0).getBuyPrice()).isEqualTo(3.0); // the higher-id (later-inserted) row wins
}
```
(`daysAgo` helper: add a small private static method mirroring the one already used in the repository tests.)

- [ ] **Step 2: Run the tests to verify they fail**

Run: `cd Eve_service/backend && JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 ./mvnw -o test -Dtest=ManageMarketInformationServiceGetItemProfitsTest`
Expected: FAIL — both new tests see 2 rows instead of 1 (no "latest per item" filtering yet).

- [ ] **Step 3: Implement the predicate**

In `ItemProfitSpecifications.java`, add imports `jakarta.persistence.criteria.CriteriaQuery` and `jakarta.persistence.criteria.Subquery`, and inside `build`'s returned lambda, after the existing range predicates, add:
```java
predicates.add(isLatestSnapshotForItem(root, query, criteriaBuilder));
```
with a new private static method:
```java
private static Predicate isLatestSnapshotForItem(Root<ItemSnapshot> root, CriteriaQuery<?> query,
                                                    CriteriaBuilder criteriaBuilder) {
    // MAX(id), not MAX(date): id is a strictly-increasing surrogate key with no possible ties,
    // whereas two snapshots could share an identical millisecond-precision date (see this plan's
    // Review Focus) - a date-based tie would let both rows satisfy "latest" and resurrect the
    // duplicate-row bug this predicate exists to fix.
    Subquery<Integer> latestIdSubquery = query.subquery(Integer.class);
    Root<ItemSnapshot> subRoot = latestIdSubquery.from(ItemSnapshot.class);
    latestIdSubquery.select(criteriaBuilder.greatest(subRoot.<Integer>get("id")))
            .where(criteriaBuilder.equal(subRoot.get("item"), root.get("item")));
    return criteriaBuilder.equal(root.get("id"), latestIdSubquery);
}
```

- [ ] **Step 4: Run the tests to verify they pass**

Run: `cd Eve_service/backend && JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 ./mvnw -o test -Dtest=ManageMarketInformationServiceGetItemProfitsTest`
Expected: PASS, including every pre-existing test in this file (the new predicate must not change results when each item has only one snapshot, which is true for every existing test case in this file post-Task-2).

- [ ] **Step 5: Run the full suite**

Run: `cd Eve_service/backend && JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 ./mvnw -o test`
Expected: PASS, 0 failures.

- [ ] **Step 6: Commit**

```bash
git add backend/src/main/java/com/eve/eve/services/ItemProfitSpecifications.java backend/src/test/java/com/eve/eve/services/ManageMarketInformationServiceGetItemProfitsTest.java
git commit -m "Restrict /market/profits to each item's latest snapshot (eve-031)"
```

---

## Task 4: ESI universe/types client method + `ItemMasterSeeder`

**Files:**
- Modify: `backend/src/main/java/com/eve/eve/services/EsiMarketClient.java`
- Modify: `backend/src/main/java/com/eve/eve/services/EsiMarketClientImpl.java`
- Modify: `backend/src/main/java/com/eve/eve/config/EsiProperties.java`
- Modify: `backend/src/main/resources/application.properties`
- Modify: `backend/src/test/java/com/eve/eve/services/FakeEsiMarketClient.java`, `FakeMarketGroupEsiMarketClient.java`, `FakeOrderBookEsiMarketClient.java` (each needs a trivial stub for the one new interface method, mirroring the existing pattern noted on each when `getMarketGroupIds`/`getMarketGroup` were added)
- Create: `backend/src/test/java/com/eve/eve/services/FakeUniverseEsiMarketClient.java`
- Create: `backend/src/main/java/com/eve/eve/services/ItemMasterSeeder.java`
- Test: `backend/src/test/java/com/eve/eve/services/EsiMarketClientImplTest.java` (add cases for the new method, same file already covers the sibling methods)
- Test: `backend/src/test/java/com/eve/eve/services/ItemMasterSeederTest.java`

**Interfaces:**
- Consumes: `ItemRepository` (Task 2's final shape — `type_id` as `@Id`), `EsiRateLimiter`/`EsiCallRetrier` (existing, unchanged), `EsiProperties.getConcurrency()` (existing).
- Produces: `EsiMarketClient.getUniverseTypeIds(int page)` returning `EsiResponse<List<Integer>>`; `ItemMasterSeeder` — no other class depends on it (it is wired in only via `@Component` + `@EventListener`).

- [ ] **Step 1: Write the failing `EsiMarketClientImplTest` case**

Add a test (mirroring the file's existing `getMarketGroupIds`/`getMarketGroup` cases — a real local `com.sun.net.httpserver.HttpServer` serving a canned JSON array) asserting `getUniverseTypeIds(1)` hits `GET {baseUrl}/v1/universe/types/?datasource=tranquility&page=1` and parses a flat `List<Integer>` body, and that a non-2xx response throws `EsiClientException` (reusing `executeRequired`'s existing behavior — one test is enough, this is pure wiring).

- [ ] **Step 2: Run it, verify it fails** (compile failure: method doesn't exist).

- [ ] **Step 3: Implement**

`EsiMarketClient.java`: add `EsiResponse<List<Integer>> getUniverseTypeIds(int page);`.
`EsiMarketClientImpl.java`:
```java
@Override
public EsiResponse<List<Integer>> getUniverseTypeIds(int page) {
    String uri = esiProperties.getBaseUrl() + "/v1/universe/types/?datasource=tranquility&page=" + page;
    return executeRequired(uri, new TypeReference<List<Integer>>() {});
}
```
Add the matching trivial `throw new UnsupportedOperationException(...)` stub to `FakeEsiMarketClient`, `FakeMarketGroupEsiMarketClient`, and `FakeOrderBookEsiMarketClient` (none of their tests exercise this method).

- [ ] **Step 4: Run it, verify it passes.**

- [ ] **Step 5: Add `EsiProperties.Universe` config**

```java
private final Universe universe = new Universe();
public Universe getUniverse() { return universe; }

public static class Universe {
    // ESI's full universe/types list was 54 pages on 2026-11-24 (live-verified via X-Pages) -
    // same "bake in a discovered page count" approach this project already uses for
    // esi.page-start/page-end (the market-types list), not dynamic X-Pages discovery; bump this
    // if ESI's universe grows past page 54.
    private int pageStart = 1;
    private int pageEnd = 54;
    public int getPageStart() { return pageStart; }
    public void setPageStart(int pageStart) { this.pageStart = pageStart; }
    public int getPageEnd() { return pageEnd; }
    public void setPageEnd(int pageEnd) { this.pageEnd = pageEnd; }
}
```
Add to `application.properties`:
```
# Full ESI universe/types list (ALL type_ids, published or not) backing the one-time ItemMasterSeeder -
# distinct from esi.page-start/page-end above, which bound the market-types list for one region only.
esi.universe.page-start=1
esi.universe.page-end=54
```
Add an `EsiPropertiesTest` case asserting `esi.universe.page-end` binds correctly (mirror the file's existing per-field binding assertions).

- [ ] **Step 6: Create `FakeUniverseEsiMarketClient`**

New hand-written `EsiMarketClient` test double (mirrors `FakeMarketGroupEsiMarketClient`'s shape), configurable with: a `Map<Integer, List<Integer>> typeIdsByPage` for `getUniverseTypeIds`, a `Set<Integer> failingTypeIds` for `getItemDetail`, and a `withDetailFailuresThenSuccess(typeId, failTimes, exception)`-style override for the retry proof. Every other `EsiMarketClient` method throws `UnsupportedOperationException` (not exercised by seeder tests).

- [ ] **Step 7: Write the failing `ItemMasterSeederTest` cases**

```java
class ItemMasterSeederTest {

    @Test
    void reconcileOnStartup_skipsEntirely_whenItemTableAlreadyHasAnyRows() {
        ItemRepository itemRepository = mock(ItemRepository.class);
        when(itemRepository.count()).thenReturn(1L);
        FakeUniverseEsiMarketClient fakeClient = new FakeUniverseEsiMarketClient(Map.of(), Set.of());
        ItemMasterSeeder seeder = new ItemMasterSeeder(fakeClient, itemRepository, properties());

        seeder.seedOnStartup(); // synchronous test-facing entry point; production dispatch is Step 9

        verify(itemRepository, never()).save(any());
    }

    @Test
    void seedOnStartup_savesOneItemPerTypeId_acrossConfiguredUniversePageRange() {
        ItemRepository itemRepository = mock(ItemRepository.class);
        when(itemRepository.count()).thenReturn(0L);
        FakeUniverseEsiMarketClient fakeClient = new FakeUniverseEsiMarketClient(
                Map.of(1, List.of(1, 2), 2, List.of(3)), Set.of());
        ItemMasterSeeder seeder = new ItemMasterSeeder(fakeClient, itemRepository, properties());

        seeder.seedOnStartup();

        ArgumentCaptor<Item> captor = ArgumentCaptor.forClass(Item.class);
        verify(itemRepository, times(3)).save(captor.capture());
        assertThat(captor.getAllValues()).extracting(Item::getType_id).containsExactlyInAnyOrder(1, 2, 3);
    }

    @Test
    void seedOnStartup_continuesAndStillSavesOtherTypeIds_whenOneTypeIdDetailCallFailsPermanently() {
        ItemRepository itemRepository = mock(ItemRepository.class);
        when(itemRepository.count()).thenReturn(0L);
        FakeUniverseEsiMarketClient fakeClient = new FakeUniverseEsiMarketClient(
                Map.of(1, List.of(1, 2, 3)), Set.of(2));
        ItemMasterSeeder seeder = new ItemMasterSeeder(fakeClient, itemRepository, properties());

        seeder.seedOnStartup();

        verify(itemRepository, times(2)).save(any());
    }

    @Test
    void onApplicationReady_returnsPromptly_dispatchingTheActualSeedToABackgroundThread() {
        ItemRepository itemRepository = mock(ItemRepository.class);
        when(itemRepository.count()).thenReturn(0L);
        FakeUniverseEsiMarketClient fakeClient = new FakeUniverseEsiMarketClient(
                Map.of(1, List.of(1)), Set.of(), /* perCallDelayMillis */ 2000);
        ItemMasterSeeder seeder = new ItemMasterSeeder(fakeClient, itemRepository, properties());

        long start = System.nanoTime();
        seeder.onApplicationReady(null);
        long elapsedMillis = (System.nanoTime() - start) / 1_000_000;

        assertThat(elapsedMillis).isLessThan(500);
    }

    private EsiProperties properties() {
        EsiProperties properties = new EsiProperties();
        properties.getUniverse().setPageStart(1);
        properties.getUniverse().setPageEnd(2);
        properties.getConcurrency().setMaxConcurrentTypeIdPulls(5);
        properties.getConcurrency().setErrorLimitRemainThreshold(0);
        properties.getConcurrency().setBackoffPauseMillis(1);
        properties.getConcurrency().setMaxBackoffIterations(1);
        properties.getConcurrency().setMaxCallRetries(0);
        properties.getConcurrency().setMaxSyncDurationMillis(60_000);
        return properties;
    }
}
```
(`FakeUniverseEsiMarketClient`'s optional 3rd/4th constructor args add a per-call `Thread.sleep` for the last test — mirror `FakeEsiMarketClient`'s existing `simulatedCallDelayMillis`/`sleepSilently()` pattern.)

- [ ] **Step 8: Run the tests, verify they fail** (class doesn't exist).

- [ ] **Step 9: Implement `ItemMasterSeeder`**

```java
@Component
public class ItemMasterSeeder {
    private static final Logger log = LoggerFactory.getLogger(ItemMasterSeeder.class);

    private final EsiMarketClient esiMarketClient;
    private final ItemRepository itemRepository;
    private final EsiProperties esiProperties;
    private final ExecutorService seedExecutor =
            Executors.newSingleThreadExecutor(r -> new Thread(r, "item-master-seeder"));

    public ItemMasterSeeder(EsiMarketClient esiMarketClient, ItemRepository itemRepository, EsiProperties esiProperties) {
        this.esiMarketClient = esiMarketClient;
        this.itemRepository = itemRepository;
        this.esiProperties = esiProperties;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady(ApplicationReadyEvent event) {
        // Dispatched to a dedicated background thread (Review Focus: a multi-minute seed must
        // never block the app from becoming ready) - this listener itself returns immediately.
        seedExecutor.execute(this::seedOnStartup);
    }

    @PreDestroy
    public void shutdown() {
        seedExecutor.shutdownNow();
    }

    // Package-visible test seam: lets ItemMasterSeederTest call the synchronous seeding logic
    // directly, without waiting on/asserting against the background executor's own scheduling.
    void seedOnStartup() {
        if (itemRepository.count() > 0) {
            log.info("Item table already has rows - skipping universe seed (idempotent by design)");
            return;
        }
        EsiRateLimiter rateLimiter = new EsiRateLimiter(esiProperties.getConcurrency());
        EsiCallRetrier callRetrier = new EsiCallRetrier(esiProperties.getConcurrency());
        List<Integer> typeIds = fetchAllUniverseTypeIds(rateLimiter, callRetrier);

        ExecutorService pullExecutor = Executors.newFixedThreadPool(esiProperties.getConcurrency().getMaxConcurrentTypeIdPulls());
        AtomicInteger failureCount = new AtomicInteger(0);
        for (Integer typeId : typeIds) {
            pullExecutor.execute(() -> seedOneTypeId(typeId, rateLimiter, callRetrier, failureCount));
        }
        pullExecutor.shutdown();
        awaitPullsFinished(pullExecutor);
        log.info("Item master seed complete: {} seeded, {} failed, out of {} universe type_ids",
                typeIds.size() - failureCount.get(), failureCount.get(), typeIds.size());
    }

    // ... fetchAllUniverseTypeIds (mirrors MarketItemSyncRunner.fetchAllTypeIds, calling
    // esiMarketClient.getUniverseTypeIds(page) across esiProperties.getUniverse().getPageStart()..
    // getPageEnd(), recording headers into rateLimiter exactly like MarketItemSyncRunner.fetchTypeIdPage),
    // seedOneTypeId (acquires rateLimiter, calls esiMarketClient.getItemDetail(typeId) gated through
    // callRetrier + rateLimiter.awaitErrorBudget() inside the retried lambda exactly like
    // MarketItemSyncRunner.callAndRecordErrorLimit, logs+counts a failure instead of throwing, saves
    // itemRepository.save(new Item(typeId, detail.getName(), detail.getGroup_id())) on success,
    // releases the permit in a finally block), and awaitPullsFinished (bounded by
    // esiProperties.getConcurrency().getMaxSyncDurationMillis(), shutdownNow()+bounded-await on
    // timeout/interrupt) all follow MarketItemSyncRunner's existing methods of the same shape/name
    // closely enough that the implementer should read that class alongside this one rather than
    // design these from scratch.
}
```

- [ ] **Step 10: Run the tests, verify they pass.**

- [ ] **Step 11: Run the full suite**

Run: `cd Eve_service/backend && JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 ./mvnw -o test`
Expected: PASS, 0 failures.

- [ ] **Step 12: Commit**

```bash
git add -A
git commit -m "Add idempotent startup seeder for the Item master table from ESI's universe/types (eve-031)"
```

---

## Task 5: Full regression + live manual verification + documentation

**Files:**
- Modify: `CLAUDE.md` (add an eve-031 bullet under Backend, matching the project's existing documentation convention for completed stories)
- No other files — this task is verification/documentation only.

**Interfaces:**
- Consumes: everything from Tasks 1–4.
- Produces: nothing new; this task is the acceptance gate.

- [ ] **Step 1: Run the full backend suite one more time from a clean state**

Run: `cd Eve_service/backend && JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 ./mvnw -o test`
Expected: PASS, 0 failures. Record the final test count (baseline was 221 before this plan; two tests were deleted in Task 2, several added across Tasks 1/3/4 — report the real number, don't assume it).

- [ ] **Step 2: Manually verify the seeder against `eve_db_test` (not the live stack)**

Build the real jar, point it at `eve_db_test` on a spare port (e.g. 8081), with `DROP TABLE IF EXISTS item_snapshot CASCADE; DROP TABLE IF EXISTS item CASCADE;` run first via `psql` so the schema recreates cleanly. Start the app and confirm via logs that the seeder ran and populated roughly 50,000+ `Item` rows (allow several minutes — see Review Focus on seeder duration). Restart the same app a second time and confirm via logs the seeder logged "already has rows - skipping" and did not re-run.

- [ ] **Step 3: Manually verify a real sync + the dashboard end to end**

With the seeded `Item` table in place, trigger `POST /market/sync` against the same `eve_db_test`-backed instance, wait for completion, then `GET /market/profits` and confirm: exactly one row per `type_id` (no duplicates), and `GET /market/items/{type_id}/history` still returns the expected point-per-day shape for a type_id with multiple same-day snapshots (run the sync twice back to back first to get 2 same-day `ItemSnapshot` rows for at least one item, confirming `ItemHistoryService`'s existing per-UTC-day reduction still collapses them to one point).

- [ ] **Step 4: Manually verify the frontend in a real browser**

Point a locally-run frontend dev server (or the existing `eve_frontend` container, rebuilt against this backend on a spare port — do not touch the live stack) at the `eve_db_test`-backed backend from Step 3. Load the dashboard and confirm no duplicate rows and no React duplicate-key console warnings (this closes eve-030 as a side effect, per the eve-031 card's own note — confirm it here rather than assuming it).

- [ ] **Step 5: Clean up**

Stop the throwaway instance, leave `eve_db_test` in whatever state is convenient for the next session (this plan does not require resetting it), and confirm the live `eve_backend`/`eve_frontend`/`eve_db` containers were never touched.

- [ ] **Step 6: Update `CLAUDE.md` and Trello**

Add an eve-031 bullet under the Backend section of `CLAUDE.md`, following this file's existing style for a completed story (what changed, why, test counts, what was manually verified, what's explicitly out of scope — e.g. no migration of old `eve_db` data, no frontend changes, the accepted partial-seed-then-skip-forever limitation). Move the eve-031 Trello card to "DONE (MERGED)" (or the project's equivalent list) once committed, and close eve-030 as superseded per its own "Supersedes/relates to" note.

- [ ] **Step 7: Final commit**

```bash
git add CLAUDE.md
git commit -m "Document eve-031 Item/ItemSnapshot DB redesign completion"
```
