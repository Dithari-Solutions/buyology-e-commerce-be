package com.buyology.ecommerce.common.utils;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CountryCodeUtilTest {

    @Test
    void indiaMatchesItselfAcrossAlpha2AndAlpha3() {
        assertTrue(CountryCodeUtil.isSameCountry("IN", "IND"));
        assertTrue(CountryCodeUtil.isSameCountry(" ind ", "in"));
        assertFalse(CountryCodeUtil.isSameCountry("IND", "UAE"));
        assertFalse(CountryCodeUtil.isSameCountry("IN", "AE"));
    }

    @Test
    void everyServedMarketMatchesBothSpellings() {
        assertTrue(CountryCodeUtil.isSameCountry("AE", "UAE"));
        assertTrue(CountryCodeUtil.isSameCountry("AZ", "AZE"));
        assertTrue(CountryCodeUtil.isSameCountry("SA", "SAU"));
        assertTrue(CountryCodeUtil.isSameCountry("BH", "BHR"));
        assertTrue(CountryCodeUtil.isSameCountry("QA", "QAT"));
        assertTrue(CountryCodeUtil.isSameCountry("OM", "OMN"));
    }

    @Test
    void catalogCodeUsesThePlatformsOwnSpelling() {
        assertEquals("UAE", CountryCodeUtil.catalogCode("ae"));
        assertEquals("IND", CountryCodeUtil.catalogCode("IN"));
        assertEquals("AZE", CountryCodeUtil.catalogCode("AZ"));
        assertEquals("IND", CountryCodeUtil.catalogCode("IND"));
        assertEquals("UAE", CountryCodeUtil.catalogCode("UAE"));
        assertNull(CountryCodeUtil.catalogCode(" "));
        assertNull(CountryCodeUtil.catalogCode(null));
    }
}
