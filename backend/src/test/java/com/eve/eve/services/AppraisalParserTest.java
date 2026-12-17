package com.eve.eve.services;

import com.eve.eve.services.AppraisalParser.Line;
import com.eve.eve.services.AppraisalParser.Reading;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AppraisalParserTest {

    private static List<Reading> readings(String text) {
        List<Line> lines = AppraisalParser.parse(text);
        assertThat(lines).hasSize(1);
        return lines.get(0).readings();
    }

    @Test
    void inventoryRow_readsNameAndQuantityFromTheFirstTwoColumns() {
        assertThat(readings("Tritanium\t1,000\tMineral\t\tMaterial\t10 m3\t5,000.00 ISK"))
                .containsExactly(new Reading("Tritanium", 1000));
    }

    @Test
    void inventoryRow_withAnEmptyQuantity_countsOne() {
        assertThat(readings("Rifter\t\tFrigate\tShip\t27,289 m3"))
                .containsExactly(new Reading("Rifter", 1));
    }

    @Test
    void quantityFirst_inEveryCargoScanAndMultiplierShape() {
        assertThat(readings("10 x Tritanium")).contains(new Reading("Tritanium", 10));
        assertThat(readings("10x Tritanium")).contains(new Reading("Tritanium", 10));
        assertThat(readings("10 Tritanium")).contains(new Reading("Tritanium", 10));
    }

    @Test
    void quantityLast_inEveryShape() {
        assertThat(readings("Tritanium x10")).contains(new Reading("Tritanium", 10));
        assertThat(readings("Tritanium x 10")).contains(new Reading("Tritanium", 10));
        assertThat(readings("Tritanium 1 000")).contains(new Reading("Tritanium", 1000));
    }

    @Test
    void wholeLineComesFirst_soANameEndingInANumberStillMatches() {
        assertThat(readings("Hornet EC-300 5").get(0)).isEqualTo(new Reading("Hornet EC-300 5", 1));
        assertThat(readings("Hornet EC-300 5")).contains(new Reading("Hornet EC-300", 5));
    }

    @Test
    void eft_shipHeaderIsTheShip_emptySlotsAreSkipped_chargesAreIgnored() {
        List<Line> lines = AppraisalParser.parse("""
                [Rifter, My fit]
                [Empty High slot]
                Light Missile Launcher II, Scourge Light Missile
                Hobgoblin I x5
                """);
        assertThat(lines.get(0).readings()).containsExactly(new Reading("Rifter", 1));
        assertThat(lines.get(1).readings()).isEmpty();
        assertThat(lines.get(2).readings()).contains(new Reading("Light Missile Launcher II", 1));
        assertThat(lines.get(3).readings()).contains(new Reading("Hobgoblin I", 5));
    }

    @Test
    void blankLinesAndNonBreakingSpacesAreHandled() {
        List<Line> lines = AppraisalParser.parse("\r\n  Tritanium x 5  \r\n\r\n");
        assertThat(lines).hasSize(1);
        assertThat(lines.get(0).readings()).contains(new Reading("Tritanium", 5));
    }

    @Test
    void trailingAsteriskFromTheGamesCopy_isDroppedFromTheName() {
        assertThat(readings("Tritanium*	25821")).containsExactly(new Reading("Tritanium", 25821));
        assertThat(readings("Torpedo Launcher II*	")).containsExactly(new Reading("Torpedo Launcher II", 1));
        assertThat(readings("Mexallon*    2286")).contains(new Reading("Mexallon", 2286));
    }

    @Test
    void parseQuantity_acceptsThousandSeparators_andRejectsWords() {
        assertThat(AppraisalParser.parseQuantity("1,234,567")).isEqualTo(1_234_567L);
        assertThat(AppraisalParser.parseQuantity("1.234")).isEqualTo(1234L);
        assertThat(AppraisalParser.parseQuantity("Mineral")).isNull();
        assertThat(AppraisalParser.parseQuantity("")).isNull();
    }
}
