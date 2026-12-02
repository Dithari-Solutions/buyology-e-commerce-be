package com.buyology.ecommerce.distributor.sellout;

import com.buyology.ecommerce.distributor.sellout.SellOutDtos.DraftLine;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Reads a sell-out CSV on the server, as the dashboard's {@code sell-out/csv.ts} does in the browser: RFC 4180
 * quoting (quoted commas, line breaks and doubled quotes), a UTF-8 byte order mark, CRLF, LF or CR line endings,
 * and comma, semicolon or tab separators (Excel uses semicolons in some locales). Columns are found by their header
 * names, in any order.
 */
public final class SellOutCsv {

    public static final String COL_SKU = "sku";
    public static final String COL_SOLD = "units_sold";
    public static final String COL_ON_HAND = "units_on_hand";
    public static final String COL_RESELLER = "reseller";

    /** Header names accepted for each column, after normalising. */
    private static final Map<String, List<String>> ALIASES = new LinkedHashMap<>();

    static {
        ALIASES.put(COL_SKU, List.of("sku", "sku_code", "item_sku"));
        ALIASES.put(COL_SOLD, List.of("units_sold", "sold", "sell_out", "units_sold_in_month"));
        ALIASES.put(COL_ON_HAND, List.of("units_on_hand", "on_hand", "stock_on_hand", "units_in_stock", "closing_stock"));
        ALIASES.put(COL_RESELLER, List.of("reseller", "reseller_id", "reseller_name", "sold_to"));
    }

    private static final List<String> REQUIRED = List.of(COL_SKU, COL_SOLD, COL_ON_HAND);

    private SellOutCsv() {
    }

    /** Raw cells per record; {@code unclosedQuoteRow} is the 1-based row a never-closed quote started in. */
    public record Records(List<List<String>> records, Integer unclosedQuoteRow) {}

    /** A successful import: draft lines and the file row of each (the header is row 1). */
    public record Imported(List<DraftLine> lines, List<Integer> rowNumbers) {}

    /** Why a whole file was refused: empty, header, unclosed_quote, no_rows or too_many_rows. */
    public record Refused(String problem, Integer row, List<String> missing) {}

    public record Result(Imported imported, Refused refused) {
        public boolean ok() { return imported != null; }
    }

    static char detectDelimiter(String text) {
        StringBuilder firstLine = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"') inQuotes = !inQuotes;
            if (!inQuotes && (c == '\n' || c == '\r')) break;
            if (!inQuotes) firstLine.append(c);
        }
        char best = ',';
        int bestCount = 0;
        for (char d : new char[]{',', ';', '\t'}) {
            int count = 0;
            for (int i = 0; i < firstLine.length(); i++) if (firstLine.charAt(i) == d) count++;
            if (count > bestCount) {
                best = d;
                bestCount = count;
            }
        }
        return best;
    }

    public static Records parseRecords(String input) {
        String text = input.startsWith("﻿") ? input.substring(1) : input;
        char delimiter = detectDelimiter(text);
        List<List<String>> records = new ArrayList<>();
        List<String> record = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean inQuotes = false;
        boolean fieldStarted = false;
        int quoteRow = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    field.append(c);
                }
                continue;
            }
            if (c == '"' && !fieldStarted) {
                inQuotes = true;
                fieldStarted = true;
                quoteRow = records.size() + 1;
            } else if (c == delimiter) {
                record.add(field.toString());
                field.setLength(0);
                fieldStarted = false;
            } else if (c == '\r' || c == '\n') {
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                record.add(field.toString());
                field.setLength(0);
                fieldStarted = false;
                records.add(record);
                record = new ArrayList<>();
            } else {
                field.append(c);
                if (c != ' ' && c != '\t') fieldStarted = true;
            }
        }
        if (inQuotes) return new Records(records, quoteRow);
        if (field.length() > 0 || !record.isEmpty()) {
            record.add(field.toString());
            records.add(record);
        }
        return new Records(records, null);
    }

    static String normaliseHeader(String cell) {
        return cell.trim().toLowerCase(Locale.ROOT).replaceAll("[\\s\\-.]+", "_").replaceAll("[^a-z0-9_]", "");
    }

    /**
     * Imports a sell-out CSV into draft lines. {@code findReseller} matches a reseller cell (id or company name) to
     * a reseller id, or returns null; an unmatched cell is kept as {@code resellerInput} so the editor can show it.
     */
    public static Result importCsv(String text, int maxLines, Function<String, String> findReseller) {
        Records parsed = parseRecords(text);
        if (parsed.unclosedQuoteRow() != null) return refused("unclosed_quote", parsed.unclosedQuoteRow(), null);

        List<List<String>> rows = new ArrayList<>();
        List<Integer> rowNumbers = new ArrayList<>();
        for (int i = 0; i < parsed.records().size(); i++) {
            List<String> cells = parsed.records().get(i);
            if (cells.stream().anyMatch(cell -> !cell.isBlank())) {
                rows.add(cells);
                rowNumbers.add(i + 1);
            }
        }
        if (rows.isEmpty()) return refused("empty", null, null);

        List<String> names = rows.get(0).stream().map(SellOutCsv::normaliseHeader).toList();
        Map<String, Integer> position = new LinkedHashMap<>();
        ALIASES.forEach((column, aliases) -> {
            int at = -1;
            for (int i = 0; i < names.size(); i++) {
                if (aliases.contains(names.get(i))) {
                    at = i;
                    break;
                }
            }
            position.put(column, at);
        });
        List<String> missing = REQUIRED.stream().filter(column -> position.get(column) < 0).toList();
        if (!missing.isEmpty()) return refused("header", null, missing);
        if (rows.size() == 1) return refused("no_rows", null, null);
        if (rows.size() - 1 > maxLines) return refused("too_many_rows", null, null);

        List<DraftLine> lines = new ArrayList<>();
        for (List<String> cells : rows.subList(1, rows.size())) {
            String resellerText = cell(cells, position.get(COL_RESELLER));
            String resellerId = resellerText.isEmpty() ? null : findReseller.apply(resellerText);
            lines.add(new DraftLine(cell(cells, position.get(COL_SKU)), cell(cells, position.get(COL_SOLD)),
                    cell(cells, position.get(COL_ON_HAND)), resellerId == null ? "" : resellerId,
                    !resellerText.isEmpty() && resellerId == null ? resellerText : null));
        }
        return new Result(new Imported(lines, rowNumbers.subList(1, rowNumbers.size())), null);
    }

    private static String cell(List<String> cells, Integer at) {
        if (at == null || at < 0 || at >= cells.size()) return "";
        return cells.get(at).trim();
    }

    private static Result refused(String problem, Integer row, List<String> missing) {
        return new Result(null, new Refused(problem, row, missing));
    }
}
