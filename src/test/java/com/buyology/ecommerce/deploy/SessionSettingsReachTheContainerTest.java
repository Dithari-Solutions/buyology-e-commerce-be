package com.buyology.ecommerce.deploy;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A setting read from the environment only exists in production if it makes every hop: the server's
 * settings file (its template lists every key), compose, the container, and Spring. Miss one and the
 * setting looks set and does nothing, which is how RBAC_STRICT_PERMISSIONS sat unreachable with no way to
 * turn it on.
 */
class SessionSettingsReachTheContainerTest {

    private static final Map<String, String> SETTINGS = Map.of(
            "RBAC_STRICT_PERMISSIONS", "false",
            "JWT_REFRESH_MAX_SESSION_DAYS", "365",
            "AUTH_SIGNUP_REQUIRE_NONCE", "false",
            "DASHBOARD_ALLOWED_ORIGINS", "",
            "DASHBOARD_SESSION_MAX_HOURS", "12");

    @Test
    void theSettingsTemplateListsEverySettingWithItsSafeDefault() throws IOException {
        Map<String, String> template = ServerSettings.template();
        for (var setting : SETTINGS.entrySet()) {
            assertEquals(setting.getValue(), template.get(setting.getKey()), setting.getKey());
        }
    }

    /** These decide who gets in or what settles, so a value left over from earlier must not go unseen. */
    @Test
    void theRunLogShowsTheSwitchesThatChangeWhoGetsIn() throws IOException {
        String printed = ServerSettings.deployRunLogSummary();

        for (String setting : List.of("RBAC_STRICT_PERMISSIONS", "AUTH_SIGNUP_REQUIRE_NONCE", "PAYMOB_STRICT_PAID_CHECK")) {
            assertTrue(printed.contains("show " + setting + "\n"), setting + " is not in the run log");
        }
    }

    @Test
    void composeHandsEverySettingToTheContainerWithItsSafeDefault() throws IOException {
        Map<String, Object> environment = ServerSettings.composeEnvironment();

        for (var setting : SETTINGS.entrySet()) {
            assertEquals("${" + setting.getKey() + ":-" + setting.getValue() + "}",
                    environment.get(setting.getKey()), setting.getKey());
        }
    }

    @Test
    void springReadsEverySettingWithTheSameDefault() throws IOException {
        String properties = Files.readString(Path.of("src/main/resources/application-prod.properties"));

        for (var setting : SETTINGS.entrySet()) {
            assertTrue(properties.contains("${" + setting.getKey() + ":" + setting.getValue() + "}"), setting.getKey());
        }
    }
}
