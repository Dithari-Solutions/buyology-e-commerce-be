package com.buyology.ecommerce.distributor.programme;

import com.buyology.ecommerce.distributor.compliance.ComplianceDtos.DocumentView;
import com.buyology.ecommerce.distributor.lead.LeadDtos.EventView;
import com.buyology.ecommerce.distributor.order.OrderDtos.PersonRef;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.ContactView;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.ResellerRowView;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.ResellerView;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.StatsView;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.ReportView;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.TotalsView;
import com.buyology.ecommerce.distributor.support.SupportDtos.ResponseView;
import com.buyology.ecommerce.distributor.support.SupportDtos.TicketView;
import com.buyology.ecommerce.distributor.target.TargetDtos.TierView;
import com.buyology.ecommerce.infrastructure.config.ObjectMapperConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The JSON the dashboards read, through the application's own ObjectMapper: field names as the TypeScript types
 * spell them, nulls sent where a type says {@code X | null}, optional fields left out, and plain numbers.
 */
class ProgrammeJsonShapeTest {

    private static ObjectMapper mapper() throws Exception {
        Method bean = ObjectMapperConfig.class.getDeclaredMethod("objectMapper");
        bean.setAccessible(true);
        return (ObjectMapper) bean.invoke(new ObjectMapperConfig());
    }

    private static JsonNode json(Object value) throws Exception {
        return mapper().readTree(mapper().writeValueAsString(value));
    }

    @Test
    void aResellerRowIsTheResellerFlattenedWithItsRowFields() throws Exception {
        ResellerView reseller = new ResellerView(UUID.randomUUID(), "Al Noor", "Dubai", "AE", "active", "level_1", UUID.randomUUID(),
                List.of(new ContactView("c1", "Huda", "", "h@x.example", "+97150", true)), List.of(), List.of(), List.of(),
                Instant.parse("2026-01-01T00:00:00Z"), null, null, null, null, null, null);
        JsonNode row = json(new ResellerRowView(reseller, null, null, new StatsView(2026, 4, new BigDecimal("10.00"))));
        assertThat(row.has("company")).isTrue();
        assertThat(row.has("reseller")).isFalse();
        assertThat(row.get("accountManagerName").isNull()).isTrue();
        assertThat(row.get("primaryContact").isNull()).isTrue();
        assertThat(row.has("invite")).as("an optional field is left out").isFalse();
        assertThat(row.get("contacts").get(0).get("primary").asBoolean()).isTrue();
        assertThat(row.get("stats").get("value").decimalValue()).isEqualByComparingTo("10.00");
    }

    @Test
    void aReportCarriesIsCurrentAndItsNullableRatios() throws Exception {
        ReportView report = new ReportView("2026-11", "not_started", List.of(), null, null, null, null, null, null, null, null, null,
                null, List.of(), "2026-12-05", Instant.parse("2026-12-05T19:59:59.999Z"), null, false, false, false, true, true,
                new TotalsView(0, 0, 0, new BigDecimal("0.00"), null, null));
        JsonNode node = json(report);
        assertThat(node.get("isCurrent").asBoolean()).isTrue();
        assertThat(node.has("current")).isFalse();
        assertThat(node.get("dueAt").asText()).isEqualTo("2026-12-05T19:59:59.999Z");
        assertThat(node.has("draft")).isFalse();
        assertThat(node.get("totals").get("sellThrough").isNull()).isTrue();
        assertThat(node.get("totals").get("weeksOfStock").isNull()).isTrue();
    }

    @Test
    void ticketsAndDocumentsSendTheirNullableFields() throws Exception {
        TicketView ticket = new TicketView("SUP-261129-0001", UUID.randomUUID(), Instant.now(), Instant.now(),
                new PersonRef(UUID.randomUUID(), "Rami"), "order", "high", "Late", null, "open", List.of(), List.of(), null, null,
                new ResponseView(8, null, false, null), null);
        JsonNode t = json(ticket);
        assertThat(t.has("reopenUntil")).isTrue();
        assertThat(t.get("reopenUntil").isNull()).isTrue();
        assertThat(t.has("link")).isFalse();
        assertThat(t.get("response").get("dueAt").isNull()).isTrue();
        DocumentView doc = new DocumentView("code_of_conduct", "missing", null, null, null, null, null, null, null, List.of(), "missing",
                null, null);
        JsonNode d = json(doc);
        assertThat(d.has("daysToExpiry")).isTrue();
        assertThat(d.get("previousState").isNull()).isTrue();
        assertThat(d.has("file")).isFalse();
    }

    @Test
    void numbersAreWrittenPlainAndLateOnlyWhenTrue() throws Exception {
        JsonNode tier = json(new TierView(ProgrammeInput.plain(new BigDecimal("90.00")), ProgrammeInput.plain(new BigDecimal("1.50"))));
        assertThat(mapper().writeValueAsString(new TierView(ProgrammeInput.plain(new BigDecimal("90.00")), BigDecimal.ONE)))
                .isEqualTo("{\"fromPercent\":90,\"ratePercent\":1}");
        assertThat(tier.get("ratePercent").decimalValue()).isEqualByComparingTo("1.5");
        assertThat(json(new EventView(UUID.randomUUID(), "accepted", Instant.now(), "Sara", null, null, null)).has("late")).isFalse();
        assertThat(json(new EventView(UUID.randomUUID(), "accepted", Instant.now(), "Sara", null, null, true)).get("late").asBoolean()).isTrue();
    }
}
