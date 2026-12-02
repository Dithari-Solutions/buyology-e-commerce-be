package com.buyology.ecommerce.distributor.sellout;

import com.buyology.ecommerce.distributor.sellout.SellOutDtos.DraftLine;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.LineProblem;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.LineView;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

/** The line rules of the dashboard's sell-out/validation.ts, on the server. */
class SellOutLinesTest {

    private static final String RESELLER = UUID.randomUUID().toString();
    private static final Function<String, String> CATALOG = sku -> Map.of("dth-a", "DTH-A", "dth-b", "DTH-B").get(sku.toLowerCase());

    private static SellOutLines.Check check(DraftLine... lines) {
        return SellOutLines.check(List.of(lines), CATALOG, Set.of(RESELLER));
    }

    private static DraftLine line(String sku, String sold, String onHand, String reseller) {
        return new DraftLine(sku, sold, onHand, reseller, null);
    }

    @Test
    void countsMustBeWholeNonNegativeAndBounded() {
        assertThat(SellOutLines.parseCount(" 12 ").value()).isEqualTo(12);
        assertThat(SellOutLines.parseCount("+7").value()).isEqualTo(7);
        assertThat(SellOutLines.parseCount("").code()).isEqualTo("required");
        assertThat(SellOutLines.parseCount("-3").code()).isEqualTo("negative");
        assertThat(SellOutLines.parseCount("1.5").code()).isEqualTo("not_whole");
        assertThat(SellOutLines.parseCount("ten").code()).isEqualTo("not_number");
        assertThat(SellOutLines.parseCount("1000001").code()).isEqualTo("too_large");
        assertThat(SellOutLines.parseCount("99999999999999999999").code()).isEqualTo("too_large");
    }

    @Test
    void aCleanReportUsesTheCatalogSpelling() {
        SellOutLines.Check check = check(line("dth-a", "5", "10", ""), line("DTH-A", "3", "0", RESELLER), line(" ", "", "", ""));
        assertThat(check.problems()).isEmpty();
        assertThat(check.lines()).containsExactly(new LineView("DTH-A", 5, 10, null),
                new LineView("DTH-A", 3, 0, UUID.fromString(RESELLER)));
        assertThat(check.empty()).isFalse();
    }

    @Test
    void reportsEachProblemAgainstItsLineAndField() {
        SellOutLines.Check check = check(
                line("", "1", "1", ""),
                line("NOPE", "x", "-1", ""),
                line("DTH-B", "1", "4", ""),
                line("DTH-B", "2", "0", ""),
                line("DTH-B", "1", "5", RESELLER),
                line("DTH-A", "1", "0", "not-a-reseller"));
        assertThat(check.problems()).containsExactly(
                new LineProblem(0, "sku", "required", null),
                new LineProblem(1, "sku", "unknown_sku", "NOPE"),
                new LineProblem(1, "unitsSold", "not_number", null),
                new LineProblem(1, "unitsOnHand", "negative", null),
                new LineProblem(3, "sku", "duplicate", "DTH-B"),
                new LineProblem(4, "unitsOnHand", "on_hand_repeated", "DTH-B"),
                new LineProblem(5, "reseller", "unknown_reseller", "not-a-reseller"));
    }

    @Test
    void anImportedResellerThatMatchedNothingIsAProblem() {
        SellOutLines.Check check = check(new DraftLine("DTH-A", "1", "0", "", "Unknown Shop"));
        assertThat(check.problems()).containsExactly(new LineProblem(0, "reseller", "unknown_reseller", "Unknown Shop"));
    }

    @Test
    void nothingFilledInIsEmpty() {
        assertThat(check(line("", "", "", "")).empty()).isTrue();
    }
}
