package com.buyology.ecommerce.deploy;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The distributor programme's owner decisions (rebate scale, MDF rate, lead window, sell-out due day, document and
 * support rules) only exist in production if each makes every hop: the server's settings file (its template),
 * compose's environment and the Spring property. One missed hop and the setting looks set and does nothing.
 */
class ProgrammeSettingsReachTheContainerTest {

    /** Environment variable → its default in application-prod.properties. */
    private static final Map<String, String> SETTINGS = Map.of(
            "DISTRIBUTOR_PROGRAMME_JOBS_ENABLED", "true",
            "DISTRIBUTOR_LEAD_RESPONSE_HOURS", "48",
            "DISTRIBUTOR_SELL_OUT_DUE_DAY", "5",
            "DISTRIBUTOR_SELL_OUT_FIRST_PERIOD", "",
            "DISTRIBUTOR_REBATE_TIERS", "90:1,100:2,120:3",
            "DISTRIBUTOR_MDF_ACCRUAL_PERCENT", "1",
            "DISTRIBUTOR_DOCUMENT_EXPIRY_WARNING_DAYS", "30",
            "DISTRIBUTOR_SUPPORT_RESPONSE_HOURS", "urgent:4,high:8,normal:24,low:48",
            "DISTRIBUTOR_SUPPORT_REOPEN_DAYS", "7",
            "DISTRIBUTOR_SUPPORT_NOTIFY_EMAILS", "");

    @Test
    void theSettingsTemplateListsEverySettingWithTheSameDefault() throws IOException {
        Map<String, String> template = ServerSettings.template();
        for (Map.Entry<String, String> setting : SETTINGS.entrySet()) {
            assertEquals(setting.getValue(), template.get(setting.getKey()), setting.getKey() + " in the template");
        }
    }

    @Test
    void composeHandsEverySettingToTheContainerWithTheSameDefault() throws IOException {
        Map<String, Object> environment = ServerSettings.composeEnvironment();
        for (Map.Entry<String, String> setting : SETTINGS.entrySet()) {
            String value = String.valueOf(environment.get(setting.getKey()));
            assertEquals("${" + setting.getKey() + ":-" + setting.getValue() + "}", value, setting.getKey() + " in compose");
        }
    }

    @Test
    void springReadsEverySettingWithTheSameDefault() throws IOException {
        String properties = Files.readString(Path.of("src/main/resources/application-prod.properties"));
        for (Map.Entry<String, String> setting : SETTINGS.entrySet()) {
            assertTrue(properties.contains("${" + setting.getKey() + ":" + setting.getValue() + "}"),
                    setting.getKey() + " is not read by application-prod.properties with its default");
        }
    }
}
