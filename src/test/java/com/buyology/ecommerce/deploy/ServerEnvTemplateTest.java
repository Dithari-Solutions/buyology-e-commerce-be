package com.buyology.ecommerce.deploy;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * deploy/backend.env.example is the list of production settings: the deploy checks the server's settings
 * file against it, and the migration writes its keys in its order. It has to match docker-compose.app.yml
 * exactly. A key compose substitutes but the template leaves out can never be checked; a key the template
 * lists but compose never names reaches nothing, however it is set on the server.
 */
class ServerEnvTemplateTest {

    @Test
    void everyVariableComposeSubstitutesIsInTheTemplateExceptTheDeploysOwnFive() throws IOException {
        Set<String> missing = new TreeSet<>(ServerSettings.composeVariables().keySet());
        missing.removeAll(ServerSettings.FROM_THE_DEPLOY_SHELL);
        missing.removeAll(ServerSettings.template().keySet());

        assertEquals(Set.of(), missing, "add these to deploy/backend.env.example");
    }

    @Test
    void everyTemplateKeyIsUsedByCompose() throws IOException {
        Set<String> unused = new TreeSet<>(ServerSettings.template().keySet());
        unused.removeAll(ServerSettings.composeVariables().keySet());

        assertEquals(ServerSettings.READ_BY_THE_DEPLOY_SCRIPT, unused,
                "a key compose never names reaches nothing; only the deploy script's own may be missing there");
        for (String key : ServerSettings.READ_BY_THE_DEPLOY_SCRIPT) {
            assertTrue(ServerSettings.deployScript().contains("env_get \"$SERVER_ENV_FILE\" " + key), key);
        }
    }

    @Test
    void theDeploysOwnVariablesAreNotInTheTemplate() throws IOException {
        // The shell beats --env-file, so a line for one of these on the server would silently do nothing.
        for (String key : ServerSettings.FROM_THE_DEPLOY_SHELL) {
            assertFalse(ServerSettings.template().containsKey(key), key);
        }
    }

    @Test
    void theTemplateShowsTheDefaultComposeUses() throws IOException {
        // So a key left out of the server's file behaves as the template says, and as production did before.
        Map<String, String> compose = ServerSettings.composeVariables();
        for (Map.Entry<String, String> entry : ServerSettings.template().entrySet()) {
            if (compose.containsKey(entry.getKey())) {
                assertEquals(compose.get(entry.getKey()), entry.getValue(), entry.getKey());
            } else {
                assertEquals("", entry.getValue(), entry.getKey() + " has no default to show");
            }
        }
    }

    @Test
    void everyLineIsAQuotedSettingACommentOrBlank() throws IOException {
        Pattern setting = Pattern.compile("^[A-Z][A-Z0-9_]*='[^']*'$");
        List<String> lines = ServerSettings.templateLines();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            assertTrue(line.isBlank() || line.startsWith("#") || setting.matcher(line).matches(),
                    "line " + (i + 1) + ": " + line);
        }
        assertEquals(lines.stream().filter(line -> setting.matcher(line).matches()).count(),
                ServerSettings.template().size(), "every key once");
    }

    @Test
    void everyKeyHasACommentAboveIt() throws IOException {
        List<String> lines = ServerSettings.templateLines();
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).matches("^[A-Z][A-Z0-9_]*=.*")) {
                int above = i - 1;
                while (lines.get(above).strip().equals("# required")) {
                    above--;
                }
                assertTrue(lines.get(above).startsWith("#"), lines.get(i) + " needs a comment saying what it does");
            }
        }
    }

    @Test
    void theRequiredKeysAreTheOnesTheAppCannotStartOrServeWithout() throws IOException {
        // A required key that production has empty would stop every deploy at the preflight, so the list is
        // kept to settings production must already have: datastores, token signing, CORS, storage, courier.
        assertEquals(new TreeSet<>(Set.of(
                        "DB_USERNAME", "DB_PASSWORD", "REDIS_PASSWORD", "RABBITMQ_USERNAME", "RABBITMQ_PASSWORD",
                        "JWT_SECRET", "CORS_ALLOWED_ORIGINS",
                        "CONTABO_S3_ENDPOINT", "CONTABO_S3_ACCESS_KEY", "CONTABO_S3_SECRET_KEY", "CONTABO_S3_BUCKET_NAME",
                        "COURIER_SERVICE_PRIVATE_KEY")),
                new TreeSet<>(ServerSettings.required()));
        for (String key : ServerSettings.required()) {
            assertEquals("", ServerSettings.template().get(key), key + ": a required key has no default to fall back on");
        }
    }

    @Test
    void everyTemplateKeyReachesTheContainersEnvironment() throws IOException {
        // Not merely named somewhere in the compose file: substituted into the app's environment.
        String environment = String.valueOf(ServerSettings.composeEnvironment().values());
        for (String key : ServerSettings.template().keySet()) {
            if (!ServerSettings.READ_BY_THE_DEPLOY_SCRIPT.contains(key)) {
                assertTrue(environment.contains("${" + key + "}") || environment.contains("${" + key + ":-"), key);
            }
        }
    }
}
