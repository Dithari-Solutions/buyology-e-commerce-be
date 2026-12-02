package com.buyology.ecommerce.deploy;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The two-factor settings make every hop from the server's settings file to Spring, off by default, and the
 * secret ones never reach the deploy's run log (everyone with access to the repository can read a run).
 */
class MfaSettingsReachTheContainerTest {

    /** Setting, its safe default, and whether its value is a secret. */
    private record Setting(String name, String fallback, boolean secret) {
    }

    private static final List<Setting> SETTINGS = List.of(
            new Setting("MFA_ENABLED", "false", false),
            new Setting("MFA_SECRET_ENCRYPTION_KEY", "", true),
            new Setting("MFA_EXEMPT_EMAILS", "", true),
            new Setting("MFA_EXEMPT_KEY", "", true));

    @Test
    void theSettingsTemplateListsEverySettingWithItsSafeDefault() throws IOException {
        Map<String, String> template = ServerSettings.template();
        for (Setting setting : SETTINGS) {
            assertEquals(setting.fallback(), template.get(setting.name()), setting.name());
        }
    }

    @Test
    void theRunLogShowsOnlyWhetherTheSecretOnesAreSet() throws IOException {
        String summary = ServerSettings.deployRunLogSummary();
        for (Setting setting : SETTINGS) {
            if (setting.secret()) {
                assertFalse(summary.contains("show " + setting.name() + "\n"), setting.name() + " would be printed");
            }
        }
        assertTrue(summary.contains("show MFA_ENABLED\n"));
        assertTrue(summary.contains("show_set MFA_EXEMPT_KEY\n"));
        assertFalse(summary.contains("MFA_SECRET_ENCRYPTION_KEY"));
    }

    @Test
    void composeHandsEverySettingToTheContainerWithItsSafeDefault() throws IOException {
        Map<String, Object> environment = ServerSettings.composeEnvironment();

        for (Setting setting : SETTINGS) {
            assertEquals("${" + setting.name() + ":-" + setting.fallback() + "}", environment.get(setting.name()),
                    setting.name());
        }
    }

    @Test
    void springReadsEverySettingWithTheSameDefaultAndNoJwtFallbackForTheKey() throws IOException {
        String properties = Files.readString(Path.of("src/main/resources/application-prod.properties"));

        for (Setting setting : SETTINGS) {
            assertTrue(properties.contains("${" + setting.name() + ":" + setting.fallback() + "}"), setting.name());
        }
        assertFalse(properties.contains("${MFA_SECRET_ENCRYPTION_KEY:${JWT_SECRET}}"),
                "an empty secret never reached that fallback, and the JWT secret must not encrypt authenticators");
        assertTrue(properties.contains("mfa.issuer=${MFA_ISSUER:Dithari Admin}"));
    }
}
