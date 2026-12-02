package com.buyology.ecommerce.distributor.sellout;

import com.buyology.ecommerce.distributor.sellout.SellOutDtos.DraftLine;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

/** The server-side CSV reader follows the dashboard's sell-out/csv.ts: quoting, BOM, line endings, separators, aliases. */
class SellOutCsvTest {

    private static final Function<String, String> RESELLERS = Map.of("al noor trading", "11111111-1111-1111-1111-111111111111")::get;

    private static SellOutCsv.Result read(String text) {
        return SellOutCsv.importCsv(text, 1000, cell -> RESELLERS.apply(cell.toLowerCase()));
    }

    @Test
    void readsQuotedCellsCrLfAndABom() {
        SellOutCsv.Result result = read("﻿sku,units_sold,units_on_hand,reseller\r\n"
                + "DTH-1,24,40,\"Al Noor Trading\"\r\n"
                + "\"DTH-2\",\"10\",0,\"Someone, \"\"New\"\"\"\r\n");
        assertThat(result.ok()).isTrue();
        List<DraftLine> lines = result.imported().lines();
        assertThat(lines).hasSize(2);
        assertThat(lines.get(0)).isEqualTo(new DraftLine("DTH-1", "24", "40", "11111111-1111-1111-1111-111111111111", null));
        // An unknown reseller is kept as typed, so the editor can show it.
        assertThat(lines.get(1)).isEqualTo(new DraftLine("DTH-2", "10", "0", "", "Someone, \"New\""));
        assertThat(result.imported().rowNumbers()).containsExactly(2, 3);
    }

    @Test
    void findsColumnsByAliasInAnyOrderWithSemicolons() {
        SellOutCsv.Result result = read("On Hand;Item SKU;Sold\nx;y;z\n5;DTH-9;3\n");
        assertThat(result.ok()).isTrue();
        assertThat(result.imported().lines().get(1)).isEqualTo(new DraftLine("DTH-9", "3", "5", "", null));
    }

    @Test
    void aQuotedLineBreakStaysInsideTheCell() {
        SellOutCsv.Result result = read("sku,units_sold,units_on_hand\n\"DTH\n1\",1,2\n");
        assertThat(result.imported().lines().get(0).sku()).isEqualTo("DTH\n1");
    }

    @Test
    void refusesWholeFilesWithTheMocksProblemCodes() {
        assertThat(read("").refused().problem()).isEqualTo("empty");
        assertThat(read(" , ,\n").refused().problem()).isEqualTo("empty");
        SellOutCsv.Result header = read("sku,qty\nA,1\n");
        assertThat(header.refused().problem()).isEqualTo("header");
        assertThat(header.refused().missing()).containsExactly("units_sold", "units_on_hand");
        assertThat(read("sku,units_sold,units_on_hand\n").refused().problem()).isEqualTo("no_rows");
        SellOutCsv.Result unclosed = read("sku,units_sold,units_on_hand\nA,1,2\n\"B,1,2\n");
        assertThat(unclosed.refused().problem()).isEqualTo("unclosed_quote");
        assertThat(unclosed.refused().row()).isEqualTo(3);
        StringBuilder many = new StringBuilder("sku,units_sold,units_on_hand\n");
        for (int i = 0; i < 1001; i++) many.append("A").append(i).append(",1,1\n");
        assertThat(read(many.toString()).refused().problem()).isEqualTo("too_many_rows");
    }

    @Test
    void blankRowsAreSkippedButKeepTheirRowNumbers() {
        SellOutCsv.Result result = read("sku,units_sold,units_on_hand\n\nA,1,2\n,,\nB,3,4\n");
        assertThat(result.imported().lines()).extracting(DraftLine::sku).containsExactly("A", "B");
        assertThat(result.imported().rowNumbers()).containsExactly(3, 5);
    }
}
