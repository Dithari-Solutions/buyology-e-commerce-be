package com.buyology.ecommerce.deploy;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A setting that does not reach the container silently keeps its default, and a value changed in the
 * server's settings file then looks applied and does nothing. Each one has to be in all three places on
 * its way in: the settings template, compose, and the application.
 */
class WebhookSettingsDeployTest {

    private static String read(String file) throws IOException {
        return Files.readString(Path.of(file));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PAYMOB_STRICT_PAID_CHECK", "PAYMOB_OWNER_ID", "WEBHOOK_MAX_BODY_BYTES",
            "WEBHOOK_REJECTED_RETENTION_DAYS", "QUIQUP_WEBHOOK_MAX_AGE_SECONDS",
            "QUIQUP_WEBHOOK_EVENT_RETENTION_DAYS"})
    void everyNewSettingReachesTheContainer(String name) throws IOException {
        assertTrue(read("src/main/resources/application-prod.properties").contains("${" + name + ":"),
                name + " must be read by the application");
        assertTrue(read("docker-compose.app.yml").contains(name + ": ${" + name + ":-"),
                name + " must be passed to the container, with a default");
        assertTrue(ServerSettings.template().containsKey(name),
                name + " must be listed in deploy/backend.env.example, or the deploy cannot check it");
        assertTrue(read("deploy/backend.env.example").contains("\n" + name + "='"), name + " on a line of its own");
    }
}
