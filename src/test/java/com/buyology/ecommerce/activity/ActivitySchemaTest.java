package com.buyology.ecommerce.activity;

import com.buyology.ecommerce.activity.controller.AdminActivityController;
import com.buyology.ecommerce.activity.domain.ActivityEvent;
import com.buyology.ecommerce.role.PermissionConstants;
import com.buyology.ecommerce.role.RoleDataInitializer;
import jakarta.persistence.Column;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Production starts with ddl-auto=validate, so a column the migration and the entity disagree on
 * stops the server from starting. And a permission missing from the seed list can never be granted.
 */
class ActivitySchemaTest {

    @Test
    void theMigrationAndTheEntityHaveTheSameColumns() throws Exception {
        String sql;
        try (InputStream in = getClass().getResourceAsStream("/db/migration/V98__activity_events.sql")) {
            assertThat(in).as("V98__activity_events.sql on the classpath").isNotNull();
            sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        String body = sql.substring(sql.indexOf("CREATE TABLE"), sql.indexOf(");", sql.indexOf("CREATE TABLE")));
        Set<String> inSql = new TreeSet<>();
        Matcher m = Pattern.compile("(?m)^\\s+([a-z_]+)\\s+(UUID|TIMESTAMPTZ|VARCHAR|TEXT)").matcher(body);
        while (m.find()) inSql.add(m.group(1));

        Set<String> inEntity = Arrays.stream(ActivityEvent.class.getDeclaredFields())
                .map(f -> f.getAnnotation(Column.class))
                .filter(c -> c != null)
                .map(Column::name)
                .collect(Collectors.toCollection(TreeSet::new));

        assertThat(inSql).hasSize(12).isEqualTo(inEntity);
    }

    @Test
    void activityReadIsSeededAndGuardsTheEndpoint() throws Exception {
        Field f = RoleDataInitializer.class.getDeclaredField("ALL_PERMISSIONS");
        f.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<String> all = (List<String>) f.get(null);
        assertThat(all).contains(PermissionConstants.ACTIVITY_READ);
        assertThat(PermissionConstants.ACTIVITY_READ).isEqualTo("activity:read");

        PreAuthorize guard = Arrays.stream(AdminActivityController.class.getDeclaredMethods())
                .map(x -> x.getAnnotation(PreAuthorize.class))
                .filter(a -> a != null)
                .findFirst().orElseThrow();
        assertThat(guard.value()).contains("hasRole('SUPERADMIN')").contains("'activity:read'");
    }
}
