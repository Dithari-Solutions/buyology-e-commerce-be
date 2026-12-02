package com.buyology.ecommerce.monitor;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * The feed's parameters: every bad value is a 400 with a reason, never a 500 and never a silent default.
 * Who may call it is {@code SecurityConfigMonitorAccessTest}'s job.
 */
class MonitorAuditControllerTest {

    private final MonitorAuditFeed feed = mock(MonitorAuditFeed.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new MonitorAuditController(feed)).build();

    MonitorAuditControllerTest() {
        when(feed.page(any(), any(), anyInt())).thenReturn(new MonitorAuditFeed.Page(List.of(), null));
    }

    private MockHttpServletResponse call(String query) throws Exception {
        return mvc.perform(get("/internal/monitor/audit-events" + query)).andReturn().getResponse();
    }

    @Test
    void noParametersStartsFromTheOldestWithFiveHundred() throws Exception {
        MockHttpServletResponse response = call("");
        assertEquals(200, response.getStatus());
        assertEquals("{\"events\":[],\"next\":null}", response.getContentAsString());
        assertTrue(response.getHeader("Cache-Control").contains("no-store"));
        verify(feed).page(null, null, 500);
    }

    @Test
    void theCursorAndLimitArePassedOn() throws Exception {
        UUID id = UUID.randomUUID();
        assertEquals(200, call("?after=2026-11-22T10:00:00.123456Z&afterId=" + id + "&limit=1000").getStatus());
        verify(feed).page(Instant.parse("2026-11-22T10:00:00.123456Z"), id, 1000);
        // An offset is converted, not refused. Sent as a parameter so the + survives encoding.
        assertEquals(200, mvc.perform(get("/internal/monitor/audit-events")
                .param("after", "2026-11-22T14:00:00+04:00").param("limit", "1")).andReturn().getResponse().getStatus());
        verify(feed).page(Instant.parse("2026-11-22T10:00:00Z"), null, 1);
    }

    @Test
    void aLimitOutsideOneToAThousandIsRefused() throws Exception {
        for (String limit : List.of("0", "-1", "1001", "99999999999", "ten", "1.5")) {
            MockHttpServletResponse response = call("?limit=" + limit);
            assertEquals(400, response.getStatus(), limit);
            assertTrue(response.getContentAsString().contains("\"error\""), limit);
        }
        verifyNoInteractions(feed);
    }

    @Test
    void aBadCursorIsRefused() throws Exception {
        UUID id = UUID.randomUUID();
        for (String query : List.of(
                "?after=yesterday",
                "?after=2026-11-22T10:00:00",          // no zone: which instant is it?
                "?after=2026-11-22T10:00:00Z&afterId=not-a-uuid",
                "?after=2026-11-22T10:00:00Z&afterId=1-1-1-1-1",
                "?afterId=" + id)) {                    // an id is only a tie-breaker within an instant
            assertEquals(400, call(query).getStatus(), query);
        }
        verifyNoInteractions(feed);
    }
}
