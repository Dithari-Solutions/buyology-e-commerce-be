package com.buyology.ecommerce.deploy;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The deploy script, run for real under bash with docker, curl and sleep stubbed out.
 *
 * <p>A workflow cannot be run before it is merged, and this one is the only thing standing between a
 * bad build and both replicas, so its failure paths are worth exercising rather than reading. The
 * script is taken straight from deploy.yml. Only the deploy path, the settings file, the Firebase path
 * and the Postgres address are swapped, the last for a local socket, so the real preflight sends its
 * real bytes. The settings file is a real one in a temporary folder, with the real template beside it.
 */
class DeployWorkflowTest {

    private static final Path WORKFLOW = ServerSettings.DEPLOY_WORKFLOW;
    private static final String OLD_COMPOSE = "old compose";
    private static final String NEW_COMPOSE = "new compose";

    private enum Postgres { ANSWERS_S, ANSWERS_N, HANGS_UP, SILENT }

    @TempDir Path temp;
    private Path work;
    private Path stubs;
    private Path settingsFolder;
    private Path settingsFile;
    private ServerSocket postgres;
    private Postgres behaviour = Postgres.ANSWERS_S;
    private final AtomicReference<byte[]> sslRequest = new AtomicReference<>();

    @SuppressWarnings("unchecked")
    private static Map<String, Object> job() throws IOException {
        return ServerSettings.job(WORKFLOW, "deploy");
    }

    private static Map<String, Object> sshStep() throws IOException {
        return ServerSettings.step(WORKFLOW, "deploy", "Deploy via SSH");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> sshInputs() throws IOException {
        return (Map<String, Object>) sshStep().get("with");
    }

    private static String script() throws IOException {
        return ServerSettings.deployScript();
    }

    private static void stub(Path directory, String name, String body) throws IOException {
        Path file = directory.resolve(name);
        Files.writeString(file, "#!/bin/bash\n" + body + "\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
    }

    @BeforeEach
    void buildTheHost() throws IOException {
        work = Files.createDirectories(temp.resolve("deploy"));
        stubs = Files.createDirectories(temp.resolve("bin"));
        Files.createDirectories(work.resolve("incoming/deploy"));
        Files.writeString(work.resolve("docker-compose.app.yml"), OLD_COMPOSE);
        Files.writeString(work.resolve("incoming/docker-compose.app.yml"), NEW_COMPOSE);
        // Where scp puts the template: it keeps the folder of every source it copies.
        Files.copy(ServerSettings.TEMPLATE, work.resolve("incoming/deploy/backend.env.example"));
        Files.writeString(temp.resolve("previous-image"), "sha256:running");
        healthyOn("sha-new");

        settingsFolder = Files.createDirectories(temp.resolve("secrets"));
        Files.setPosixFilePermissions(settingsFolder, PosixFilePermissions.fromString("rwx------"));
        settingsFile = settingsFolder.resolve("backend.env");
        writeSettings(Map.of());

        // docker: records each call, what compose file is live for an `up`, and which tag came up.
        stub(stubs, "docker", """
                echo "IMAGE_TAG=${IMAGE_TAG:-} $*" >> "$STUB_STATE/docker.log"
                case "$1" in
                  inspect)
                    case " $* " in
                      *".State"*) echo '{"Status":"unhealthy","FailingStreak":3,"Log":[{"ExitCode":1,"Output":"curl: (7) refused"}]}' ;;
                      *) [ -f "$STUB_STATE/previous-image" ] && cat "$STUB_STATE/previous-image" || exit 1 ;;
                    esac ;;
                  login) cat > /dev/null ;;
                  compose)
                    case " $* " in
                      *" config "*) if [ -f "$STUB_STATE/config-fails" ]; then echo "compose: cannot read the env file" >&2; exit 15; fi ;;
                      *" up "*)
                        cat docker-compose.app.yml >> "$STUB_STATE/compose-at-up.log"; echo >> "$STUB_STATE/compose-at-up.log"
                        echo "${DEPLOY_GID:-}" > "$STUB_STATE/deploy-gid"
                        # GNU stat first (CI), then BSD stat (macOS), whose -f means something else on Linux.
                        stat -c '%a' "$STUB_STATE/firebase.json" 2>/dev/null >> "$STUB_STATE/key-mode-at-up.log" \\
                          || stat -f '%Lp' "$STUB_STATE/firebase.json" >> "$STUB_STATE/key-mode-at-up.log"
                        echo "${IMAGE_TAG:-}" > "$STUB_STATE/running-tag"
                        if grep -qx "${IMAGE_TAG:-}" "$STUB_STATE/up-fails" 2>/dev/null; then exit 1; fi ;;
                      *" logs "*) cat "$STUB_STATE/app-logs" 2>/dev/null ;;
                    esac ;;
                esac
                exit 0""");
        stub(stubs, "curl", """
                if grep -qx "$(cat "$STUB_STATE/running-tag" 2>/dev/null)" "$STUB_STATE/healthy-tags"; then printf 200; else printf 503; fi""");
        stub(stubs, "sleep", "exit 0");
        stub(stubs, "base64", "cat");
        // macOS has no timeout(1). This one enforces a limit too, shorter so a silent server is quick.
        stub(stubs, "timeout", "shift; exec perl -e 'alarm 1; exec @ARGV' \"$@\"");

        postgres = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        Thread server = new Thread(() -> {
            while (!postgres.isClosed()) {
                try (Socket client = postgres.accept()) {
                    client.setSoTimeout(1_500);
                    InputStream in = client.getInputStream();
                    sslRequest.set(in.readNBytes(8));
                    switch (behaviour) {
                        case ANSWERS_S -> client.getOutputStream().write('S');
                        case ANSWERS_N -> client.getOutputStream().write('N');
                        case HANGS_UP -> { }
                        case SILENT -> Thread.sleep(1_500);
                    }
                } catch (IOException | InterruptedException ignored) {
                    // The next probe gets a new connection, or the socket is closed for good.
                }
            }
        });
        server.setDaemon(true);
        server.start();
    }

    @AfterEach
    void stopPostgres() throws IOException {
        postgres.close();
    }

    // ── The settings file on the host ────────────────────────────────────────

    /** Every required key with a distinctive value, then the Firebase key, then the test's own settings. */
    private Map<String, String> settingsWith(Map<String, String> settings) throws IOException {
        Map<String, String> all = new LinkedHashMap<>();
        for (String key : ServerSettings.required()) {
            all.put(key, "value-of-" + key.toLowerCase());
        }
        all.put("FIREBASE_SERVICE_ACCOUNT_KEY", "firebase-key");
        all.putAll(settings);
        return all;
    }

    private void writeSettings(Map<String, String> settings) throws IOException {
        StringBuilder file = new StringBuilder("# settings for the test host\n");
        settingsWith(settings).forEach((key, value) -> file.append(key).append("='").append(value).append("'\n"));
        writeSettingsFile(file.toString());
    }

    private void writeSettingsFile(String content) throws IOException {
        Files.writeString(settingsFile, content);
        Files.setPosixFilePermissions(settingsFile, PosixFilePermissions.fromString("rw-------"));
    }

    // ── Running it ───────────────────────────────────────────────────────────

    private void healthyOn(String... tags) throws IOException {
        Files.writeString(temp.resolve("healthy-tags"), String.join("\n", tags) + "\n");
    }

    private void upFailsOn(String tag) throws IOException {
        Files.writeString(temp.resolve("up-fails"), tag + "\n");
    }

    private record Run(int exit, String output, String dockerCalls, String composeAtEachUp) {
        boolean ranUp(String tag) {
            return dockerCalls.lines().anyMatch(call -> call.startsWith("IMAGE_TAG=" + tag + " ") && call.contains(" up -d"));
        }
    }

    private String read(String name) throws IOException {
        Path file = temp.resolve(name);
        return Files.exists(file) ? Files.readString(file) : "";
    }

    /** Runs the script with the settings file as it is now. */
    private Run run(String skipGates) throws Exception {
        String script = script()
                .replace("${{ env.DEPLOY_PATH }}", work.toString())
                .replace("${{ env.SERVER_ENV_FILE }}", settingsFile.toString())
                .replace("${{ matrix.name }}", "web-app-1")
                .replace("/opt/buyology/firebase/service-account.json", temp.resolve("firebase.json").toString())
                .replace("/dev/tcp/10.10.0.4/5432", "/dev/tcp/127.0.0.1/" + postgres.getLocalPort());
        assertFalse(script.contains("${{"), "every expression in the script must be accounted for here");
        Path file = temp.resolve("deploy.sh");
        Files.writeString(file, script);

        ProcessBuilder builder = new ProcessBuilder("bash", file.toString()).redirectErrorStream(true);
        Map<String, String> environment = builder.environment();
        environment.put("PATH", stubs + ":" + environment.get("PATH"));
        environment.put("STUB_STATE", temp.toString());
        // Exactly what the SSH step forwards, and nothing else.
        environment.put("IMAGE_TAG", "sha-new");
        environment.put("WG_BIND_IP", "10.10.0.2");
        environment.put("DOCKER_USERNAME", "buyology");
        environment.put("DOCKER_PASSWORD", "password");
        environment.put("DEPLOY_SKIP_GATES", skipGates);
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(60, TimeUnit.SECONDS), output);
        return new Run(process.exitValue(), output, read("docker.log"), read("compose-at-up.log"));
    }

    private Run deploy(String skipGates, Map<String, String> settings) throws Exception {
        writeSettings(settings);
        return run(skipGates);
    }

    private Run deploy(String skipGates) throws Exception {
        return deploy(skipGates, Map.of());
    }

    private Run deploy() throws Exception {
        return deploy("false");
    }

    private void assertNothingWasTouched(Run run) throws IOException {
        assertEquals(1, run.exit(), run.output());
        assertEquals("", run.dockerCalls(), "not even a pull or a tag");
        assertEquals(OLD_COMPOSE, Files.readString(work.resolve("docker-compose.app.yml")));
        assertFalse(Files.exists(temp.resolve("firebase.json")));
    }

    /** One line of the run log's summary of the switches, as the script's printf lays it out. */
    private static String summary(String name, String value) {
        return String.format("  %-38s %s%n", name, value).replace(System.lineSeparator(), "\n");
    }

    private static String fingerprint(Path file) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file));
        return HexFormat.of().formatHex(digest).substring(0, 12);
    }

    // ── The workflow itself ──────────────────────────────────────────────────

    @Test
    void theScriptParses() throws Exception {
        Path file = temp.resolve("syntax.sh");
        Files.writeString(file, script().replaceAll("\\$\\{\\{[^}]*}}", "placeholder"));

        Process process = new ProcessBuilder("bash", "-n", file.toString()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

        assertEquals(0, process.waitFor(), output);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aFailureOnTheFirstHostStopsTheSecond() throws IOException {
        Map<String, Object> strategy = (Map<String, Object>) job().get("strategy");

        assertEquals(Boolean.TRUE, strategy.get("fail-fast"));
        assertEquals(1, strategy.get("max-parallel"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void theOverrideActuallyReachesTheHost() throws IOException {
        // A variable missing from `envs` is simply unset over there, and the deploy fails on `set -u`.
        Map<String, Object> environment = (Map<String, Object>) sshStep().get("env");

        assertEquals("${{ vars.DEPLOY_SKIP_GATES || 'false' }}", environment.get("DEPLOY_SKIP_GATES"));
        assertTrue(List.of(String.valueOf(sshInputs().get("envs")).split(",")).contains("DEPLOY_SKIP_GATES"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void theSshStepSendsOnlyWhatBelongsToTheDeployItself() throws IOException {
        Set<String> deployOnly = Set.of("IMAGE_TAG", "WG_BIND_IP", "DEPLOY_SKIP_GATES", "DOCKER_USERNAME", "DOCKER_PASSWORD");
        Map<String, Object> environment = (Map<String, Object>) sshStep().get("env");

        assertEquals(deployOnly, environment.keySet(), "app settings come from the server's settings file");
        assertEquals(deployOnly, new HashSet<>(Arrays.asList(String.valueOf(sshInputs().get("envs")).split(","))));
    }

    @Test
    void theWorkflowReadsNoAppSettingFromGitHub() throws IOException {
        String workflow = Files.readString(WORKFLOW);

        Set<String> secrets = Pattern.compile("secrets\\.([A-Z0-9_]+)").matcher(workflow).results()
                .map(match -> match.group(1)).collect(Collectors.toCollection(TreeSet::new));
        Set<String> variables = Pattern.compile("vars\\.([A-Z0-9_]+)").matcher(workflow).results()
                .map(match -> match.group(1)).collect(Collectors.toCollection(TreeSet::new));
        Set<String> indirect = Pattern.compile("secrets\\[([a-z_.]+)]").matcher(workflow).results()
                .map(match -> match.group(1)).collect(Collectors.toCollection(TreeSet::new));

        assertEquals(new TreeSet<>(Set.of("DOCKER_PASSWORD", "DOCKER_USERNAME", "VPS_SSH_KEY", "VPS_USER")), secrets);
        assertEquals(new TreeSet<>(Set.of("matrix.fingerprint_secret", "matrix.host_secret")), indirect);
        assertEquals(Set.of("DEPLOY_SKIP_GATES"), variables);
    }

    @Test
    void theScriptExportsOnlyWhatComposeMustNotTakeFromTheSettingsFile() throws IOException {
        // A variable in the deploy shell beats the same key in --env-file, so each export overrides the file.
        Set<String> exported = new TreeSet<>();
        Matcher export = Pattern.compile("(?m)^\\s*export\\s+(.+)$").matcher(script());
        while (export.find()) {
            for (String word : export.group(1).trim().split("\\s+")) {
                exported.add(word.replaceAll("=.*", ""));
            }
        }

        assertEquals(new TreeSet<>(ServerSettings.FROM_THE_DEPLOY_SHELL), exported);
        assertTrue(script().contains("rm -f .env"), "a stray project .env must never be read");
    }

    @Test
    @SuppressWarnings("unchecked")
    void theSettingsFileIsWhereTheDocsSay() throws IOException {
        Map<String, Object> env = (Map<String, Object>) ServerSettings.workflow(WORKFLOW).get("env");

        assertEquals(env.get("DEPLOY_PATH") + "/secrets/backend.env", env.get("SERVER_ENV_FILE"));
        assertTrue(Files.readString(Path.of("docs/ops/server-env.md")).contains(String.valueOf(env.get("SERVER_ENV_FILE"))));
        assertTrue(script().contains("SERVER_ENV_FILE=\"${{ env.SERVER_ENV_FILE }}\""));
    }

    @Test
    void everyComposeCallInTheScriptNamesTheSettingsFile() throws IOException {
        Matcher compose = Pattern.compile("docker compose(.{0,40})").matcher(script());
        int calls = 0;
        while (compose.find()) {
            calls++;
            assertTrue(compose.group(1).startsWith(" --env-file "), "docker compose" + compose.group(1));
        }
        assertEquals(2, calls, "the dc() function and the hint printed for humans");
        assertFalse(Pattern.compile("(?m)^\\s*(IMAGE_TAG=\\S+ )?docker\\s+compose").matcher(script()).find(),
                "every call goes through dc()");
    }

    @Test
    void thePreflightProbesTheDatabaseTheAppIsConfiguredFor() throws IOException {
        String compose = Files.readString(ServerSettings.COMPOSE);

        assertTrue(compose.contains("jdbc:postgresql://10.10.0.4:5432/"), "the address moved: update the preflight too");
        assertTrue(script().contains("/dev/tcp/10.10.0.4/5432"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void theComposeFileAndTheTemplateArriveInStagingSoThePreflightCanRefuseBeforeEitherIsUsed() throws Exception {
        Map<String, Object> copy = (Map<String, Object>) ServerSettings.step(WORKFLOW, "deploy", "Copy app compose").get("with");

        assertEquals("${{ env.DEPLOY_PATH }}/incoming", copy.get("target"));
        assertEquals(List.of("docker-compose.app.yml", "deploy/backend.env.example"),
                List.of(String.valueOf(copy.get("source")).split(",")));
        assertTrue(script().contains("SERVER_ENV_TEMPLATE=incoming/deploy/backend.env.example"));
    }

    // ── Preflight: the settings file ─────────────────────────────────────────

    @Test
    void aMissingSettingsFileStopsTheDeployBeforeAnythingIsTouched() throws Exception {
        Files.delete(settingsFile);

        Run run = run("false");

        assertNothingWasTouched(run);
        assertTrue(run.output().contains(settingsFile + " is missing"), run.output());
    }

    @Test
    void aSettingsFileOthersCanReadIsRefusedEvenWhenGatesAreSkipped() throws Exception {
        writeSettings(Map.of());
        Files.setPosixFilePermissions(settingsFile, PosixFilePermissions.fromString("rw-r-----"));

        Run run = run("true");

        assertNothingWasTouched(run);
        assertTrue(run.output().contains("mode 640"), run.output());
        assertTrue(run.output().contains("chmod 600"), run.output());
    }

    @Test
    void aReadOnlySettingsFileIsFine() throws Exception {
        writeSettings(Map.of());
        Files.setPosixFilePermissions(settingsFile, PosixFilePermissions.fromString("r--------"));

        assertEquals(0, run("false").exit());
    }

    @Test
    void aSettingsFolderOthersCanOpenIsRefused() throws Exception {
        Files.setPosixFilePermissions(settingsFolder, PosixFilePermissions.fromString("rwxr-xr-x"));

        Run run = deploy();

        assertNothingWasTouched(run);
        assertTrue(run.output().contains("chmod 700"), run.output());
    }

    @Test
    void aMissingRequiredSettingStopsTheDeployByNameAndPrintsNoValue() throws Exception {
        Map<String, String> settings = settingsWith(Map.of("DB_PASSWORD", ""));
        settings.remove("JWT_SECRET");
        StringBuilder file = new StringBuilder();
        settings.forEach((key, value) -> file.append(key).append("='").append(value).append("'\n"));
        writeSettingsFile(file.toString());

        Run run = run("false");

        assertNothingWasTouched(run);
        assertTrue(run.output().contains("Required settings are missing or empty"), run.output());
        assertTrue(run.output().contains(" JWT_SECRET"), run.output());
        assertTrue(run.output().contains(" DB_PASSWORD"), run.output());
        assertFalse(run.output().contains("REDIS_PASSWORD"), "only the missing ones are named: " + run.output());
        for (String value : settings.values()) {
            if (!value.isEmpty()) {
                assertFalse(run.output().contains(value), "a value reached the run log: " + value);
            }
        }
    }

    @Test
    void theRequiredKeysAreTheOnesTheTemplateMarks() throws Exception {
        // Each marked key, missing on its own, stops the deploy: the template's marks are what the script reads.
        for (String key : ServerSettings.required()) {
            Run run = deploy("false", Map.of(key, ""));

            assertEquals(1, run.exit(), key);
            assertTrue(run.output().contains("empty in " + settingsFile + ": " + key), key + ": " + run.output());
        }
    }

    @Test
    void aLineThatIsNotASettingIsRefusedByItsNumberOnly() throws Exception {
        String content = Files.readString(settingsFile) + "PAYMOB_HMAC_SECRET='first half\nsecond-half-of-the-secret'\n";
        writeSettingsFile(content);
        int line = (int) content.lines().count();

        Run run = run("false");

        assertNothingWasTouched(run);
        assertTrue(run.output().contains("line(s) " + line), run.output());
        assertFalse(run.output().contains("second-half-of-the-secret"), run.output());
    }

    @Test
    void aValueWithAQuoteInsideIsRefused() throws Exception {
        writeSettingsFile(Files.readString(settingsFile) + "SENDGRID_API_KEY='it's-a-secret'\n");

        Run run = run("false");

        assertNothingWasTouched(run);
        assertTrue(run.output().contains("cannot contain a single quote"), run.output());
        assertFalse(run.output().contains("it's-a-secret"), run.output());
    }

    @Test
    void aValueEndingInABackslashIsRefusedBecauseComposeWouldReadAnEscapedQuote() throws Exception {
        String content = Files.readString(settingsFile);
        writeSettingsFile(content + "APPLE_PRIVATE_KEY='-----BEGIN PRIVATE KEY-----\\nMIGT\\n-----END PRIVATE KEY-----'\n"
                + "SENDGRID_API_KEY='ends-in-a-backslash\\'\n");

        Run run = run("false");

        assertNothingWasTouched(run);
        assertTrue(run.output().contains("line(s) " + (content.lines().count() + 2) + "."),
                "only the second line; a literal \\n inside a value is fine: " + run.output());
        assertFalse(run.output().contains("ends-in-a-backslash"), run.output());
    }

    @Test
    void aKeyTheTemplateDoesNotListIsAWarningByNameOnly() throws Exception {
        Run run = deploy("false", Map.of("JWT_SECERT", "misspelt-secret-value", "COD_ENABLE", "true"));

        assertEquals(0, run.exit(), run.output());
        assertTrue(run.output().contains("WARNING: keys in " + settingsFile + " that the template does not list"),
                run.output());
        assertTrue(run.output().contains("so they reach nothing: COD_ENABLE JWT_SECERT\n"), run.output());
        assertFalse(run.output().contains("misspelt-secret-value"));
    }

    @Test
    void aKeySetTwiceAndAnUnquotedValueAreWarnings() throws Exception {
        writeSettingsFile(Files.readString(settingsFile) + "COD_ENABLED='false'\nCOD_ENABLED='true'\nVAT_COUNTRIES=UAE\n");

        Run run = run("false");

        assertEquals(0, run.exit(), run.output());
        assertTrue(run.output().contains("(the last line counts): COD_ENABLED"), run.output());
        assertTrue(run.output().contains("not in single quotes, in which compose expands $ and backslashes: VAT_COUNTRIES"),
                run.output());
        assertTrue(run.output().contains(summary("COD_ENABLED", "true")), "the last line counts: " + run.output());
    }

    @Test
    void theRunLogShowsTheFilesFingerprintAndKeyCount() throws Exception {
        Run run = deploy();

        assertEquals(0, run.exit(), run.output());
        int keys = settingsWith(Map.of()).size();
        assertTrue(run.output().contains("Settings file on web-app-1: " + keys + " keys, fingerprint "
                + fingerprint(settingsFile) + "."), run.output());
    }

    @Test
    void aSettingsFileComposeCannotReadStopsTheDeployBeforeThePullOrTheSwap() throws Exception {
        Files.writeString(temp.resolve("config-fails"), "");

        Run run = deploy();

        assertEquals(1, run.exit(), run.output());
        assertTrue(run.output().contains("Compose could not read " + settingsFile), run.output());
        assertTrue(run.dockerCalls().lines().allMatch(call -> call.contains(" config --quiet")), run.dockerCalls());
        assertEquals(OLD_COMPOSE, Files.readString(work.resolve("docker-compose.app.yml")));
        assertFalse(Files.exists(temp.resolve("firebase.json")));
    }

    @Test
    void everyComposeCallTheDeployMakesReadsTheSettingsFile() throws Exception {
        healthyOn("rollback");

        Run run = deploy();

        List<String> compose = run.dockerCalls().lines().filter(call -> call.contains(" compose ")).toList();
        assertTrue(compose.size() >= 5, "config, pull, up, ps, and the rollback's up: " + compose);
        for (String call : compose) {
            assertTrue(call.contains(" compose --env-file " + settingsFile + " -f "), call);
        }
        assertTrue(run.ranUp("rollback"));
        assertTrue(run.output().contains("docker compose --env-file " + settingsFile + " -f docker-compose.app.yml logs app"),
                "the hint for humans: " + run.output());
    }

    @Test
    void aValueWithDollarSignsBackticksAndSpacesIsTakenLiterally() throws Exception {
        String firebase = "fire $HOME `touch tick` $(touch dollar) key";
        String key = "$JWT_SECRET ${MFA_ENABLED} `id` and spaces, long enough";

        Run run = deploy("false", Map.of("FIREBASE_SERVICE_ACCOUNT_KEY", firebase,
                "MFA_ENABLED", "true", "MFA_SECRET_ENCRYPTION_KEY", key));

        assertEquals(0, run.exit(), run.output());
        assertEquals(firebase, Files.readString(temp.resolve("firebase.json")), "the getter must not evaluate a value");
        assertFalse(Files.exists(work.resolve("tick")) || Files.exists(work.resolve("dollar")));
        assertFalse(run.output().contains(key));
    }

    @Test
    void theSettingsFileIsNeverSourced() throws IOException {
        assertFalse(Pattern.compile("(?m)^\\s*(source|\\.)\\s").matcher(script()).find());
        assertFalse(script().contains("set -a"));
        assertFalse(script().contains("eval "));
    }

    // ── Preflight: Postgres ──────────────────────────────────────────────────

    @Test
    void thePreflightSendsTheEightByteSslRequest() throws Exception {
        assertEquals(0, deploy().exit());

        assertEquals("0000000804d2162f", HexFormat.of().formatHex(sslRequest.get()));
    }

    @Test
    void aPostgresThatDeclinesSslStillPasses() throws Exception {
        behaviour = Postgres.ANSWERS_N;

        assertEquals(0, deploy().exit());
    }

    @Test
    void aPostgresThatHangsUpStopsTheDeployBeforeAnythingIsTouched() throws Exception {
        behaviour = Postgres.HANGS_UP;

        assertNothingWasTouched(deploy());
    }

    @Test
    void aPostgresThatStaysSilentStopsTheDeployBeforeAnythingIsTouched() throws Exception {
        behaviour = Postgres.SILENT;

        assertNothingWasTouched(deploy());
    }

    @Test
    void aPostgresThatRefusesConnectionsStopsTheDeployBeforeAnythingIsTouched() throws Exception {
        postgres.close();

        assertNothingWasTouched(deploy());
    }

    // ── Two-factor settings, read from the settings file ─────────────────────

    private static final String MFA_KEY = "mfa-encryption-key-abcdefghijklmnopqrstuvwxyz-0123";

    @Test
    void twoFactorWithoutAnEncryptionKeyStopsTheDeployBeforeAnythingIsTouched() throws Exception {
        // The app would refuse to start, and the rollback would bring the old image up with MFA on.
        Run run = deploy("false", Map.of("MFA_ENABLED", "true", "MFA_SECRET_ENCRYPTION_KEY", ""));

        assertNothingWasTouched(run);
        assertTrue(run.output().contains("MFA_SECRET_ENCRYPTION_KEY"), run.output());
    }

    @Test
    void twoFactorWithAShortKeyOrTheJwtSecretStopsTheDeployEvenWhenGatesAreSkipped() throws Exception {
        assertNothingWasTouched(deploy("true", Map.of("MFA_ENABLED", "true", "MFA_SECRET_ENCRYPTION_KEY", "short")));
        Run same = deploy("false", Map.of("MFA_ENABLED", "true",
                "MFA_SECRET_ENCRYPTION_KEY", MFA_KEY, "JWT_SECRET", MFA_KEY));
        assertNothingWasTouched(same);
        assertFalse(same.output().contains(MFA_KEY), "no value is printed");
    }

    @Test
    void twoFactorReadsTheLastLineForAKeyAsComposeDoes() throws Exception {
        writeSettings(Map.of("MFA_SECRET_ENCRYPTION_KEY", MFA_KEY));
        writeSettingsFile(Files.readString(settingsFile) + "MFA_ENABLED='false'\nMFA_ENABLED='true'\nMFA_SECRET_ENCRYPTION_KEY=''\n");

        assertNothingWasTouched(run("false"));
    }

    @Test
    void aShortExemptKeyStopsTheDeploy() throws Exception {
        assertNothingWasTouched(deploy("false", Map.of("MFA_EXEMPT_KEY", "too-short")));
    }

    @Test
    void twoFactorWithItsKeyDeploysAndTheRunLogShowsOnlyWhetherExemptionsAreSet() throws Exception {
        Run run = deploy("false", Map.of("MFA_ENABLED", "true", "MFA_SECRET_ENCRYPTION_KEY", MFA_KEY,
                "MFA_EXEMPT_EMAILS", "n8n@dithari.com", "MFA_EXEMPT_KEY", MFA_KEY + "-exempt"));

        assertEquals(0, run.exit(), run.output());
        assertTrue(run.ranUp("sha-new"));
        assertFalse(run.output().contains("n8n@dithari.com"), "the run log names no account");
        assertFalse(run.output().contains(MFA_KEY), "nor any key");
        assertTrue(run.output().contains(summary("MFA_EXEMPT_KEY", "set")), run.output());
    }

    @Test
    void twoFactorOffNeedsNoKey() throws Exception {
        assertEquals(0, deploy("false", Map.of("MFA_ENABLED", "false")).exit());
    }

    @Test
    void theRegistryCredentialIsRemovedFromTheHostAfterTheDeploy() throws Exception {
        Run run = deploy();

        assertEquals(0, run.exit(), run.output());
        assertTrue(run.dockerCalls().lines().anyMatch(call -> call.endsWith(" logout")), run.dockerCalls());
    }

    // ── The run log's summary of the switches ────────────────────────────────

    @Test
    void theSummaryShowsTheFilesValueOrTheTemplatesDefault() throws Exception {
        Run run = deploy("false", Map.of("COD_ENABLED", "true"));

        assertEquals(0, run.exit(), run.output());
        assertTrue(run.output().contains(summary("COD_ENABLED", "true")), run.output());
        assertTrue(run.output().contains(summary("VAT_RATE_PERCENT", "5 (default)")), run.output());
        assertTrue(run.output().contains(summary("VAT_COUNTRIES", "<empty = every market> (default)")), run.output());
        assertTrue(run.output().contains(summary("STRIPE_SECRET_KEY", "<none>")), run.output());
    }

    // ── Rollout and rollback ─────────────────────────────────────────────────

    @Test
    void aHealthyDeployGoesLiveAndRollsNothingBack() throws Exception {
        Run run = deploy();

        assertEquals(0, run.exit(), run.output());
        assertTrue(run.ranUp("sha-new"));
        assertFalse(run.ranUp("rollback"));
        assertTrue(run.dockerCalls().contains("tag sha256:running buyology/ecommerce-app:rollback"));
        assertEquals(NEW_COMPOSE, Files.readString(work.resolve("docker-compose.app.yml")));
        assertEquals(OLD_COMPOSE, Files.readString(work.resolve("docker-compose.app.yml.previous")));
    }

    @Test
    void aFailedHealthGateRollsBackToTheOldImageAndOldComposeFile() throws Exception {
        healthyOn("rollback");

        Run run = deploy();

        assertEquals(1, run.exit(), "the run must fail so the second host is not touched");
        assertTrue(run.ranUp("sha-new"));
        assertTrue(run.ranUp("rollback"), run.output());
        assertEquals(NEW_COMPOSE + "\n" + OLD_COMPOSE + "\n", run.composeAtEachUp());
        assertEquals(OLD_COMPOSE, Files.readString(work.resolve("docker-compose.app.yml")));
        assertTrue(run.output().contains("Rollback finished"), run.output());
    }

    @Test
    void aFailedDeployPrintsTheHealthStatusAndNoAppLog() throws Exception {
        // Everyone with repo access can read a run for 90 days, and the app log carries tokens,
        // signatures and customer data, so none of it is copied there, filtered or not.
        Files.writeString(temp.resolve("app-logs"), "app-1  | [WS] Authorization=[Bearer secret-token-value]\n");
        healthyOn("rollback");

        Run run = deploy();

        assertEquals(1, run.exit());
        assertFalse(run.output().contains("app-1  |"), run.output());
        assertFalse(run.dockerCalls().contains(" logs "), run.dockerCalls());
        assertTrue(run.output().contains("\"FailingStreak\":3"), "the health checks say why: " + run.output());
        assertFalse(script().contains("logs --tail"));
    }

    // ── The Firebase key ─────────────────────────────────────────────────────

    private String keyModes() throws IOException {
        return read("key-mode-at-up.log").strip();
    }

    @Test
    void theFirebaseKeyIsReadableByTheDeployGroupOnlyAndTheContainerJoinsIt() throws Exception {
        Run run = deploy();

        assertEquals(0, run.exit(), run.output());
        assertEquals("640", keyModes());
        assertEquals("firebase-key", Files.readString(temp.resolve("firebase.json")));
        assertFalse(read("deploy-gid").isBlank(), "compose needs DEPLOY_GID for group_add");
    }

    @Test
    void anEmptyFirebaseKeyKeepsTheKeyAlreadyOnTheHost() throws Exception {
        Files.writeString(temp.resolve("firebase.json"), "the key from an earlier deploy");

        Run run = deploy("false", Map.of("FIREBASE_SERVICE_ACCOUNT_KEY", ""));

        assertEquals(0, run.exit(), run.output());
        assertEquals("the key from an earlier deploy", Files.readString(temp.resolve("firebase.json")));
        assertEquals("640", keyModes());
    }

    @Test
    void anEmptyFirebaseKeyOnAHostWithoutOneLeavesAnEmptyFileNotAFolder() throws Exception {
        Run run = deploy("false", Map.of("FIREBASE_SERVICE_ACCOUNT_KEY", ""));

        assertEquals(0, run.exit(), run.output());
        assertTrue(Files.isRegularFile(temp.resolve("firebase.json")));
        assertEquals("", Files.readString(temp.resolve("firebase.json")));
        assertTrue(run.output().contains("WARNING: FIREBASE_SERVICE_ACCOUNT_KEY is empty"), run.output());
    }

    @Test
    void aRollbackToAComposeFileWithoutGroupAddGivesTheKeyItsOldModeBack() throws Exception {
        // OLD_COMPOSE predates group_add, so its container could not read a 0640 key and would not start.
        healthyOn("rollback");

        Run run = deploy();

        assertEquals(1, run.exit());
        assertEquals("640\n644", keyModes(), run.output());
    }

    @Test
    void composeRefusesToStartWithoutTheBindAddressOrTheDeployGroup() throws IOException {
        String compose = Files.readString(ServerSettings.COMPOSE);

        assertTrue(compose.contains("\"${WG_BIND_IP:?"), "an empty WG_BIND_IP publishes 8080 on every address");
        assertTrue(compose.contains("\"${DEPLOY_GID:?"), "group_add must not fall back to a default group");
    }

    @Test
    void aFailedDeployKeepsNoSecretsInTheRunLog() throws Exception {
        String jwt = "eyJhbGciOiJIUzI1NiJ9.eyJ1aWQiOiIxMjM0In0.c2lnbmF0dXJlLXZhbHVl";
        String signature = "c0ffee".repeat(21) + "ab";
        String apiKey = "ZXlKaGJHY2lPaUpJVXpVeE1pSXNJblI1Y0NJNklrcFhWQ0o5".repeat(3);
        Files.writeString(temp.resolve("app-logs"), String.join("\n",
                "app-1  | [WS] Authorization=[Bearer " + jwt + "]",
                "app-1  | token in a url ?t=" + jwt,
                "app-1  | [HMAC] computed512: " + signature,
                "app-1  | Paymob key " + apiKey,
                "app-1  | could not email customer.name+shop@example.com",
                "app-1  | Caused by: org.postgresql.util.PSQLException: Connection to 10.10.0.4:5432 refused",
                "app-1  |   at org.springframework.beans.factory.support.AbstractAutowireCapableBeanFactory.doCreateBean",
                ""));
        healthyOn("rollback");

        Run run = deploy();

        assertEquals(1, run.exit());
        assertFalse(run.output().contains(jwt), "a run log is readable by everyone with repo access");
        assertFalse(run.output().contains(signature));
        assertFalse(run.output().contains(apiKey));
        assertFalse(run.output().contains("customer.name+shop@example.com"));
        for (String value : settingsWith(Map.of()).values()) {
            assertFalse(run.output().contains(value), "a settings value reached the run log: " + value);
        }
    }

    @Test
    void aContainerThatCannotEvenStartRollsBackToo() throws Exception {
        // What a host that refused the compose file's sysctls would look like.
        upFailsOn("sha-new");
        healthyOn("rollback");

        Run run = deploy();

        assertEquals(1, run.exit());
        assertTrue(run.ranUp("rollback"), run.output());
        assertTrue(run.output().contains("Rollback finished"), run.output());
    }

    @Test
    void aRollbackThatFailsSaysSo() throws Exception {
        healthyOn("no-such-tag");

        Run run = deploy();

        assertEquals(1, run.exit());
        assertTrue(run.ranUp("rollback"));
        assertTrue(run.output().contains("the rollback did not become healthy either"), run.output());
    }

    @Test
    void aHostWithNoPreviousContainerHasNothingToRollBackTo() throws Exception {
        Files.delete(temp.resolve("previous-image"));
        Files.delete(work.resolve("docker-compose.app.yml"));
        healthyOn("no-such-tag");

        Run run = deploy();

        assertEquals(1, run.exit());
        assertFalse(run.ranUp("rollback"));
        assertFalse(run.dockerCalls().contains(" tag "), run.dockerCalls());
    }

    @Test
    void aFirstDeployOnAnEmptyHostStillGoesLive() throws Exception {
        Files.delete(temp.resolve("previous-image"));
        Files.delete(work.resolve("docker-compose.app.yml"));

        Run run = deploy();

        assertEquals(0, run.exit(), run.output());
        assertEquals(NEW_COMPOSE, Files.readString(work.resolve("docker-compose.app.yml")));
    }

    // ── The emergency override ───────────────────────────────────────────────

    @Test
    void theOverrideDeploysThroughADatabaseOutage() throws Exception {
        postgres.close();

        Run run = deploy("true");

        assertEquals(0, run.exit(), run.output());
        assertTrue(run.ranUp("sha-new"));
        assertTrue(run.output().contains("WARNING: DEPLOY_SKIP_GATES=true"), run.output());
    }

    @Test
    void theOverrideLeavesAnUnhealthyContainerInPlaceButStillFailsTheRun() throws Exception {
        postgres.close();
        healthyOn("no-such-tag");

        Run run = deploy("true");

        assertEquals(1, run.exit(), "a green run would send it on to the second host");
        assertFalse(run.ranUp("rollback"));
        assertEquals(NEW_COMPOSE, Files.readString(work.resolve("docker-compose.app.yml")));
    }
}
