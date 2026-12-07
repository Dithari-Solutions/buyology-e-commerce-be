package com.buyology.ecommerce.activity.service;

import com.buyology.ecommerce.common.audit.AuditActions;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AuditActivityCopyTest {

    private static ActivityChanges.Change c(String field, String from, String to) {
        return new ActivityChanges.Change(field, from, to);
    }

    @Test
    void copiesOnlyStaffAccountAndRoleChangesThatWorked() {
        assertThat(AuditActivityCopy.wanted(AuditActions.ADMIN_ROLE_ASSIGN, "SUCCESS")).isTrue();
        assertThat(AuditActivityCopy.wanted(AuditActions.ROLE_PERMISSION_CHANGE, "SUCCESS")).isTrue();
        assertThat(AuditActivityCopy.wanted(AuditActions.ADMIN_ROLE_ASSIGN, "FAILURE")).isFalse();
        assertThat(AuditActivityCopy.wanted("LOGIN", "SUCCESS")).isFalse();
        assertThat(AuditActivityCopy.wanted(null, "SUCCESS")).isFalse();
    }

    @Test
    void rolesGivenAndTakenAway() {
        assertThat(AuditActivityCopy.changes(AuditActions.ADMIN_ROLE_ASSIGN, "{\"role\":\"EDITOR, SUPPORT\"}").list())
                .containsExactly(c("role", null, "EDITOR"), c("role", null, "SUPPORT"));
        assertThat(AuditActivityCopy.changes(AuditActions.ADMIN_ROLE_REMOVE, "{\"role\":\"EDITOR\"}").list())
                .containsExactly(c("role", "EDITOR", null));
    }

    @Test
    void anAccountsOwnPermission() {
        assertThat(AuditActivityCopy.changes(AuditActions.ADMIN_PERMISSION_CHANGE,
                "{\"permission\":\"order:update\",\"from\":\"ALLOW\",\"to\":\"DENY\"}").list())
                .containsExactly(c("permission", "order:update ALLOW", "order:update DENY"));
        assertThat(AuditActivityCopy.changes(AuditActions.ADMIN_PERMISSION_CHANGE,
                "{\"permission\":\"order:update\",\"from\":\"ALLOW\"}").list())
                .containsExactly(c("permission", "order:update ALLOW", null));
    }

    @Test
    void aRolesPermissions() {
        assertThat(AuditActivityCopy.changes(AuditActions.ROLE_PERMISSION_CHANGE,
                "{\"permission\":\"+order:read,-order:update\"}").list())
                .containsExactly(c("permission", null, "order:read"), c("permission", "order:update", null));
    }

    @Test
    void unreadableDetailsAreNoChanges() {
        assertThat(AuditActivityCopy.changes(AuditActions.ADMIN_ROLE_ASSIGN, "not json").isEmpty()).isTrue();
        assertThat(AuditActivityCopy.changes(AuditActions.ADMIN_ROLE_ASSIGN, null).isEmpty()).isTrue();
    }
}
