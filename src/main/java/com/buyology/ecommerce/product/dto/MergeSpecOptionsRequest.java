package com.buyology.ecommerce.product.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.UUID;

/**
 * Folds duplicate options of one spec group (e.g. "16GB" and "16 GB") into a single one.
 * Validated in the service so every rule answers with its own 400 message.
 */
@Schema(description = "Merge duplicate options of a spec group into one kept option")
public class MergeSpecOptionsRequest {

    @Schema(description = "The option that survives; every reference to the merged options moves to it")
    private UUID keepOptionId;

    @Schema(description = "Options to fold into keepOptionId and then delete (non-empty, no duplicates, "
            + "must not contain keepOptionId)")
    private List<UUID> mergeOptionIds;

    public MergeSpecOptionsRequest() {
    }

    public MergeSpecOptionsRequest(UUID keepOptionId, List<UUID> mergeOptionIds) {
        this.keepOptionId = keepOptionId;
        this.mergeOptionIds = mergeOptionIds;
    }

    public UUID getKeepOptionId() { return keepOptionId; }
    public void setKeepOptionId(UUID keepOptionId) { this.keepOptionId = keepOptionId; }

    public List<UUID> getMergeOptionIds() { return mergeOptionIds; }
    public void setMergeOptionIds(List<UUID> mergeOptionIds) { this.mergeOptionIds = mergeOptionIds; }
}
