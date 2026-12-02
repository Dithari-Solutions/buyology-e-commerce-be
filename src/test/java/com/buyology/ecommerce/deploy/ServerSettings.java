package com.buyology.ecommerce.deploy;

import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the three files a production setting passes through on its way to the app: the settings template
 * (deploy/backend.env.example, whose keys the server's settings file holds), docker-compose.app.yml (which
 * substitutes them into the container's environment) and the deploy workflow.
 */
final class ServerSettings {

    static final Path TEMPLATE = Path.of("deploy/backend.env.example");
    static final Path COMPOSE = Path.of("docker-compose.app.yml");
    static final Path DEPLOY_WORKFLOW = Path.of(".github/workflows/deploy.yml");
    static final Path MIGRATION_WORKFLOW = Path.of(".github/workflows/server-env-migrate.yml");

    /** What compose takes from the deploy script's shell rather than from the settings file. */
    static final Set<String> FROM_THE_DEPLOY_SHELL =
            Set.of("IMAGE_TAG", "WG_BIND_IP", "DEPLOY_GID", "DOCKER_USERNAME", "PAYMOB_BASE_URL");

    /** Template keys the deploy script reads itself; compose never sees them. */
    static final Set<String> READ_BY_THE_DEPLOY_SCRIPT = Set.of("FIREBASE_SERVICE_ACCOUNT_KEY");

    private static final Pattern ENTRY = Pattern.compile("^([A-Za-z_][A-Za-z0-9_]*)='([^']*)'$");
    private static final Pattern VARIABLE = Pattern.compile("\\$\\{([A-Z0-9_]+)(?:(:-|:\\?)([^}]*))?}");

    private ServerSettings() {
    }

    static List<String> templateLines() throws IOException {
        return Files.readAllLines(TEMPLATE);
    }

    /** Every key of the template with the value it shows, in the template's order. */
    static Map<String, String> template() throws IOException {
        Map<String, String> entries = new LinkedHashMap<>();
        for (String line : templateLines()) {
            Matcher entry = ENTRY.matcher(line);
            if (entry.matches()) {
                entries.put(entry.group(1), entry.group(2));
            }
        }
        return entries;
    }

    /** Keys with a "# required" line in the comment block directly above them. */
    static Set<String> required() throws IOException {
        Set<String> required = new LinkedHashSet<>();
        boolean marked = false;
        for (String line : templateLines()) {
            Matcher entry = ENTRY.matcher(line);
            if (line.strip().equals("# required")) {
                marked = true;
            } else if (entry.matches()) {
                if (marked) {
                    required.add(entry.group(1));
                }
                marked = false;
            } else if (line.isBlank()) {
                marked = false;
            }
        }
        return required;
    }

    /**
     * Every variable compose substitutes, with its default: the text after ":-", "" for a plain ${NAME},
     * and null for ${NAME:?...}, which has none. Comment lines are skipped.
     */
    static Map<String, String> composeVariables() throws IOException {
        Map<String, String> variables = new LinkedHashMap<>();
        for (String line : Files.readAllLines(COMPOSE)) {
            if (line.strip().startsWith("#")) {
                continue;
            }
            Matcher variable = VARIABLE.matcher(line);
            while (variable.find()) {
                String operator = variable.group(2);
                String fallback = operator == null ? "" : operator.equals(":-") ? variable.group(3) : null;
                variables.putIfAbsent(variable.group(1), fallback);
            }
        }
        return variables;
    }

    /** The app service's environment, as compose hands it to the container. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> composeEnvironment() throws IOException {
        Map<String, Object> compose = new Yaml().load(Files.readString(COMPOSE));
        Map<String, Object> app = (Map<String, Object>) ((Map<String, Object>) compose.get("services")).get("app");
        return (Map<String, Object>) app.get("environment");
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> workflow(Path file) throws IOException {
        return (Map<String, Object>) new Yaml().load(Files.readString(file));
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> job(Path file, String name) throws IOException {
        return (Map<String, Object>) ((Map<String, Object>) workflow(file).get("jobs")).get(name);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> step(Path file, String job, String namePrefix) throws IOException {
        return ((List<Map<String, Object>>) job(file, job).get("steps")).stream()
                .filter(step -> String.valueOf(step.get("name")).startsWith(namePrefix))
                .findFirst().orElseThrow();
    }

    /** The deploy's remote script, as the "Deploy via SSH" step runs it. */
    @SuppressWarnings("unchecked")
    static String deployScript() throws IOException {
        return String.valueOf(((Map<String, Object>) step(DEPLOY_WORKFLOW, "deploy", "Deploy via SSH").get("with"))
                .get("script"));
    }

    /** The part of the deploy script that prints the feature switches into the run log. */
    static String deployRunLogSummary() throws IOException {
        String script = deployScript();
        return script.substring(script.indexOf("echo \"── Effective feature configuration"));
    }
}
