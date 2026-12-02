package com.buyology.ecommerce.deploy;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * MONITOR_TOKEN has to make every hop: the server's settings file (its template lists it), compose, the
 * container, and Spring. Each hop also has to stay safe when it is not set: an empty value all the way
 * through, which keeps the feed off.
 */
class MonitorTokenReachesTheContainerTest {

    private static final String SETTING = "MONITOR_TOKEN";

    @Test
    void theSettingsTemplateListsItEmpty() throws IOException {
        assertEquals("", ServerSettings.template().get(SETTING));
    }

    @Test
    void theRunLogNeverPrintsIt() throws IOException {
        assertFalse(ServerSettings.deployRunLogSummary().contains(SETTING));
    }

    @Test
    void composeHandsItToTheContainerEmptyWhenUnset() throws IOException {
        assertEquals("${MONITOR_TOKEN:-}", ServerSettings.composeEnvironment().get(SETTING));
    }

    @Test
    void springReadsItWithAnEmptyDefault() throws IOException {
        String properties = Files.readString(Path.of("src/main/resources/application-prod.properties"));
        assertTrue(properties.contains("app.monitor.token=${MONITOR_TOKEN:}"));
        assertTrue(properties.contains("management.endpoint.health.show-components=when-authorized"));
        assertTrue(properties.contains("management.endpoint.health.show-details=never"));
        assertTrue(properties.contains("management.endpoint.health.roles=MONITOR"));
    }
}
