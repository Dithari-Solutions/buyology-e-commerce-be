package com.buyology.ecommerce.distributor.schema;

import jakarta.persistence.Entity;
import org.hibernate.boot.Metadata;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.mapping.Column;
import org.hibernate.mapping.PersistentClass;
import org.hibernate.mapping.Table;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Production runs Hibernate with ddl-auto=validate, so a distributor entity and its Flyway table that
 * disagree stop the backend from starting, and no integration test can show it here (no Docker). This
 * reads V80–V83 and the Hibernate mapping of every distributor entity, offline, and checks them against
 * each other: every mapped table and column exists with a compatible type and length, every NOT NULL column
 * the SQL declares without a default is one the entity always writes, and no table has columns the entity
 * does not know about.
 */
class DistributorSchemaMatchesMigrationsTest {

    /**
     * Every distributor migration from V80 on (checkpoint 1's V80–V83 and checkpoint 2's), found by name so a new
     * one is checked without editing this list: {@code V<n>__distributor_*.sql} with n ≥ 80, in version order.
     */
    private static final List<String> MIGRATIONS = distributorMigrations();

    private static List<String> distributorMigrations() {
        Pattern name = Pattern.compile("V(\\d+)__distributor_[\\w]+\\.sql");
        try (var files = Files.list(Path.of("src/main/resources/db/migration"))) {
            return files.map(f -> f.getFileName().toString())
                    .filter(f -> name.matcher(f).matches() && Integer.parseInt(name.matcher(f).replaceAll("$1")) >= 80)
                    .sorted(java.util.Comparator.comparingInt(f -> Integer.parseInt(name.matcher(f).replaceAll("$1"))))
                    .toList();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    record SqlColumn(String name, String type, boolean notNull, boolean hasDefault) {}

    private static StandardServiceRegistry registry;
    private static Metadata metadata;
    private static Map<String, Map<String, SqlColumn>> sqlTables;

    @BeforeAll
    static void readBothSides() throws Exception {
        registry = new StandardServiceRegistryBuilder()
                .applySetting("hibernate.dialect", "org.hibernate.dialect.PostgreSQLDialect")
                .applySetting("hibernate.boot.allow_jdbc_metadata_access", "false")
                .applySetting("hibernate.hbm2ddl.auto", "none")
                .build();
        MetadataSources sources = new MetadataSources(registry);
        var scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Entity.class));
        for (var candidate : scanner.findCandidateComponents("com.buyology.ecommerce.distributor")) {
            sources.addAnnotatedClass(Class.forName(candidate.getBeanClassName()));
        }
        metadata = sources.buildMetadata();
        sqlTables = parseMigrations();
    }

    @AfterAll
    static void tearDown() {
        StandardServiceRegistryBuilder.destroy(registry);
    }

    private static Map<String, Map<String, SqlColumn>> parseMigrations() throws IOException {
        Map<String, Map<String, SqlColumn>> tables = new LinkedHashMap<>();
        Pattern create = Pattern.compile("CREATE TABLE IF NOT EXISTS (\\w+) \\((.*?)\\n\\);", Pattern.DOTALL);
        // DOTALL: a column whose CHECK runs over several lines is still one column.
        Pattern column = Pattern.compile("^\\s*(\\w+)\\s+([A-Z]+(?:\\s*\\(\\s*\\d+(?:\\s*,\\s*\\d+)?\\s*\\))?)(.*)$",
                Pattern.DOTALL);
        Pattern alter = Pattern.compile("ALTER TABLE (\\w+) ADD COLUMN IF NOT EXISTS (\\w+)\\s+"
                + "([A-Z]+(?:\\s*\\(\\s*\\d+(?:\\s*,\\s*\\d+)?\\s*\\))?)([^;]*);");
        for (String file : MIGRATIONS) {
            String sql = Files.readString(Path.of("src/main/resources/db/migration", file));
            Matcher m = create.matcher(sql);
            while (m.find()) {
                Map<String, SqlColumn> columns = new LinkedHashMap<>();
                for (String line : splitColumns(m.group(2))) {
                    String trimmed = line.trim();
                    if (trimmed.isEmpty() || trimmed.startsWith("CONSTRAINT") || trimmed.startsWith("PRIMARY KEY")) continue;
                    Matcher c = column.matcher(trimmed);
                    if (!c.matches()) continue;
                    String rest = c.group(3).toUpperCase(Locale.ROOT);
                    columns.put(c.group(1).toLowerCase(Locale.ROOT), new SqlColumn(c.group(1).toLowerCase(Locale.ROOT),
                            c.group(2).replace(" ", "").toLowerCase(Locale.ROOT),
                            rest.contains("NOT NULL") || rest.contains("PRIMARY KEY"), rest.contains("DEFAULT")));
                }
                tables.put(m.group(1).toLowerCase(Locale.ROOT), columns);
            }
            // Columns later migrations add to these tables (checkpoint 2).
            Matcher a = alter.matcher(sql);
            while (a.find()) {
                Map<String, SqlColumn> columns = tables.get(a.group(1).toLowerCase(Locale.ROOT));
                if (columns == null) continue;
                String rest = a.group(4).toUpperCase(Locale.ROOT);
                columns.put(a.group(2).toLowerCase(Locale.ROOT), new SqlColumn(a.group(2).toLowerCase(Locale.ROOT),
                        a.group(3).replace(" ", "").toLowerCase(Locale.ROOT), rest.contains("NOT NULL"), rest.contains("DEFAULT")));
            }
        }
        return tables;
    }

    /** Splits a CREATE TABLE body on the commas between columns, not those inside parentheses. */
    private static List<String> splitColumns(String body) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        StringBuilder current = new StringBuilder();
        for (char ch : body.toCharArray()) {
            if (ch == '(') depth++;
            if (ch == ')') depth--;
            if (ch == ',' && depth == 0) {
                out.add(current.toString());
                current.setLength(0);
            } else {
                current.append(ch);
            }
        }
        out.add(current.toString());
        return out;
    }

    private static List<Table> mappedTables() {
        List<Table> tables = new ArrayList<>();
        for (PersistentClass entity : metadata.getEntityBindings()) {
            tables.add(entity.getTable());
        }
        metadata.getCollectionBindings().forEach(collection -> tables.add(collection.getCollectionTable()));
        return tables;
    }

    /** Hibernate's DDL type and the migration's, as one comparable family plus size. */
    private static String normalize(String type) {
        String t = type.toLowerCase(Locale.ROOT).replace(" ", "");
        if (t.startsWith("timestamp(6)withtimezone") || t.equals("timestamptz") || t.startsWith("timestampwithtimezone")) {
            return "timestamptz";
        }
        if (t.startsWith("varchar") || t.startsWith("charactervarying")) {
            return "varchar" + t.replaceAll("^[a-z]+", "");
        }
        if (t.equals("int") || t.equals("int4") || t.equals("integer")) return "integer";
        if (t.equals("int8") || t.equals("bigint")) return "bigint";
        if (t.equals("bool") || t.equals("boolean")) return "boolean";
        return t;
    }

    @Test
    void theMigrationsWereFound() {
        assertThat(sqlTables).containsKeys("distributor_companies", "distributor_orders", "distributor_stripe_events",
                "distributor_payment_intent_invoices", "distributor_package_companies");
    }

    @Test
    void everyMappedColumnExistsWithACompatibleType() {
        List<String> problems = new ArrayList<>();
        for (Table table : mappedTables()) {
            Map<String, SqlColumn> sql = sqlTables.get(table.getName().toLowerCase(Locale.ROOT));
            if (sql == null) {
                problems.add("table " + table.getName() + " has no CREATE TABLE in the distributor migrations");
                continue;
            }
            for (Column column : table.getColumns()) {
                String name = column.getName().toLowerCase(Locale.ROOT);
                SqlColumn declared = sql.get(name);
                if (declared == null) {
                    problems.add(table.getName() + "." + name + " is mapped but not created");
                    continue;
                }
                String mapped = normalize(column.getSqlType(metadata));
                String created = normalize(declared.type());
                if (!mapped.equals(created)) {
                    problems.add(table.getName() + "." + name + ": entity " + mapped + " vs migration " + created);
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    @Test
    void notNullColumnsAreAlwaysWrittenAndNoColumnIsUnmapped() {
        List<String> problems = new ArrayList<>();
        for (Table table : mappedTables()) {
            Map<String, SqlColumn> sql = sqlTables.get(table.getName().toLowerCase(Locale.ROOT));
            if (sql == null) continue;
            Map<String, Column> mapped = new LinkedHashMap<>();
            table.getColumns().forEach(column -> mapped.put(column.getName().toLowerCase(Locale.ROOT), column));
            for (SqlColumn declared : sql.values()) {
                Column column = mapped.get(declared.name());
                if (column == null) {
                    problems.add(table.getName() + "." + declared.name() + " is created but no entity maps it");
                } else if (declared.notNull() && !declared.hasDefault() && column.isNullable()) {
                    problems.add(table.getName() + "." + declared.name() + " is NOT NULL in SQL but nullable in the entity");
                }
            }
        }
        assertThat(problems).isEmpty();
    }
}
