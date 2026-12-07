package com.buyology.ecommerce.product.service;

import com.buyology.ecommerce.activity.service.ActivityActions;
import com.buyology.ecommerce.activity.service.ActivityChanges;
import com.buyology.ecommerce.activity.service.ActivityNames;
import com.buyology.ecommerce.activity.service.ActivityService;
import com.buyology.ecommerce.product.domain.ProductTranslation;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ProductActivityRecorderTest {

    private final ActivityService activity = mock(ActivityService.class);
    private final ActivityNames names = mock(ActivityNames.class);
    private final ProductActivityRecorder recorder = new ProductActivityRecorder(activity, names);
    private final UUID id = UUID.randomUUID();

    private static ProductActivityRecorder.Snapshot snap(String title, String... kv) {
        Map<String, String> f = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) f.put(kv[i], kv[i + 1]);
        return new ProductActivityRecorder.Snapshot(title, f);
    }

    private ActivityChanges recorded(String action) {
        ArgumentCaptor<ActivityChanges> c = ArgumentCaptor.forClass(ActivityChanges.class);
        verify(activity).record(eq(action), eq(ActivityActions.PRODUCT), eq(id), eq("Phone X"), isNull(), c.capture());
        return c.getValue();
    }

    @Test
    void onlyTheStockMovedIsAStockChange() {
        recorder.recordEdit(id, snap("Phone X", "status", "ACTIVE", "stock", "5"),
                snap("Phone X", "status", "ACTIVE", "stock", "3"), null);
        assertThat(recorded(ActivityActions.PRODUCT_STOCK_CHANGE).list())
                .containsExactly(new ActivityChanges.Change("stock", "5", "3"));
    }

    @Test
    void onlyTheStatusMovedIsAStatusChange() {
        recorder.recordEdit(id, snap("Phone X", "status", "ACTIVE", "stock", "5"),
                snap("Phone X", "status", "INACTIVE", "stock", "5"), ActivityChanges.of());
        recorded(ActivityActions.PRODUCT_STATUS_CHANGE);
    }

    @Test
    void anythingElseIsAnEditAndDescriptionsKeepNoText() {
        recorder.recordEdit(id,
                snap("Phone X", "title.en", "Phone X", "description.en", "Old words", "stock", "5"),
                snap("Phone X", "title.en", "Phone X", "description.en", "New words", "stock", "4"),
                ActivityChanges.of().set("photos", "1 added"));
        assertThat(recorded(ActivityActions.PRODUCT_UPDATE).list()).containsExactly(
                new ActivityChanges.Change("description.en", null, null),
                new ActivityChanges.Change("stock", "5", "4"),
                new ActivityChanges.Change("photos", null, "1 added"));
    }

    @Test
    void savingTheSameValuesRecordsNothing() {
        recorder.recordEdit(id, snap("Phone X", "stock", "5"), snap("Phone X", "stock", "5"), ActivityChanges.of());
        verifyNoInteractions(activity);
    }

    @Test
    void theEnglishTitleNamesTheProduct() {
        ProductTranslation az = mock(ProductTranslation.class);
        when(az.getLanguage()).thenReturn("AZ");
        when(az.getTitle()).thenReturn("Telefon");
        ProductTranslation en = mock(ProductTranslation.class);
        when(en.getLanguage()).thenReturn("en");
        when(en.getTitle()).thenReturn("Phone");
        assertThat(ProductActivityRecorder.titleOf(List.of(az, en))).isEqualTo("Phone");
        assertThat(ProductActivityRecorder.titleOf(List.of(az))).isEqualTo("Telefon");
        assertThat(ProductActivityRecorder.titleOf(null)).isNull();
    }

    @Test
    void withoutATitleItIsLookedUp() {
        when(names.productTitle(id)).thenReturn("Phone X");
        recorder.record(ActivityActions.PRODUCT_RESTORE, id, null, null);
        verify(activity).record(ActivityActions.PRODUCT_RESTORE, ActivityActions.PRODUCT, id, "Phone X", null, null, null);
    }
}
