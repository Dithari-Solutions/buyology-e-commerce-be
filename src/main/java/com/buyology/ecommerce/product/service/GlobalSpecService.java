package com.buyology.ecommerce.product.service;

import com.buyology.ecommerce.cart.domain.CartItemSpecSelection;
import com.buyology.ecommerce.cart.repository.CartItemSpecSelectionRepository;
import com.buyology.ecommerce.common.enums.Language;
import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.product.domain.GlobalSpecGroup;
import com.buyology.ecommerce.product.domain.GlobalSpecGroupTranslation;
import com.buyology.ecommerce.product.domain.GlobalSpecOption;
import com.buyology.ecommerce.product.domain.GlobalSpecOptionTranslation;
import com.buyology.ecommerce.product.domain.ProductMedia;
import com.buyology.ecommerce.product.domain.ProductSpecOption;
import com.buyology.ecommerce.product.domain.ProductVariantOption;
import com.buyology.ecommerce.product.dto.CreateGlobalSpecGroupRequest;
import com.buyology.ecommerce.product.dto.GlobalSpecGroupResponse;
import com.buyology.ecommerce.product.dto.MergeSpecOptionsRequest;
import com.buyology.ecommerce.product.dto.UpdateSpecGroupRequest;
import com.buyology.ecommerce.product.repository.GlobalSpecGroupRepository;
import com.buyology.ecommerce.product.repository.GlobalSpecGroupTranslationRepository;
import com.buyology.ecommerce.product.repository.GlobalSpecOptionRepository;
import com.buyology.ecommerce.product.repository.GlobalSpecOptionTranslationRepository;
import com.buyology.ecommerce.product.repository.ProductMediaRepository;
import com.buyology.ecommerce.product.repository.ProductSpecGroupRepository;
import com.buyology.ecommerce.product.repository.ProductSpecOptionRepository;
import com.buyology.ecommerce.product.repository.ProductSpecOptionTranslationRepository;
import com.buyology.ecommerce.product.repository.ProductVariantOptionRepository;
import com.buyology.ecommerce.supplier.domain.SupplierProductChangeRequest;
import com.buyology.ecommerce.supplier.repository.SupplierProductChangeRequestRepository;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class GlobalSpecService {

    private final GlobalSpecGroupRepository groupRepository;
    private final GlobalSpecGroupTranslationRepository groupTranslationRepository;
    private final GlobalSpecOptionRepository optionRepository;
    private final GlobalSpecOptionTranslationRepository optionTranslationRepository;
    private final ProductSpecGroupRepository productSpecGroupRepository;
    private final ProductSpecOptionRepository productSpecOptionRepository;
    private final ProductSpecOptionTranslationRepository productSpecOptionTranslationRepository;
    private final ProductVariantOptionRepository variantOptionRepository;
    private final ProductMediaRepository mediaRepository;
    private final CartItemSpecSelectionRepository cartSelectionRepository;
    private final SupplierProductChangeRequestRepository changeRequestRepository;

    public GlobalSpecService(
            GlobalSpecGroupRepository groupRepository,
            GlobalSpecGroupTranslationRepository groupTranslationRepository,
            GlobalSpecOptionRepository optionRepository,
            GlobalSpecOptionTranslationRepository optionTranslationRepository,
            ProductSpecGroupRepository productSpecGroupRepository,
            ProductSpecOptionRepository productSpecOptionRepository,
            ProductSpecOptionTranslationRepository productSpecOptionTranslationRepository,
            ProductVariantOptionRepository variantOptionRepository,
            ProductMediaRepository mediaRepository,
            CartItemSpecSelectionRepository cartSelectionRepository,
            SupplierProductChangeRequestRepository changeRequestRepository) {
        this.groupRepository = groupRepository;
        this.groupTranslationRepository = groupTranslationRepository;
        this.optionRepository = optionRepository;
        this.optionTranslationRepository = optionTranslationRepository;
        this.productSpecGroupRepository = productSpecGroupRepository;
        this.productSpecOptionRepository = productSpecOptionRepository;
        this.productSpecOptionTranslationRepository = productSpecOptionTranslationRepository;
        this.variantOptionRepository = variantOptionRepository;
        this.mediaRepository = mediaRepository;
        this.cartSelectionRepository = cartSelectionRepository;
        this.changeRequestRepository = changeRequestRepository;
    }

    @Transactional
    public ResponseEntity<ApiResponse<GlobalSpecGroupResponse>> createGroup(CreateGlobalSpecGroupRequest request) {
        if (groupRepository.existsByCode(request.getCode())) {
            throw new IllegalArgumentException(
                    "Global spec group with code '" + request.getCode() + "' already exists");
        }

        GlobalSpecGroup group = groupRepository.save(new GlobalSpecGroup(request.getCode()));

        List<GlobalSpecGroupTranslation> groupTranslations = groupTranslationRepository.saveAll(List.of(
                new GlobalSpecGroupTranslation(group, "AZ", request.getNameAz()),
                new GlobalSpecGroupTranslation(group, "EN", request.getNameEn()),
                new GlobalSpecGroupTranslation(group, "AR", request.getNameAr())));

        List<GlobalSpecGroupResponse.OptionDto> optionDtos = List.of();
        if (request.getOptions() != null && !request.getOptions().isEmpty()) {
            List<CreateGlobalSpecGroupRequest.OptionRequest> reqOptions = request.getOptions();
            List<GlobalSpecGroupResponse.OptionDto> built = new java.util.ArrayList<>();
            for (int i = 0; i < reqOptions.size(); i++) {
                CreateGlobalSpecGroupRequest.OptionRequest o = reqOptions.get(i);
                int order = o.getDisplayOrder() != null ? o.getDisplayOrder() : i;
                built.add(saveOption(group, o, order));
            }
            optionDtos = built;
        }

        return ApiResponse.created(toGroupResponse(group, groupTranslations, optionDtos),
                "Global spec group created successfully");
    }

    public ResponseEntity<ApiResponse<List<GlobalSpecGroupResponse>>> getAllGroups() {
        List<GlobalSpecGroupResponse> groups = groupRepository.findAll().stream()
                .map(g -> {
                    List<GlobalSpecGroupTranslation> groupTr = groupTranslationRepository.findAllByGroup_Id(g.getId());
                    List<GlobalSpecGroupResponse.OptionDto> opts = optionRepository
                            .findByGroupIdOrderByDisplayOrderAscCreatedAtAsc(g.getId()).stream()
                            .map(o -> {
                                List<GlobalSpecOptionTranslation> optTr =
                                        optionTranslationRepository.findAllByOption_Id(o.getId());
                                return toOptionDto(o, optTr);
                            })
                            .toList();
                    return toGroupResponse(g, groupTr, opts);
                })
                .toList();
        return ApiResponse.success(groups, "Global spec groups fetched successfully");
    }

    @Transactional
    public ResponseEntity<ApiResponse<GlobalSpecGroupResponse.OptionDto>> addOption(
            UUID groupId, CreateGlobalSpecGroupRequest.OptionRequest request) {
        GlobalSpecGroup group = groupRepository.findById(groupId)
                .orElseThrow(() -> new IllegalArgumentException("Global spec group not found: " + groupId));
        int order = request.getDisplayOrder() != null
                ? request.getDisplayOrder()
                : optionRepository.findMaxDisplayOrder(groupId) + 1;
        GlobalSpecGroupResponse.OptionDto dto = saveOption(group, request, order);
        return ApiResponse.created(dto, "Option added successfully");
    }

    /**
     * Reorders the options of a group so their display order matches the order
     * of the supplied id list (index 0 = first). Ids must all belong to the group.
     */
    @Transactional
    public ResponseEntity<ApiResponse<List<GlobalSpecGroupResponse.OptionDto>>> reorderOptions(
            UUID groupId, List<UUID> orderedOptionIds) {
        if (!groupRepository.existsById(groupId)) {
            throw new IllegalArgumentException("Global spec group not found: " + groupId);
        }
        List<GlobalSpecOption> options = optionRepository
                .findByGroupIdOrderByDisplayOrderAscCreatedAtAsc(groupId);
        java.util.Map<UUID, GlobalSpecOption> byId = new java.util.HashMap<>();
        for (GlobalSpecOption o : options) {
            byId.put(o.getId(), o);
        }

        int index = 0;
        for (UUID optionId : orderedOptionIds) {
            GlobalSpecOption option = byId.get(optionId);
            if (option == null) {
                throw new IllegalArgumentException(
                        "Option " + optionId + " does not belong to group " + groupId);
            }
            option.setDisplayOrder(index++);
        }
        // Any option not referenced in the request keeps its relative order after the listed ones.
        for (GlobalSpecOption o : options) {
            if (!orderedOptionIds.contains(o.getId())) {
                o.setDisplayOrder(index++);
            }
        }
        optionRepository.saveAll(options);

        List<GlobalSpecGroupResponse.OptionDto> dtos = optionRepository
                .findByGroupIdOrderByDisplayOrderAscCreatedAtAsc(groupId).stream()
                .map(o -> toOptionDto(o, optionTranslationRepository.findAllByOption_Id(o.getId())))
                .toList();
        return ApiResponse.success(dtos, "Options reordered successfully");
    }

    @Transactional
    public ResponseEntity<ApiResponse<Void>> deleteOption(UUID optionId) {
        GlobalSpecOption option = optionRepository.findById(optionId)
                .orElseThrow(() -> new IllegalArgumentException("Global spec option not found: " + optionId));
        productSpecOptionRepository.detachByGlobalOption(option.getId());
        optionTranslationRepository.deleteAll(
                optionTranslationRepository.findAllByOption_Id(option.getId()));
        optionRepository.delete(option);
        return ApiResponse.success(null, "Option deleted successfully");
    }

    /** Edit a group's display names (the code is immutable). */
    @Transactional
    public ResponseEntity<ApiResponse<GlobalSpecGroupResponse>> updateGroup(
            UUID groupId, UpdateSpecGroupRequest request) {
        GlobalSpecGroup group = groupRepository.findById(groupId)
                .orElseThrow(() -> new IllegalArgumentException("Global spec group not found: " + groupId));
        upsertGroupTranslation(group, "AZ", request.getNameAz());
        upsertGroupTranslation(group, "EN", request.getNameEn());
        upsertGroupTranslation(group, "AR", request.getNameAr());

        return ApiResponse.success(groupResponse(group), "Global spec group updated");
    }

    /**
     * Folds duplicate options of one group ("16GB", "16 GB", "16 gb") into the one to keep, in a single
     * transaction, and returns the group as it then stands.
     *
     * <p>Every reference to a merged option moves to the kept one:
     * <ul>
     *   <li>{@code product_spec_options.global_spec_option_id} — each product's copy of the option.
     *       Repointed copies also take the kept option's English value and unit into their denormalised
     *       {@code value}/{@code unit} columns, which the catalogue filters match on.</li>
     *   <li>When that leaves one product with two copies in the same spec group, the copies are folded
     *       into one, and the references to the dropped copy move with it:
     *       {@code product_variant_options} (unique per variant and option, so a variant already on the
     *       surviving copy just loses the duplicate link), {@code cart_item_spec_selections} (likewise per
     *       cart item), {@code product_media.color_option_id}; its
     *       {@code product_spec_option_translations} are deleted with it.</li>
     *   <li>Pending supplier edit requests ({@code supplier_product_change_requests.payload}, JSON that
     *       can name a {@code globalOptionId}), so approving one later does not fail on a deleted option.</li>
     * </ul>
     * Then the merged options' translations and the options themselves are deleted.
     *
     * @throws IllegalArgumentException (400) for an unknown group, a missing keepOptionId, an empty
     *                                  mergeOptionIds, a duplicate id, keepOptionId listed among the merged
     *                                  ones, or any id that is not an option of this group
     */
    @Transactional
    public ResponseEntity<ApiResponse<GlobalSpecGroupResponse>> mergeOptions(
            UUID groupId, MergeSpecOptionsRequest request) {
        GlobalSpecGroup group = groupRepository.findById(groupId)
                .orElseThrow(() -> new IllegalArgumentException("Global spec group not found: " + groupId));
        if (request == null || request.getKeepOptionId() == null) {
            throw new IllegalArgumentException("keepOptionId is required");
        }
        UUID keepId = request.getKeepOptionId();
        List<UUID> mergeIdList = request.getMergeOptionIds();
        if (mergeIdList == null || mergeIdList.isEmpty()) {
            throw new IllegalArgumentException("mergeOptionIds must not be empty");
        }
        // Not List.contains(null): an immutable list throws on a null probe.
        if (mergeIdList.stream().anyMatch(java.util.Objects::isNull)) {
            throw new IllegalArgumentException("mergeOptionIds must not contain null");
        }
        if (mergeIdList.contains(keepId)) {
            throw new IllegalArgumentException("mergeOptionIds must not contain keepOptionId");
        }
        Set<UUID> mergeIds = new LinkedHashSet<>(mergeIdList);
        if (mergeIds.size() != mergeIdList.size()) {
            throw new IllegalArgumentException("mergeOptionIds must not contain duplicates");
        }

        Map<UUID, GlobalSpecOption> groupOptions = new HashMap<>();
        for (GlobalSpecOption o : optionRepository.findByGroupId(groupId)) {
            groupOptions.put(o.getId(), o);
        }
        List<UUID> allIds = new ArrayList<>();
        allIds.add(keepId);
        allIds.addAll(mergeIds);
        for (UUID id : allIds) {
            if (!groupOptions.containsKey(id)) {
                throw new IllegalArgumentException("Option " + id + " does not belong to group " + groupId);
            }
        }

        GlobalSpecOption keep = groupOptions.get(keepId);
        // The same fallback saveSpecs uses when it first copies an option onto a product.
        String keepValueEn = optionTranslationRepository.findByOption_IdAndLanguage(keepId, Language.EN)
                .map(GlobalSpecOptionTranslation::getValue)
                .orElse(keepId.toString());

        repointProductOptions(keep, keepValueEn, mergeIds);
        repointPendingSupplierEdits(keepId, mergeIds);

        List<GlobalSpecOption> merged = new ArrayList<>();
        for (UUID id : mergeIds) {
            optionTranslationRepository.deleteAll(optionTranslationRepository.findAllByOption_Id(id));
            merged.add(groupOptions.get(id));
        }
        optionRepository.deleteAll(merged);
        // Push every statement now: a constraint problem surfaces here, inside the transaction, and the
        // group read below sees the options as they now are.
        optionRepository.flush();

        return ApiResponse.success(groupResponse(group),
                "Merged " + mergeIds.size() + " option(s) into " + keepId);
    }

    /**
     * Moves the product-level copies of the merged options onto the kept option, folding any copies that
     * end up duplicated inside one product's spec group.
     */
    private void repointProductOptions(GlobalSpecOption keep, String keepValueEn, Set<UUID> mergeIds) {
        UUID keepId = keep.getId();
        Set<UUID> globalIds = new LinkedHashSet<>();
        globalIds.add(keepId);
        globalIds.addAll(mergeIds);
        List<ProductSpecOption> copies = productSpecOptionRepository.findByGlobalSpecOption_IdInOrderByIdAsc(globalIds);
        if (copies.isEmpty()) {
            return;
        }

        // A product spec group is one product's copy of this spec. Inside it, the kept option and the
        // merged ones become a single product option.
        Map<UUID, List<ProductSpecOption>> byProductGroup = new LinkedHashMap<>();
        for (ProductSpecOption copy : copies) {
            byProductGroup.computeIfAbsent(copy.getGroup().getId(), k -> new ArrayList<>()).add(copy);
        }

        // Which copy survives inside one product: the one already on the kept option, else the one on the
        // merged option listed first in the request; the id settles a tie, so the choice never depends
        // on the order rows happen to come back in.
        List<UUID> preference = new ArrayList<>(globalIds);
        java.util.Comparator<ProductSpecOption> survivorFirst = java.util.Comparator
                .comparingInt((ProductSpecOption c) -> preference.indexOf(c.getGlobalSpecOption().getId()))
                .thenComparing(c -> c.getId().toString());

        Map<UUID, ProductSpecOption> survivorOf = new LinkedHashMap<>();   // dropped copy id -> survivor
        List<ProductSpecOption> dropped = new ArrayList<>();
        for (List<ProductSpecOption> bucket : byProductGroup.values()) {
            ProductSpecOption survivor = bucket.stream().min(survivorFirst).orElseThrow();
            for (ProductSpecOption copy : bucket) {
                if (copy != survivor) {
                    survivorOf.put(copy.getId(), survivor);
                    dropped.add(copy);
                }
            }
            if (!keepId.equals(survivor.getGlobalSpecOption().getId())) {
                survivor.setGlobalSpecOption(keep);
                survivor.setValue(keepValueEn);
                survivor.setUnit(keep.getUnit());
                productSpecOptionRepository.save(survivor);
            }
        }
        if (!dropped.isEmpty()) {
            foldIntoSurvivors(survivorOf, dropped);
        }
    }

    /** Moves everything that points at a dropped product option to its survivor, then deletes it. */
    private void foldIntoSurvivors(Map<UUID, ProductSpecOption> survivorOf, List<ProductSpecOption> dropped) {
        Set<UUID> involved = new HashSet<>(survivorOf.keySet());
        survivorOf.values().forEach(s -> involved.add(s.getId()));

        // product_variant_options is unique on (variant_id, option_id).
        Set<String> variantLinks = new HashSet<>();
        List<ProductVariantOption> links = variantOptionRepository.findByOption_IdIn(involved);
        for (ProductVariantOption link : links) {
            if (!survivorOf.containsKey(link.getOption().getId())) {
                variantLinks.add(link.getVariant().getId() + "|" + link.getOption().getId());
            }
        }
        List<ProductVariantOption> movedLinks = new ArrayList<>();
        List<ProductVariantOption> duplicateLinks = new ArrayList<>();
        for (ProductVariantOption link : links) {
            ProductSpecOption target = survivorOf.get(link.getOption().getId());
            if (target == null) continue;
            if (variantLinks.add(link.getVariant().getId() + "|" + target.getId())) {
                link.setOption(target);
                movedLinks.add(link);
            } else {
                duplicateLinks.add(link);
            }
        }
        variantOptionRepository.saveAll(movedLinks);
        variantOptionRepository.deleteAll(duplicateLinks);

        // cart_item_spec_selections has no unique key, but one cart line picking the same option twice
        // is the same duplicate.
        Set<String> cartPicks = new HashSet<>();
        List<CartItemSpecSelection> selections = cartSelectionRepository.findBySpecOption_IdIn(involved);
        for (CartItemSpecSelection sel : selections) {
            if (!survivorOf.containsKey(sel.getSpecOption().getId())) {
                cartPicks.add(sel.getCartItem().getId() + "|" + sel.getSpecOption().getId());
            }
        }
        List<CartItemSpecSelection> movedPicks = new ArrayList<>();
        List<CartItemSpecSelection> duplicatePicks = new ArrayList<>();
        for (CartItemSpecSelection sel : selections) {
            ProductSpecOption target = survivorOf.get(sel.getSpecOption().getId());
            if (target == null) continue;
            if (cartPicks.add(sel.getCartItem().getId() + "|" + target.getId())) {
                sel.setSpecOption(target);
                movedPicks.add(sel);
            } else {
                duplicatePicks.add(sel);
            }
        }
        cartSelectionRepository.saveAll(movedPicks);
        cartSelectionRepository.deleteAll(duplicatePicks);

        // Colour media. Colour options are never linked to the spec library, so this should find
        // nothing — but a dropped option with media still attached would fail the delete below.
        List<ProductMedia> media = mediaRepository.findByColorOption_IdIn(survivorOf.keySet());
        for (ProductMedia m : media) {
            m.setColorOption(survivorOf.get(m.getColorOption().getId()));
        }
        mediaRepository.saveAll(media);

        productSpecOptionTranslationRepository.deleteAll(
                productSpecOptionTranslationRepository.findAllByOption_IdIn(survivorOf.keySet()));
        productSpecOptionRepository.deleteAll(dropped);
    }

    /**
     * Rewrites merged option ids to the kept id inside pending supplier edit requests. Their payload is
     * an UpdateProductRequest as JSON, whose specs can name a {@code globalOptionId}; left alone, the
     * edit would fail with "Global spec option not found" the day it is approved.
     */
    private void repointPendingSupplierEdits(UUID keepId, Set<UUID> mergeIds) {
        List<Pattern> patterns = mergeIds.stream()
                .map(id -> Pattern.compile(Pattern.quote(id.toString()), Pattern.CASE_INSENSITIVE))
                .toList();
        String replacement = Matcher.quoteReplacement(keepId.toString());
        for (SupplierProductChangeRequest req
                : changeRequestRepository.findByStatusAndPayloadIsNotNull(SupplierProductChangeRequest.Status.PENDING)) {
            String payload = req.getPayload();
            String updated = payload;
            for (Pattern p : patterns) {
                updated = p.matcher(updated).replaceAll(replacement);
            }
            if (!updated.equals(payload)) {
                req.setPayload(updated);
                changeRequestRepository.save(req);
            }
        }
    }

    /** A group with its translations and options, in the shape every endpoint here returns. */
    private GlobalSpecGroupResponse groupResponse(GlobalSpecGroup group) {
        UUID groupId = group.getId();
        List<GlobalSpecGroupTranslation> groupTr = groupTranslationRepository.findAllByGroup_Id(groupId);
        List<GlobalSpecGroupResponse.OptionDto> opts = optionRepository
                .findByGroupIdOrderByDisplayOrderAscCreatedAtAsc(groupId).stream()
                .map(o -> toOptionDto(o, optionTranslationRepository.findAllByOption_Id(o.getId())))
                .toList();
        return toGroupResponse(group, groupTr, opts);
    }

    /** Delete a whole group (its options + translations). Products keep their copied specs. */
    @Transactional
    public ResponseEntity<ApiResponse<Void>> deleteGroup(UUID groupId) {
        GlobalSpecGroup group = groupRepository.findById(groupId)
                .orElseThrow(() -> new IllegalArgumentException("Global spec group not found: " + groupId));

        // Null product references first so the FK constraints don't block the delete.
        productSpecOptionRepository.detachByGlobalGroup(groupId);
        productSpecGroupRepository.detachByGlobalGroup(groupId);

        List<GlobalSpecOption> options = optionRepository
                .findByGroupIdOrderByDisplayOrderAscCreatedAtAsc(groupId);
        for (GlobalSpecOption o : options) {
            optionTranslationRepository.deleteAll(
                    optionTranslationRepository.findAllByOption_Id(o.getId()));
        }
        optionRepository.deleteAll(options);
        groupTranslationRepository.deleteAll(groupTranslationRepository.findAllByGroup_Id(groupId));
        groupRepository.delete(group);
        return ApiResponse.success(null, "Global spec group deleted");
    }

    /** Edit an existing option's unit + value translations. */
    @Transactional
    public ResponseEntity<ApiResponse<GlobalSpecGroupResponse.OptionDto>> updateOption(
            UUID optionId, CreateGlobalSpecGroupRequest.OptionRequest request) {
        GlobalSpecOption option = optionRepository.findById(optionId)
                .orElseThrow(() -> new IllegalArgumentException("Global spec option not found: " + optionId));
        option.setUnit(request.getUnit());
        if (request.getDisplayOrder() != null) {
            option.setDisplayOrder(request.getDisplayOrder());
        }
        optionRepository.save(option);
        upsertOptionTranslation(option, Language.AZ, request.getValueAz());
        upsertOptionTranslation(option, Language.EN, request.getValueEn());
        upsertOptionTranslation(option, Language.AR, request.getValueAr());

        List<GlobalSpecOptionTranslation> tr = optionTranslationRepository.findAllByOption_Id(optionId);
        return ApiResponse.success(toOptionDto(option, tr), "Option updated successfully");
    }

    // ─── Helpers ─────────────────────────────────────────────────────────────

    private void upsertGroupTranslation(GlobalSpecGroup group, String language, String name) {
        GlobalSpecGroupTranslation t = groupTranslationRepository
                .findByGroup_IdAndLanguageIgnoreCase(group.getId(), language)
                .orElseGet(() -> new GlobalSpecGroupTranslation(group, language, name));
        t.setName(name);
        groupTranslationRepository.save(t);
    }

    private void upsertOptionTranslation(GlobalSpecOption option, Language language, String value) {
        GlobalSpecOptionTranslation t = optionTranslationRepository
                .findByOption_IdAndLanguage(option.getId(), language)
                .orElseGet(() -> new GlobalSpecOptionTranslation(option, language, value));
        t.setValue(value);
        optionTranslationRepository.save(t);
    }

    private GlobalSpecGroupResponse.OptionDto saveOption(
            GlobalSpecGroup group, CreateGlobalSpecGroupRequest.OptionRequest req, int displayOrder) {
        GlobalSpecOption option = optionRepository.save(
                new GlobalSpecOption(group, req.getUnit(), displayOrder));
        List<GlobalSpecOptionTranslation> translations = optionTranslationRepository.saveAll(List.of(
                new GlobalSpecOptionTranslation(option, Language.AZ, req.getValueAz()),
                new GlobalSpecOptionTranslation(option, Language.EN, req.getValueEn()),
                new GlobalSpecOptionTranslation(option, Language.AR, req.getValueAr())));
        return toOptionDto(option, translations);
    }

    private GlobalSpecGroupResponse toGroupResponse(
            GlobalSpecGroup group,
            List<GlobalSpecGroupTranslation> translations,
            List<GlobalSpecGroupResponse.OptionDto> options) {
        List<GlobalSpecGroupResponse.TranslationDto> trDtos = translations.stream()
                .map(t -> new GlobalSpecGroupResponse.TranslationDto(t.getLanguage(), t.getName()))
                .toList();
        return new GlobalSpecGroupResponse(group.getId(), group.getCode(), trDtos, options);
    }

    private GlobalSpecGroupResponse.OptionDto toOptionDto(
            GlobalSpecOption option, List<GlobalSpecOptionTranslation> translations) {
        List<GlobalSpecGroupResponse.OptionTranslationDto> trDtos = translations.stream()
                .map(t -> new GlobalSpecGroupResponse.OptionTranslationDto(t.getLanguage().name(), t.getValue()))
                .toList();
        return new GlobalSpecGroupResponse.OptionDto(
                option.getId(), option.getUnit(), option.getDisplayOrder(), trDtos);
    }
}
