package com.buyology.ecommerce.activity.service;

import com.buyology.ecommerce.activity.dto.ActivityEntryResponse;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ActivityQueryServiceTest {

    @Test
    void searchTextIsTakenLiterally() {
        assertThat(ActivityQueryService.likePattern("  Ali ")).isEqualTo("%ali%");
        assertThat(ActivityQueryService.likePattern("50%_off\\")).isEqualTo("%50\\%\\_off\\\\%");
    }

    @Test
    void storedChangesReadBack() {
        assertThat(ActivityQueryService.changes(
                "[{\"field\":\"status\",\"from\":\"PAID\",\"to\":\"PACKAGING\"},{\"field\":\"phone\"},{\"nofield\":1}]"))
                .containsExactly(
                        new ActivityEntryResponse.Change("status", "PAID", "PACKAGING"),
                        new ActivityEntryResponse.Change("phone", null, null));
        assertThat(ActivityQueryService.changes(null)).isEmpty();
        assertThat(ActivityQueryService.changes("{broken")).isEmpty();
        assertThat(ActivityQueryService.changes("{\"field\":\"x\"}")).isEmpty();
    }
}
