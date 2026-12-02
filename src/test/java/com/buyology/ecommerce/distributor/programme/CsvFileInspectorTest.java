package com.buyology.ecommerce.distributor.programme;

import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.programme.files.CsvFileInspector;
import org.junit.jupiter.api.Test;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A "CSV" is judged by its bytes: UTF-8 text, nothing binary, at most 5 MB. */
class CsvFileInspectorTest {

    private static String code(byte[] bytes) {
        try {
            CsvFileInspector.text(bytes);
            return null;
        } catch (DistributorException e) {
            return e.getCode() + (e.getDetails().containsKey("problem") ? ":" + e.getDetails().get("problem") : "");
        }
    }

    @Test
    void acceptsUtf8TextAndDropsTheByteOrderMark() {
        byte[] bom = "﻿sku,units_sold\nÉcole,1\n".getBytes(StandardCharsets.UTF_8);
        assertThat(CsvFileInspector.text(bom)).isEqualTo("sku,units_sold\nÉcole,1\n");
    }

    @Test
    void refusesSpreadsheetsPdfsPicturesAndBinaryRenamedAsCsv() {
        assertThat(code(new byte[]{0x50, 0x4B, 0x03, 0x04, 1, 2})).isEqualTo("document_type");       // .xlsx
        assertThat(code(new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0})).isEqualTo("document_type"); // .xls
        assertThat(code("%PDF-1.7".getBytes(StandardCharsets.US_ASCII))).isEqualTo("document_type");
        assertThat(code(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0})).isEqualTo("document_type");
        assertThat(code("sku\0,1".getBytes(StandardCharsets.US_ASCII))).isEqualTo("document_type");
        assertThat(code("sku,1".getBytes(StandardCharsets.UTF_16))).isEqualTo("document_type");
        assertThatThrownBy(() -> CsvFileInspector.text(new byte[0])).isInstanceOf(DistributorException.class);
    }

    @Test
    void textInAnotherEncodingIsAskedToBeSavedAsUtf8() {
        byte[] latin1 = "sku,shop\nA,Café\n".getBytes(Charset.forName("windows-1252"));
        assertThat(code(latin1)).isEqualTo("csv_invalid:encoding");
    }

    @Test
    void largerThanFiveMegabytesIsRefused() {
        assertThat(code(new byte[(int) CsvFileInspector.MAX_BYTES + 1])).isEqualTo("document_size");
    }
}
