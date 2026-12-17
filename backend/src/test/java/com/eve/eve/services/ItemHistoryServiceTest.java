package com.eve.eve.services;

import com.eve.eve.models.Item;
import com.eve.eve.models.ItemSnapshot;
import com.eve.eve.models.dto.ItemHistoryPointDto;
import com.eve.eve.repositories.ItemSnapshotRepository;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ItemSnapshotRepository is mocked (a thin JPA persistence port - a collaborator, not the logic
 * under test), the same pattern MarketItemSyncRunnerTest already uses for the same repository.
 */
class ItemHistoryServiceTest {

    private static final Item MASTER_ITEM = new Item(42, "Rifter", 1);

    @Test
    void getHistory_mapsRepositoryRowsToDtos_inRepositoryOrder() {
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        Date date1 = new Date(1_700_000_000_000L);
        Date date2 = new Date(1_700_086_400_000L);
        when(itemSnapshotRepository.findHistorySince(anyInt(), any(), any()))
                .thenReturn(List.of(
                        new ItemSnapshot(MASTER_ITEM, date1, 10.0, 20.0, 100.0, 1, 1.0, 10.0, "jita"),
                        new ItemSnapshot(MASTER_ITEM, date2, 11.0, 21.0, 90.0, 1, 1.0, 11.0, "jita")));
        ItemHistoryService service = new ItemHistoryService(itemSnapshotRepository, new com.eve.eve.config.EsiProperties());

        List<ItemHistoryPointDto> result = service.getHistory(42, 7, "jita");

        assertThat(result).hasSize(2);
        assertThat(result.get(0).getName()).isEqualTo("Rifter");
        assertThat(result.get(0).getBuyPrice()).isEqualTo(10.0);
        assertThat(result.get(0).getSellPrice()).isEqualTo(20.0);
        assertThat(result.get(0).getPercentageProfit()).isEqualTo(100.0);
        assertThat(result.get(0).getCashFlow()).isEqualTo(10.0);
        assertThat(result.get(0).getDate()).isEqualTo(date1.toInstant().toString());
        assertThat(result.get(1).getBuyPrice()).isEqualTo(11.0);
    }

    @Test
    void getHistory_reducesToOnlyTheLatestPointPerCalendarDay_whenTwoSnapshotsExistForTheSameDay() {
        // Two real snapshots on the same UTC calendar day (e.g. the 4x-daily cron) must collapse
        // to just the later one for display, even though the DB legitimately holds both rows.
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        Date earlierSameDay = new Date(1_700_000_000_000L); // 2023-11-14T22:13:20Z
        Date laterSameDay = new Date(1_700_000_000_000L + 3_600_000L); // +1h, same UTC day
        when(itemSnapshotRepository.findHistorySince(anyInt(), any(), any()))
                .thenReturn(List.of(
                        new ItemSnapshot(MASTER_ITEM, earlierSameDay, 10.0, 20.0, 100.0, 1, 1.0, 10.0, "jita"),
                        new ItemSnapshot(MASTER_ITEM, laterSameDay, 15.0, 25.0, 66.0, 1, 1.0, 15.0, "jita")));
        ItemHistoryService service = new ItemHistoryService(itemSnapshotRepository, new com.eve.eve.config.EsiProperties());

        List<ItemHistoryPointDto> result = service.getHistory(42, 7, "jita");

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getBuyPrice()).isEqualTo(15.0);
        assertThat(result.get(0).getDate()).isEqualTo(laterSameDay.toInstant().toString());
    }

    @Test
    void getHistory_returnsEmptyList_whenRepositoryHasNoRowsForTypeId() {
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        when(itemSnapshotRepository.findHistorySince(anyInt(), any(), any()))
                .thenReturn(List.of());
        ItemHistoryService service = new ItemHistoryService(itemSnapshotRepository, new com.eve.eve.config.EsiProperties());

        List<ItemHistoryPointDto> result = service.getHistory(999, 7, "jita");

        assertThat(result).isEmpty();
    }

    @Test
    void getHistory_queriesTheRepositoryWithACutoffApproximatelyDaysAgo() {
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        when(itemSnapshotRepository.findHistorySince(anyInt(), any(), any()))
                .thenReturn(List.of());
        ItemHistoryService service = new ItemHistoryService(itemSnapshotRepository, new com.eve.eve.config.EsiProperties());

        service.getHistory(7, 7, "jita");

        org.mockito.ArgumentCaptor<Date> cutoffCaptor = org.mockito.ArgumentCaptor.forClass(Date.class);
        verify(itemSnapshotRepository).findHistorySince(org.mockito.ArgumentMatchers.eq(7), org.mockito.ArgumentMatchers.eq("jita"), cutoffCaptor.capture());
        long expectedCutoffMillis = System.currentTimeMillis() - (7L * 24 * 60 * 60 * 1000);
        assertThat(cutoffCaptor.getValue().getTime()).isCloseTo(expectedCutoffMillis, org.assertj.core.data.Offset.offset(5000L));
    }

    @Test
    void getHistory_throwsUnknownHubException_whenHubDoesNotMatchAnyConfiguredHub() {
        ItemSnapshotRepository itemSnapshotRepository = mock(ItemSnapshotRepository.class);
        ItemHistoryService service = new ItemHistoryService(itemSnapshotRepository, new com.eve.eve.config.EsiProperties());

        assertThatThrownBy(() -> service.getHistory(42, 7, "notarealhub"))
                .isInstanceOf(UnknownHubException.class)
                .hasMessageContaining("notarealhub");
    }
}
