package com.buyology.ecommerce.deploy;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The one-off workflow that writes each server's settings file from the GitHub secrets and variables the
 * deploy used to send. It runs once, against production secrets, so it is run here under bash first.
 *
 * <p>docs/ops/server-env.md ends by deleting the workflow; these tests then skip themselves.
 */
class ServerEnvMigrationWorkflowTest {

    private static final Path WORKFLOW = ServerSettings.MIGRATION_WORKFLOW;

    @TempDir Path temp;
    private Path work;
    private Path settingsFile;

    @BeforeEach
    void buildTheHost() throws IOException {
        assumeTrue(Files.exists(WORKFLOW), "the migration workflow has been deleted, as planned");
        work = Files.createDirectories(temp.resolve("deploy"));
        Files.createDirectories(work.resolve("incoming/deploy"));
        Files.copy(ServerSettings.TEMPLATE, work.resolve("incoming/deploy/backend.env.example"));
        settingsFile = work.resolve("secrets/backend.env");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> writeStep() throws IOException {
        return ServerSettings.step(WORKFLOW, "write", "Write the settings file");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> writeInputs() throws IOException {
        return (Map<String, Object>) writeStep().get("with");
    }

    private record Run(int exit, String output) {
    }

    private Run migrate(boolean overwrite, Map<String, String> values) throws Exception {
        String script = String.valueOf(writeInputs().get("script"))
                .replace("${{ env.DEPLOY_PATH }}", work.toString())
                .replace("${{ env.SERVER_ENV_FILE }}", settingsFile.toString())
                .replace("${{ inputs.overwrite && 'true' || 'false' }}", String.valueOf(overwrite))
                .replace("${{ needs.check.outputs.date }}", "2026-12-02")
                .replace("${{ matrix.name }}", "web-app-1");
        assertFalse(script.contains("${{"), "every expression in the script must be accounted for here");
        Path file = temp.resolve("migrate.sh");
        Files.writeString(file, script);

        ProcessBuilder builder = new ProcessBuilder("bash", file.toString()).redirectErrorStream(true);
        // Only what the SSH step would export: nothing from this JVM's environment may land in the file.
        String path = builder.environment().get("PATH");
        builder.environment().clear();
        builder.environment().put("PATH", path);
        builder.environment().putAll(values);
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(60, TimeUnit.SECONDS), output);
        return new Run(process.exitValue(), output);
    }

    /** A value for every key, as the SSH step would export them: some set, the rest empty. */
    private static Map<String, String> everyKey(Map<String, String> set) throws IOException {
        Map<String, String> values = new LinkedHashMap<>();
        for (String key : ServerSettings.template().keySet()) {
            values.put(key, "");
        }
        values.putAll(set);
        return values;
    }

    private Map<String, String> written() throws IOException {
        Map<String, String> entries = new LinkedHashMap<>();
        for (String line : Files.readAllLines(settingsFile)) {
            if (!line.startsWith("#")) {
                int equals = line.indexOf('=');
                entries.put(line.substring(0, equals), line.substring(equals + 2, line.length() - 1));
            }
        }
        return entries;
    }

    // ── The workflow's shape ─────────────────────────────────────────────────

    @Test
    @SuppressWarnings("unchecked")
    void itCarriesExactlyTheTemplatesKeysInTheTemplatesOrder() throws IOException {
        List<String> keys = new ArrayList<>(ServerSettings.template().keySet());
        Map<String, Object> env = (Map<String, Object>) writeStep().get("env");

        assertEquals(keys, new ArrayList<>(Arrays.asList(String.valueOf(writeInputs().get("envs")).split(","))),
                "envs: every key of deploy/backend.env.example, in its order");
        assertEquals(new java.util.TreeSet<>(keys), new java.util.TreeSet<>(env.keySet()),
                "the step's env: the same names");
    }

    @Test
    @SuppressWarnings("unchecked")
    void itTakesTheValuesFromWhereTheDeployUsedToTakeThem() throws IOException {
        Map<String, Object> env = (Map<String, Object>) writeStep().get("env");

        // A sample of the mapping moved from deploy.yml, the unusual ones included.
        assertEquals("${{ secrets.JWT_SECRET }}", env.get("JWT_SECRET"));
        assertEquals("${{ vars.MFA_ENABLED || 'false' }}", env.get("MFA_ENABLED"));
        assertEquals("${{ vars.LEGAL_NAME || 'Dithari' }}", env.get("LEGAL_NAME"));
        assertEquals("${{ secrets.GOOGLE_LOGIN_V2_CLIENT_ID }}", env.get("GOOGLE_ALLOWED_AUDIENCES"));
        assertEquals("${{ vars.APPLE_LOGIN_USE_V2 == 'true' && secrets.APPLE_LOGIN_V2_PRIVATE_KEY"
                + " || (vars.APPLE_LOGIN_USE_V2 != 'true' && secrets.APPLE_PRIVATE_KEY) || '' }}", env.get("APPLE_PRIVATE_KEY"));
        assertEquals("${{ secrets.FIREBASE_SERVICE_ACCOUNT_KEY }}", env.get("FIREBASE_SERVICE_ACCOUNT_KEY"));
        assertEquals("${{ vars.DISTRIBUTOR_REBATE_TIERS || '90:1,100:2,120:3' }}", env.get("DISTRIBUTOR_REBATE_TIERS"));
        // Never sent by the deploy, so production ran on compose's default: written empty, which keeps it.
        for (String key : List.of("ANALYTICS_METRICS_CACHE_SECONDS", "ANALYTICS_ACTIVE_WINDOW_MINUTES", "FIREBASE_ENABLED")) {
            assertEquals("", env.get(key), key);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void itRunsOnlyByHandWithTheConfirmationFromMain() throws IOException {
        Map<String, Object> workflow = ServerSettings.workflow(WORKFLOW);
        // YAML 1.1 reads the key `on` as true.
        Map<String, Object> triggers = (Map<String, Object>) workflow.getOrDefault("on", workflow.get(true));
        Map<String, Object> inputs = (Map<String, Object>) ((Map<String, Object>) triggers.get("workflow_dispatch")).get("inputs");

        assertEquals(List.of("workflow_dispatch"), List.copyOf(triggers.keySet()));
        assertEquals("string", ((Map<String, Object>) inputs.get("confirm")).get("type"));
        assertEquals("boolean", ((Map<String, Object>) inputs.get("overwrite")).get("type"));
        assertEquals(Boolean.FALSE, ((Map<String, Object>) inputs.get("overwrite")).get("default"));

        Map<String, Object> check = ServerSettings.step(WORKFLOW, "check", "Check the confirmation");
        String run = String.valueOf(check.get("run"));
        assertEquals("${{ inputs.confirm }}", ((Map<String, Object>) check.get("env")).get("CONFIRM"));
        assertTrue(run.contains("[ \"$CONFIRM\" != \"write\" ]") && run.contains("exit 1"));
        assertTrue(run.contains("[ \"$REF\" != \"refs/heads/main\" ]"));
        assertFalse(run.contains("${{"), "inputs reach the script through env only");
        assertEquals("check", ServerSettings.job(WORKFLOW, "write").get("needs"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void itWritesWhereTheDeployReadsOneServerAtATime() throws IOException {
        Map<String, Object> migration = ServerSettings.workflow(WORKFLOW);
        Map<String, Object> deploy = ServerSettings.workflow(ServerSettings.DEPLOY_WORKFLOW);

        assertEquals(((Map<String, Object>) deploy.get("env")).get("SERVER_ENV_FILE"),
                ((Map<String, Object>) migration.get("env")).get("SERVER_ENV_FILE"));
        assertEquals(((Map<String, Object>) deploy.get("env")).get("DEPLOY_PATH"),
                ((Map<String, Object>) migration.get("env")).get("DEPLOY_PATH"));
        assertEquals(ServerSettings.job(ServerSettings.DEPLOY_WORKFLOW, "deploy").get("strategy"),
                ServerSettings.job(WORKFLOW, "write").get("strategy"));
        assertEquals("production-deploy-main", ((Map<String, Object>) migration.get("concurrency")).get("group"),
                "never while a deploy reads the file");
        assertFalse(java.util.regex.Pattern.compile("(?m)^\\s*(docker|systemctl|sudo)\\s")
                .matcher(String.valueOf(writeInputs().get("script"))).find(), "it restarts nothing");
    }

    // ── Running it ───────────────────────────────────────────────────────────

    @Test
    void itWritesEveryKeyInTheTemplatesOrderPrivately() throws Exception {
        Run run = migrate(false, everyKey(Map.of("JWT_SECRET", "jwt $HOME `id` value", "COD_ENABLED", "false")));

        assertEquals(0, run.exit(), run.output());
        assertEquals(new ArrayList<>(ServerSettings.template().keySet()), new ArrayList<>(written().keySet()));
        assertEquals("jwt $HOME `id` value", written().get("JWT_SECRET"));
        assertEquals("", written().get("DB_PASSWORD"), "an empty value is written as KEY=''");
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(settingsFile)));
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(settingsFile.getParent())));
        for (String line : Files.readAllLines(settingsFile)) {
            assertTrue(line.startsWith("#") || line.matches("^[A-Z][A-Z0-9_]*='[^']*'$"), line);
        }
        String header = Files.readString(settingsFile);
        assertTrue(header.startsWith("# Backend settings"), header);
        assertTrue(header.contains("Generated by .github/workflows/server-env-migrate.yml on 2026-12-02"));
        assertTrue(header.contains("Keep this file identical on both web servers."));
        try (Stream<Path> files = Files.list(settingsFile.getParent())) {
            assertEquals(List.of(settingsFile), files.toList(), "no temporary file is left behind");
        }
    }

    @Test
    void itPrintsTheKeyCountAndFingerprintAndNoValue() throws Exception {
        Run run = migrate(false, everyKey(Map.of("JWT_SECRET", "a-jwt-secret-value", "MFA_EXEMPT_EMAILS", "n8n@dithari.com")));

        assertEquals(0, run.exit(), run.output());
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(settingsFile));
        assertTrue(run.output().contains(ServerSettings.template().size() + " keys, fingerprint "
                + HexFormat.of().formatHex(digest).substring(0, 12) + "."), run.output());
        assertFalse(run.output().contains("a-jwt-secret-value"));
        assertFalse(run.output().contains("n8n@dithari.com"));
    }

    @Test
    void theSameValuesGiveTheSameFileOnBothServers() throws Exception {
        Map<String, String> values = everyKey(Map.of("JWT_SECRET", "same", "DB_PASSWORD", "same too"));
        assertEquals(0, migrate(false, values).exit());
        byte[] first = Files.readAllBytes(settingsFile);

        assertEquals(0, migrate(true, values).exit());

        assertArrayEquals(first, Files.readAllBytes(settingsFile), "the header carries the run's date, not a time");
    }

    @Test
    void anExistingFileIsKeptUnlessOverwriteIsTicked() throws Exception {
        assertEquals(0, migrate(false, everyKey(Map.of("JWT_SECRET", "first"))).exit());

        Run refused = migrate(false, everyKey(Map.of("JWT_SECRET", "second")));

        assertEquals(1, refused.exit());
        assertTrue(refused.output().contains("is already on web-app-1, so nothing was written"), refused.output());
        assertEquals("first", written().get("JWT_SECRET"));

        assertEquals(0, migrate(true, everyKey(Map.of("JWT_SECRET", "second"))).exit());
        assertEquals("second", written().get("JWT_SECRET"));
    }

    @Test
    void aValueWithAQuoteOrALineBreakIsRefusedByNameAndNothingIsWritten() throws Exception {
        Run run = migrate(false, everyKey(Map.of(
                "JWT_SECRET", "it's-secret",
                "DB_PASSWORD", "line one\nline two",
                "REDIS_PASSWORD", "fine")));

        assertEquals(1, run.exit());
        assertTrue(run.output().contains("which the settings file cannot: DB_PASSWORD JWT_SECRET")
                || run.output().contains("which the settings file cannot: JWT_SECRET DB_PASSWORD"), run.output());
        assertFalse(run.output().contains("it's-secret") || run.output().contains("line two"), run.output());
        assertFalse(Files.exists(settingsFile));
        try (Stream<Path> files = Files.list(settingsFile.getParent())) {
            assertEquals(List.of(), files.toList(), "the temporary file is removed too");
        }
    }

    @Test
    void aValueEndingInABackslashIsRefusedBecauseComposeWouldReadAnEscapedQuote() throws Exception {
        Run run = migrate(false, everyKey(Map.of("DB_PASSWORD", "ends-in-a-backslash\\")));

        assertEquals(1, run.exit());
        assertTrue(run.output().contains("which the settings file cannot: DB_PASSWORD"), run.output());
        assertFalse(Files.exists(settingsFile));
    }

    @Test
    void theAppleKeyGoesOnOneLineWithALiteralBackslashNThatTheAppTurnsBack() throws Exception {
        String pem = "-----BEGIN PRIVATE KEY-----\r\nMIGTAgEAMBMGByqGSM49\nAgEGCCqGSM49AwEHBHkw\n-----END PRIVATE KEY-----\n";

        assertEquals(0, migrate(false, everyKey(Map.of("APPLE_PRIVATE_KEY", pem))).exit());

        String written = written().get("APPLE_PRIVATE_KEY");
        assertEquals("-----BEGIN PRIVATE KEY-----\\nMIGTAgEAMBMGByqGSM49\\nAgEGCCqGSM49AwEHBHkw\\n-----END PRIVATE KEY-----",
                written);
        // What AppleOAuthService.parsePrivateKey does first.
        assertEquals(pem.replace("\r", "").strip(), written.replace("\\n", "\n"));
    }

    @Test
    void anAppleKeyAlreadyOnOneLineIsKeptAsItIs() throws Exception {
        String oneLine = "-----BEGIN PRIVATE KEY-----\\nMIGTAgEA\\n-----END PRIVATE KEY-----";

        assertEquals(0, migrate(false, everyKey(Map.of("APPLE_PRIVATE_KEY", oneLine))).exit());

        assertEquals(oneLine, written().get("APPLE_PRIVATE_KEY"));
    }

    @Test
    void aCourierKeyWithLineBreaksIsWrittenAsBase64OfThePem() throws Exception {
        // CourierServiceTokenProvider does not turn a literal \n back, but decodes a value that is not a PEM.
        String pem = "-----BEGIN PRIVATE KEY-----\nMIIEvQIBADANBgkqhkiG9w0BAQEFAASC\nBKcwggSjAgEAAoIBAQC7\n-----END PRIVATE KEY-----\n";

        assertEquals(0, migrate(false, everyKey(Map.of("COURIER_SERVICE_PRIVATE_KEY", pem))).exit());

        String written = written().get("COURIER_SERVICE_PRIVATE_KEY");
        assertFalse(written.startsWith("-----"));
        assertEquals(pem, new String(Base64.getDecoder().decode(written), StandardCharsets.UTF_8));
    }

    @Test
    void aCourierKeyAlreadyInBase64IsKeptAsItIs() throws Exception {
        String base64 = Base64.getEncoder().encodeToString("-----BEGIN PRIVATE KEY-----\nMIIE\n-----END PRIVATE KEY-----\n".getBytes());

        assertEquals(0, migrate(false, everyKey(Map.of("COURIER_SERVICE_PRIVATE_KEY", base64))).exit());

        assertEquals(base64, written().get("COURIER_SERVICE_PRIVATE_KEY"));
    }

    @Test
    void aWrappedFirebaseKeyIsWrittenWithoutItsLineBreaks() throws Exception {
        // base64 -d skips line breaks, so the deploy decodes the same JSON from either.
        String json = "{\"type\":\"service_account\",\"project_id\":\"dithari\",\"private_key_id\":\"0123456789abcdef\"}";
        String wrapped = Base64.getMimeEncoder(16, "\n".getBytes()).encodeToString(json.getBytes());
        assertTrue(wrapped.contains("\n"));

        assertEquals(0, migrate(false, everyKey(Map.of("FIREBASE_SERVICE_ACCOUNT_KEY", wrapped))).exit());

        String written = written().get("FIREBASE_SERVICE_ACCOUNT_KEY");
        assertEquals(wrapped.replace("\n", ""), written);
        assertEquals(json, new String(Base64.getDecoder().decode(written), StandardCharsets.UTF_8));
    }
}
