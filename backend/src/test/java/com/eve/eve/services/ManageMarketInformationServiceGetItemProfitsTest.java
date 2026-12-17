package com.eve.eve.services;

import com.eve.eve.models.Item;
import com.eve.eve.models.ItemSnapshot;
import com.eve.eve.models.dto.ItemProfitsPageDto;
import com.eve.eve.repositories.ItemRepository;
import com.eve.eve.repositories.ItemSnapshotRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
class ManageMarketInformationServiceGetItemProfitsTest {

    @Autowired
    private ItemRepository itemRepository;

    @Autowired
    private ItemSnapshotRepository itemSnapshotRepository;

    @Autowired
    private ManageMarketInformationService manageMarketInformationService;

    // eve-042: the dashboard reads is_latest rows; a sync sets them right after saving, so every
    // fixture does the same.
    @Autowired
    private SnapshotLatestMarker snapshotLatestMarker;

    @BeforeEach
    void clearItems() {
        itemSnapshotRepository.deleteAll();
        itemRepository.deleteAll();
    }

    @AfterEach
    void cleanupItems() {
        itemSnapshotRepository.deleteAll();
        itemRepository.deleteAll();
    }

    /**
     * eve-031: GetItemProfits now reads ItemSnapshot (joined to its Item master), not Item
     * directly - every fixture seed needs both rows. Mirrors the old single-Item-save call sites
     * exactly (same parameter order as the old 10-arg Item constructor) so every test below only
     * needed this one seam changed.
     */
    private void saveItemWithSnapshot(int typeId, int groupId, String name, double buyPrice, double sellPrice,
                                       double percentageProfit, Date date, int orderCount, double volume, double cashFlow) {
        Item item = itemRepository.save(new Item(typeId, name, groupId));
        itemSnapshotRepository.save(new ItemSnapshot(item, date, buyPrice, sellPrice, percentageProfit, orderCount, volume, cashFlow, "jita"));
        snapshotLatestMarker.markLatest("jita");
    }

    @Test
    void returnsMappedDtoAndPageMetadata_whenSingleItemPersisted() {
        saveItemWithSnapshot(587, 18, "Rifter", 100.0, 150.0, 50.0, new Date(), 5, 10.0, 1500.0);

        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
                null, null, null, null, null, null, null, null, "jita");

        assertThat(result.getContent()).hasSize(1);
        assertThat(result.getContent().get(0).getTypeId()).isEqualTo(587);
        assertThat(result.getContent().get(0).getName()).isEqualTo("Rifter");
        assertThat(result.getContent().get(0).getBuyPrice()).isEqualTo(100.0);
        assertThat(result.getContent().get(0).getSellPrice()).isEqualTo(150.0);
        assertThat(result.getContent().get(0).getSpreadPercent()).isEqualTo(50.0);
        assertThat(result.getContent().get(0).getDailyCashFlow()).isEqualTo(1500.0);
        assertThat(result.getPage()).isEqualTo(0);
        assertThat(result.getSize()).isEqualTo(20);
        assertThat(result.getTotalElements()).isEqualTo(1);
    }

    @Test
    void returnsEmptyContentAndZeroTotal_whenNoItemsPersisted() {
        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
                null, null, null, null, null, null, null, null, "jita");

        assertThat(result.getContent()).isEmpty();
        assertThat(result.getTotalElements()).isEqualTo(0);
        assertThat(result.getPage()).isEqualTo(0);
        assertThat(result.getSize()).isEqualTo(20);
    }

    @Test
    void returnsSecondPage_whenRequestedPageIndexIsOne() {
        saveItemWithSnapshot(1, 1, "Item A", 10.0, 20.0, 100.0, new Date(), 1, 1.0, 20.0);
        saveItemWithSnapshot(2, 1, "Item B", 30.0, 40.0, 33.3, new Date(), 1, 1.0, 40.0);

        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(1, 1, null, null, null,
                null, null, null, null, null, null, null, null, "jita");

        assertThat(result.getContent()).hasSize(1);
        assertThat(result.getContent().get(0).getName()).isEqualTo("Item B");
        assertThat(result.getPage()).isEqualTo(1);
        assertThat(result.getSize()).isEqualTo(1);
        assertThat(result.getTotalElements()).isEqualTo(2);
    }

    @Test
    void filtersItemsByName_whenQIsSubstringOfName() {
        saveItemWithSnapshot(1, 1, "Rifter", 10.0, 20.0, 100.0, new Date(), 1, 1.0, 20.0);
        saveItemWithSnapshot(2, 1, "Rookie Ship", 30.0, 40.0, 33.3, new Date(), 1, 1.0, 40.0);

        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, "ift", null, null,
                null, null, null, null, null, null, null, null, "jita");

        assertThat(result.getContent()).hasSize(1);
        assertThat(result.getContent().get(0).getName()).isEqualTo("Rifter");
        assertThat(result.getTotalElements()).isEqualTo(1);
    }

    @Test
    void filtersItemsByNameCaseInsensitive_whenQProvided() {
        saveItemWithSnapshot(1, 1, "Rifter", 10.0, 20.0, 100.0, new Date(), 1, 1.0, 20.0);
        saveItemWithSnapshot(2, 1, "Rookie Ship", 30.0, 40.0, 33.3, new Date(), 1, 1.0, 40.0);

        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, "rIfTeR", null, null,
                null, null, null, null, null, null, null, null, "jita");

        assertThat(result.getContent()).hasSize(1);
        assertThat(result.getContent().get(0).getName()).isEqualTo("Rifter");
    }

    @Test
    void returnsAllItems_whenQIsBlankOrWhitespaceOnly() {
        saveItemWithSnapshot(1, 1, "Rifter", 10.0, 20.0, 100.0, new Date(), 1, 1.0, 20.0);
        saveItemWithSnapshot(2, 1, "Rookie Ship", 30.0, 40.0, 33.3, new Date(), 1, 1.0, 40.0);

        ItemProfitsPageDto blankResult = manageMarketInformationService.GetItemProfits(0, 20, "", null, null,
                null, null, null, null, null, null, null, null, "jita");
        ItemProfitsPageDto whitespaceResult = manageMarketInformationService.GetItemProfits(0, 20, "   ", null, null,
                null, null, null, null, null, null, null, null, "jita");

        assertThat(blankResult.getTotalElements()).isEqualTo(2);
        assertThat(whitespaceResult.getTotalElements()).isEqualTo(2);
    }

    @Test
    void returnsEmptyContent_whenQMatchesNoItemName() {
        saveItemWithSnapshot(1, 1, "Rifter", 10.0, 20.0, 100.0, new Date(), 1, 1.0, 20.0);

        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, "Vindicator", null, null,
                null, null, null, null, null, null, null, null, "jita");

        assertThat(result.getContent()).isEmpty();
        assertThat(result.getTotalElements()).isEqualTo(0);
    }

    @Test
    void treatsUnderscoreAsLiteralCharacter_notWildcard_whenQContainsUnderscore() {
        saveItemWithSnapshot(1, 1, "Rifter", 10.0, 20.0, 100.0, new Date(), 1, 1.0, 20.0);
        saveItemWithSnapshot(2, 1, "Ri_ter", 10.0, 20.0, 100.0, new Date(), 1, 1.0, 20.0);

        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, "_", null, null,
                null, null, null, null, null, null, null, null, "jita");

        assertThat(result.getContent()).extracting("name").containsExactly("Ri_ter");
    }

    @Test
    void filtersAndSortsTogether_whenQAndSortBothProvided() {
        saveItemWithSnapshot(1, 1, "Rifter A", 10.0, 20.0, 50.0, new Date(), 1, 1.0, 20.0);
        saveItemWithSnapshot(2, 1, "Rifter B", 10.0, 20.0, 90.0, new Date(), 1, 1.0, 20.0);
        saveItemWithSnapshot(3, 1, "Rookie Ship", 10.0, 20.0, 10.0, new Date(), 1, 1.0, 20.0);

        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, "Rifter", "spreadPercent", "desc",
                null, null, null, null, null, null, null, null, "jita");

        assertThat(result.getContent()).extracting("name").containsExactly("Rifter B", "Rifter A");
        assertThat(result.getTotalElements()).isEqualTo(2);
    }

    // Fixture note: percentageProfit and cashFlow are deliberately scrambled relative to each
    // other AND relative to id/insertion order below, so a copy-paste mapping bug (sorting by
    // the wrong field) or a dropped sort (silently falling back to id order) changes the
    // expected result in every test, not just some of them.
    private void saveSpreadPercentScrambledFixture() {
        saveItemWithSnapshot(1, 1, "Item One", 10.0, 20.0, 50.0, new Date(), 1, 1.0, 5.0);
        saveItemWithSnapshot(2, 1, "Item Two", 10.0, 20.0, 10.0, new Date(), 1, 1.0, 90.0);
        saveItemWithSnapshot(3, 1, "Item Three", 10.0, 20.0, 30.0, new Date(), 1, 1.0, 40.0);
    }

    @Test
    void sortsBySpreadPercentAscending_whenSortIsSpreadPercentAndOrderIsAsc() {
        saveSpreadPercentScrambledFixture();

        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, null, "spreadPercent", "asc",
                null, null, null, null, null, null, null, null, "jita");

        assertThat(result.getContent()).extracting("name").containsExactly("Item Two", "Item Three", "Item One");
    }

    @Test
    void sortsBySpreadPercentDescending_whenSortIsSpreadPercentAndOrderIsDesc() {
        saveSpreadPercentScrambledFixture();

        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, null, "spreadPercent", "desc",
                null, null, null, null, null, null, null, null, "jita");

        assertThat(result.getContent()).extracting("name").containsExactly("Item One", "Item Three", "Item Two");
    }

    @Test
    void sortsAscendingByDefault_whenSortGivenAndOrderAbsent() {
        saveSpreadPercentScrambledFixture();

        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, null, "spreadPercent", null,
                null, null, null, null, null, null, null, null, "jita");

        assertThat(result.getContent()).extracting("name").containsExactly("Item Two", "Item Three", "Item One");
    }

    @Test
    void acceptsOrderCaseInsensitively_whenOrderCaseVaries() {
        saveSpreadPercentScrambledFixture();

        ItemProfitsPageDto upper = manageMarketInformationService.GetItemProfits(0, 20, null, "spreadPercent", "DESC",
                null, null, null, null, null, null, null, null, "jita");
        ItemProfitsPageDto mixed = manageMarketInformationService.GetItemProfits(0, 20, null, "spreadPercent", "Asc",
                null, null, null, null, null, null, null, null, "jita");

        assertThat(upper.getContent()).extracting("name").containsExactly("Item One", "Item Three", "Item Two");
        assertThat(mixed.getContent()).extracting("name").containsExactly("Item Two", "Item Three", "Item One");
    }

    // percentageProfit values here are deliberately NOT the exact reverse of the cashFlow
    // ranking (unlike a naive mirror of saveSpreadPercentScrambledFixture would be), so a
    // double fault (wrong field AND inverted direction) can't coincidentally pass: cashFlow
    // ascending is [Two, Three, One], cashFlow descending is [One, Three, Two], and
    // percentageProfit ascending/descending are [Three, One, Two] / [Two, One, Three] -
    // none of those four orderings match each other.
    private void saveDailyCashFlowScrambledFixture() {
        saveItemWithSnapshot(1, 1, "Item One", 10.0, 20.0, 2.0, new Date(), 1, 1.0, 50.0);
        saveItemWithSnapshot(2, 1, "Item Two", 10.0, 20.0, 3.0, new Date(), 1, 1.0, 10.0);
        saveItemWithSnapshot(3, 1, "Item Three", 10.0, 20.0, 1.0, new Date(), 1, 1.0, 30.0);
    }

    @Test
    void sortsByDailyCashFlowAscending_whenSortIsDailyCashFlowAndOrderIsAsc() {
        saveDailyCashFlowScrambledFixture();

        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, null, "dailyCashFlow", "asc",
                null, null, null, null, null, null, null, null, "jita");

        assertThat(result.getContent()).extracting("name").containsExactly("Item Two", "Item Three", "Item One");
    }

    @Test
    void sortsByDailyCashFlowDescending_whenSortIsDailyCashFlowAndOrderIsDesc() {
        saveDailyCashFlowScrambledFixture();

        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, null, "dailyCashFlow", "desc",
                null, null, null, null, null, null, null, null, "jita");

        assertThat(result.getContent()).extracting("name").containsExactly("Item One", "Item Three", "Item Two");
    }

    @Test
    void keepsDefaultIdOrder_whenSortIsAbsentEvenThoughOtherFieldsAreScrambled() {
        saveSpreadPercentScrambledFixture();

        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
                null, null, null, null, null, null, null, null, "jita");

        assertThat(result.getContent()).extracting("name").containsExactly("Item One", "Item Two", "Item Three");
    }

    @Test
    void ignoresOrder_whenSortIsAbsentButOrderIsValid() {
        saveSpreadPercentScrambledFixture();

        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, null, null, "desc",
                null, null, null, null, null, null, null, null, "jita");

        assertThat(result.getContent()).extracting("name").containsExactly("Item One", "Item Two", "Item Three");
    }

    @Test
    void throwsInvalidProfitQueryException_whenSortValueIsUnrecognized() {
        assertThatThrownBy(() -> manageMarketInformationService.GetItemProfits(0, 20, null, "notAField", "asc",
                null, null, null, null, null, null, null, null, "jita"))
                .isInstanceOf(InvalidProfitQueryException.class)
                .hasMessageContaining("sort must be one of");
    }

    @Test
    void throwsInvalidProfitQueryException_whenSortValueHasWrongCase() {
        assertThatThrownBy(() -> manageMarketInformationService.GetItemProfits(0, 20, null, "SpreadPercent", "asc",
                null, null, null, null, null, null, null, null, "jita"))
                .isInstanceOf(InvalidProfitQueryException.class)
                .hasMessageContaining("sort must be one of");
    }

    @Test
    void appliesIdAscendingTiebreaker_whenSortedFieldValuesAreEqual() {
        saveItemWithSnapshot(1, 1, "Item One", 10.0, 20.0, 42.0, new Date(), 1, 1.0, 20.0);
        saveItemWithSnapshot(2, 1, "Item Two", 10.0, 20.0, 42.0, new Date(), 1, 1.0, 20.0);

        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, null, "spreadPercent", "desc",
                null, null, null, null, null, null, null, null, "jita");

        assertThat(result.getContent()).extracting("name").containsExactly("Item One", "Item Two");
    }

    @Test
    void throwsInvalidProfitQueryException_whenOrderValueIsInvalid() {
        assertThatThrownBy(() -> manageMarketInformationService.GetItemProfits(0, 20, null, "spreadPercent", "sideways",
                null, null, null, null, null, null, null, null, "jita"))
                .isInstanceOf(InvalidProfitQueryException.class)
                .hasMessageContaining("order must be asc or desc");
    }

    @Test
    void throwsInvalidProfitQueryException_whenOrderValueIsInvalidAndSortIsAbsent() {
        assertThatThrownBy(() -> manageMarketInformationService.GetItemProfits(0, 20, null, null, "sideways",
                null, null, null, null, null, null, null, null, "jita"))
                .isInstanceOf(InvalidProfitQueryException.class)
                .hasMessageContaining("order must be asc or desc");
    }

    // --- Range filters (eve-013) ---

    private void saveRangeFilterFixture() {
        saveItemWithSnapshot(1, 1, "Item A", 10.0, 20.0, 50.0, new Date(), 1, 1.0, 100.0);
        saveItemWithSnapshot(2, 1, "Item B", 20.0, 30.0, 60.0, new Date(), 1, 1.0, 200.0);
        saveItemWithSnapshot(3, 1, "Item C", 30.0, 40.0, 70.0, new Date(), 1, 1.0, 300.0);
    }

    @Test
    void filtersItemsByBuyPriceRange_whenBuyPriceMinAndMaxGiven() {
        saveRangeFilterFixture();

        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
                15.0, 25.0, null, null, null, null, null, null, "jita");

        assertThat(result.getContent()).extracting("name").containsExactly("Item B");
    }

    @Test
    void includesBoundaryValues_whenBuyPriceEqualsMinAndMax() {
        saveRangeFilterFixture();

        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
                10.0, 10.0, null, null, null, null, null, null, "jita");

        assertThat(result.getContent()).extracting("name").containsExactly("Item A");
    }

    @Test
    void filtersItemsBySellPriceMinOnly_whenSellPriceMaxIsAbsent() {
        saveRangeFilterFixture();

        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
                null, null, 25.0, null, null, null, null, null, "jita");

        assertThat(result.getContent()).extracting("name").containsExactlyInAnyOrder("Item B", "Item C");
    }

    @Test
    void filtersItemsBySellPriceMaxOnly_whenSellPriceMinIsAbsent() {
        saveRangeFilterFixture();

        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
                null, null, null, 25.0, null, null, null, null, "jita");

        assertThat(result.getContent()).extracting("name").containsExactly("Item A");
    }

    @Test
    void filtersItemsBySpreadPercentRange_whenSpreadPercentMinAndMaxGiven() {
        saveRangeFilterFixture();

        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
                null, null, null, null, 55.0, 65.0, null, null, "jita");

        assertThat(result.getContent()).extracting("name").containsExactly("Item B");
    }

    @Test
    void filtersItemsByCashFlowRange_whenCashFlowMinAndMaxGiven() {
        saveRangeFilterFixture();

        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
                null, null, null, null, null, null, 150.0, 250.0, "jita");

        assertThat(result.getContent()).extracting("name").containsExactly("Item B");
    }

    @Test
    void combinesRangeFilterWithQ_usingAndSemantics() {
        saveItemWithSnapshot(1, 1, "Rifter One", 10.0, 20.0, 50.0, new Date(), 1, 1.0, 20.0);
        saveItemWithSnapshot(2, 1, "Rifter Two", 30.0, 40.0, 50.0, new Date(), 1, 1.0, 20.0);
        saveItemWithSnapshot(3, 1, "Rookie Ship", 10.0, 20.0, 50.0, new Date(), 1, 1.0, 20.0);

        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, "Rifter", null, null,
                null, 20.0, null, null, null, null, null, null, "jita");

        assertThat(result.getContent()).extracting("name").containsExactly("Rifter One");
    }

    @Test
    void combinesTwoRangeFiltersAcrossDifferentFields_usingAndSemantics() {
        saveItemWithSnapshot(1, 1, "Item X", 10.0, 50.0, 50.0, new Date(), 1, 1.0, 20.0);
        saveItemWithSnapshot(2, 1, "Item Y", 10.0, 10.0, 50.0, new Date(), 1, 1.0, 20.0);
        saveItemWithSnapshot(3, 1, "Item Z", 50.0, 50.0, 50.0, new Date(), 1, 1.0, 20.0);

        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
                null, 20.0, 40.0, null, null, null, null, null, "jita");

        assertThat(result.getContent()).extracting("name").containsExactly("Item X");
    }

    @Test
    void returnsEmptyContent_whenNoItemMatchesRangeFilter() {
        saveRangeFilterFixture();

        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
                1000.0, 2000.0, null, null, null, null, null, null, "jita");

        assertThat(result.getContent()).isEmpty();
        assertThat(result.getTotalElements()).isEqualTo(0);
    }

    @Test
    void throwsInvalidProfitQueryException_whenBuyPriceMinGreaterThanMax() {
        assertThatThrownBy(() -> manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
                50.0, 10.0, null, null, null, null, null, null, "jita"))
                .isInstanceOf(InvalidProfitQueryException.class)
                .hasMessageContaining("buyPriceMin")
                .hasMessageContaining("buyPriceMax");
    }

    @Test
    void throwsInvalidProfitQueryException_whenSellPriceMinGreaterThanMax() {
        assertThatThrownBy(() -> manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
                null, null, 50.0, 10.0, null, null, null, null, "jita"))
                .isInstanceOf(InvalidProfitQueryException.class)
                .hasMessageContaining("sellPriceMin")
                .hasMessageContaining("sellPriceMax");
    }

    @Test
    void throwsInvalidProfitQueryException_whenSpreadPercentMinGreaterThanMax() {
        assertThatThrownBy(() -> manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
                null, null, null, null, 50.0, 10.0, null, null, "jita"))
                .isInstanceOf(InvalidProfitQueryException.class)
                .hasMessageContaining("spreadPercentMin")
                .hasMessageContaining("spreadPercentMax");
    }

    @Test
    void throwsInvalidProfitQueryException_whenCashFlowMinGreaterThanMax() {
        assertThatThrownBy(() -> manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
                null, null, null, null, null, null, 50.0, 10.0, "jita"))
                .isInstanceOf(InvalidProfitQueryException.class)
                .hasMessageContaining("cashFlowMin")
                .hasMessageContaining("cashFlowMax");
    }

    private static Date daysAgo(int days) {
        return Date.from(Instant.now().minus(days, ChronoUnit.DAYS).truncatedTo(ChronoUnit.DAYS));
    }

    @Test
    void returnsOnlyTheLatestSnapshot_whenAnItemHasMultipleSnapshotsAcrossDays() {
        Item item = itemRepository.save(new Item(42, "Rifter", 1));
        itemSnapshotRepository.save(new ItemSnapshot(item, daysAgo(2), 10.0, 20.0, 50.0, 1, 1.0, 100.0, "jita"));
        itemSnapshotRepository.save(new ItemSnapshot(item, daysAgo(0), 12.0, 24.0, 100.0, 1, 1.0, 200.0, "jita"));
        snapshotLatestMarker.markLatest("jita");

        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
                null, null, null, null, null, null, null, null, "jita");

        assertThat(result.getContent()).hasSize(1);
        assertThat(result.getContent().get(0).getBuyPrice()).isEqualTo(12.0);
        assertThat(result.getTotalElements()).isEqualTo(1);
    }

    @Test
    void returnsExactlyOneRowPerItem_whenTwoSnapshotsShareAnIdenticalMillisecondDate() {
        // Regression pin for the Review Focus tie case: MAX(id), not MAX(date), must break the tie.
        Item item = itemRepository.save(new Item(43, "Scout", 1));
        Date sameInstant = new Date(1_700_000_000_000L);
        itemSnapshotRepository.save(new ItemSnapshot(item, sameInstant, 1.0, 2.0, 50.0, 1, 1.0, 10.0, "jita"));
        ItemSnapshot secondSameInstant = itemSnapshotRepository.save(
                new ItemSnapshot(item, sameInstant, 3.0, 4.0, 60.0, 1, 1.0, 20.0, "jita"));
        snapshotLatestMarker.markLatest("jita");

        ItemProfitsPageDto result = manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
                null, null, null, null, null, null, null, null, "jita");

        assertThat(result.getContent()).hasSize(1);
        assertThat(result.getContent().get(0).getBuyPrice()).isEqualTo(3.0); // the higher-id (later-inserted) row wins
    }

    @Test
    void returnsEachHubsOwnLatestSnapshot_whenTheSameItemHasSnapshotsAtTwoDifferentHubs() {
        // eve-034 core regression: the "latest snapshot per item" subquery (MAX(id)) must be
        // scoped per (item, hub). Before this fix it was scoped per item only, so a NEWER snapshot
        // saved under a DIFFERENT hub could shadow an older, but still-latest-for-its-own-hub,
        // snapshot - or vice versa, whichever hub happened to get the higher id. Insertion order
        // deliberately makes amarr's row the higher id, to prove jita's query path isn't the one
        // that happens to win by coincidence.
        Item item = itemRepository.save(new Item(44, "Punisher", 1));
        itemSnapshotRepository.save(new ItemSnapshot(item, new Date(), 10.0, 20.0, 100.0, 1, 1.0, 10.0, "jita"));
        itemSnapshotRepository.save(new ItemSnapshot(item, new Date(), 999.0, 1999.0, 1.0, 1, 1.0, 999.0, "amarr"));
        snapshotLatestMarker.markLatest("jita");
        snapshotLatestMarker.markLatest("amarr");

        ItemProfitsPageDto jitaResult = manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
                null, null, null, null, null, null, null, null, "jita");
        ItemProfitsPageDto amarrResult = manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
                null, null, null, null, null, null, null, null, "amarr");

        assertThat(jitaResult.getContent()).hasSize(1);
        assertThat(jitaResult.getContent().get(0).getBuyPrice()).isEqualTo(10.0);
        assertThat(amarrResult.getContent()).hasSize(1);
        assertThat(amarrResult.getContent().get(0).getBuyPrice()).isEqualTo(999.0);
    }

    @Test
    void getItemProfits_throwsUnknownHubException_whenHubDoesNotMatchAnyConfiguredHub() {
        assertThatThrownBy(() -> manageMarketInformationService.GetItemProfits(0, 20, null, null, null,
                null, null, null, null, null, null, null, null, "notarealhub"))
                .isInstanceOf(UnknownHubException.class)
                .hasMessageContaining("notarealhub");
    }
}
