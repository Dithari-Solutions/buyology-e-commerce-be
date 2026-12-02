package com.buyology.ecommerce.deploy;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The brand settings make every hop: the server's settings file (its template, deploy/backend.env.example),
 * compose, the container, and Spring. LEGAL_NAME and LEGAL_ADDRESS are the company line in email footers;
 * WATERMARK_ENABLED switches off the logo stamped on new product photos; WATERMARK_LOGO replaces the Dithari
 * stamp shipped in the jar. Unset, every hop keeps today's behaviour.
 */
class BrandSettingsReachTheContainerTest {

    /** Setting, its default in the template and production compose, and its value in the dev compose. */
    private static final List<List<String>> SETTINGS = List.of(
            List.of("LEGAL_NAME", "Dithari", "${LEGAL_NAME:-}"),
            List.of("LEGAL_ADDRESS", "", "${LEGAL_ADDRESS:-}"),
            List.of("WATERMARK_ENABLED", "true", "${WATERMARK_ENABLED:-true}"),
            List.of("WATERMARK_LOGO", "", "${WATERMARK_LOGO:-}"));

    @Test
    void theSettingsTemplateListsThemWithTodaysDefaults() throws IOException {
        // LEGAL_NAME: the deploy passed 'Dithari' for an unset variable, so that is the default now.
        Map<String, String> template = ServerSettings.template();
        for (List<String> setting : SETTINGS) {
            assertEquals(setting.get(1), template.get(setting.get(0)), setting.get(0));
        }
    }

    @Test
    void productionComposeHandsThemToTheContainerWithTheSameDefault() throws IOException {
        Map<String, Object> environment = ServerSettings.composeEnvironment();
        for (List<String> setting : SETTINGS) {
            assertEquals("${" + setting.get(0) + ":-" + setting.get(1) + "}", environment.get(setting.get(0)), setting.get(0));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void theDevComposeHandsThemToTheContainerToo() throws IOException {
        Map<String, Object> compose = new Yaml().load(Files.readString(Path.of("docker-compose.dev.yml")));
        Map<String, Object> app = (Map<String, Object>) ((Map<String, Object>) compose.get("services")).get("app");
        Map<String, Object> environment = (Map<String, Object>) app.get("environment");
        for (List<String> setting : SETTINGS) {
            assertEquals(setting.get(2), environment.get(setting.get(0)), "docker-compose.dev.yml " + setting.get(0));
        }
    }

    @Test
    void springReadsThemWithTodaysDefaults() throws IOException {
        String properties = Files.readString(Path.of("src/main/resources/application-prod.properties"));
        assertTrue(properties.contains("app.legal-name=${LEGAL_NAME:Dithari}"));
        assertTrue(properties.contains("app.legal-address=${LEGAL_ADDRESS:}"));
        assertTrue(properties.contains("watermark.enabled=${WATERMARK_ENABLED:true}"));
        assertTrue(properties.contains("watermark.logo=${WATERMARK_LOGO:classpath:report/watermark-logo.png}"));
    }

    @Test
    void theDevExampleListsThem() throws IOException {
        String example = Files.readString(Path.of(".env.dev.example"));
        for (List<String> setting : SETTINGS) {
            assertTrue(example.contains("\n" + setting.get(0) + "="), setting.get(0));
        }
    }
}
