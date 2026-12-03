package com.buyology.ecommerce.product.service;

import com.buyology.ecommerce.cart.domain.CartItem;
import com.buyology.ecommerce.cart.domain.CartItemSpecSelection;
import com.buyology.ecommerce.cart.repository.CartItemSpecSelectionRepository;
import com.buyology.ecommerce.common.enums.Language;
import com.buyology.ecommerce.common.enums.SpecUnit;
import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.product.domain.GlobalSpecGroup;
import com.buyology.ecommerce.product.domain.GlobalSpecGroupTranslation;
import com.buyology.ecommerce.product.domain.GlobalSpecOption;
import com.buyology.ecommerce.product.domain.GlobalSpecOptionTranslation;
import com.buyology.ecommerce.product.domain.ProductSpecGroup;
import com.buyology.ecommerce.product.domain.ProductSpecOption;
import com.buyology.ecommerce.product.domain.ProductSpecOptionTranslation;
import com.buyology.ecommerce.product.domain.ProductVariant;
import com.buyology.ecommerce.product.domain.ProductVariantOption;
import com.buyology.ecommerce.product.dto.GlobalSpecGroupResponse;
import com.buyology.ecommerce.product.dto.MergeSpecOptionsRequest;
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
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Merging duplicate spec-library options ("16GB" / "16 GB"): every reference moves to the kept option,
 * references that would then be duplicated are dropped, and only then are the merged options deleted.
 */
class GlobalSpecOptionMergeTest {

    private final GlobalSpecGroupRepository groups = mock(GlobalSpecGroupRepository.class);
    private final GlobalSpecGroupTranslationRepository groupTranslations = mock(GlobalSpecGroupTranslationRepository.class);
    private final GlobalSpecOptionRepository options = mock(GlobalSpecOptionRepository.class);
    private final GlobalSpecOptionTranslationRepository optionTranslations = mock(GlobalSpecOptionTranslationRepository.class);
    private final ProductSpecGroupRepository productGroups = mock(ProductSpecGroupRepository.class);
    private final ProductSpecOptionRepository productOptions = mock(ProductSpecOptionRepository.class);
    private final ProductSpecOptionTranslationRepository productOptionTranslations =
            mock(ProductSpecOptionTranslationRepository.class);
    private final ProductVariantOptionRepository variantLinks = mock(ProductVariantOptionRepository.class);
    private final ProductMediaRepository media = mock(ProductMediaRepository.class);
    private final CartItemSpecSelectionRepository cartPicks = mock(CartItemSpecSelectionRepository.class);
    private final SupplierProductChangeRequestRepository changeRequests = mock(SupplierProductChangeRequestRepository.class);

    private final GlobalSpecService service = new GlobalSpecService(groups, groupTranslations, options,
            optionTranslations, productGroups, productOptions, productOptionTranslations, variantLinks, media,
            cartPicks, changeRequests);

    private final GlobalSpecGroup ram = new GlobalSpecGroup("ram");
    private final GlobalSpecOption keep = option(SpecUnit.GB, 0);
    private final GlobalSpecOption m1 = option(null, 1);
    private final GlobalSpecOption m2 = option(SpecUnit.GB, 2);
    private final GlobalSpecOption other = option(SpecUnit.GB, 3);
    private final GlobalSpecOptionTranslation m1En = new GlobalSpecOptionTranslation(m1, Language.EN, "16GB");
    private final GlobalSpecOptionTranslation m2En = new GlobalSpecOptionTranslation(m2, Language.EN, "16 gb");

    GlobalSpecOptionMergeTest() {
        ram.setId(UUID.randomUUID());
        when(groups.findById(ram.getId())).thenReturn(Optional.of(ram));
        when(options.findByGroupId(ram.getId())).thenReturn(List.of(keep, m1, m2, other));
        when(optionTranslations.findByOption_IdAndLanguage(keep.getId(), Language.EN))
                .thenReturn(Optional.of(new GlobalSpecOptionTranslation(keep, Language.EN, "16 GB")));
        when(optionTranslations.findAllByOption_Id(keep.getId()))
                .thenReturn(List.of(new GlobalSpecOptionTranslation(keep, Language.EN, "16 GB")));
        when(optionTranslations.findAllByOption_Id(m1.getId())).thenReturn(List.of(m1En));
        when(optionTranslations.findAllByOption_Id(m2.getId())).thenReturn(List.of(m2En));
        when(optionTranslations.findAllByOption_Id(other.getId())).thenReturn(List.of());
        when(groupTranslations.findAllByGroup_Id(ram.getId()))
                .thenReturn(List.of(new GlobalSpecGroupTranslation(ram, "EN", "RAM")));
        // After the merge the group holds the kept option and the untouched one.
        when(options.findByGroupIdOrderByDisplayOrderAscCreatedAtAsc(ram.getId())).thenReturn(List.of(keep, other));
        when(productOptions.findByGlobalSpecOption_IdInOrderByIdAsc(anyCollection())).thenReturn(List.of());
        when(variantLinks.findByOption_IdIn(anyCollection())).thenReturn(List.of());
        when(cartPicks.findBySpecOption_IdIn(anyCollection())).thenReturn(List.of());
        when(media.findByColorOption_IdIn(anyCollection())).thenReturn(List.of());
        when(productOptionTranslations.findAllByOption_IdIn(anyCollection())).thenReturn(List.of());
        when(changeRequests.findByStatusAndPayloadIsNotNull(SupplierProductChangeRequest.Status.PENDING))
                .thenReturn(List.of());
    }

    private GlobalSpecOption option(SpecUnit unit, int order) {
        GlobalSpecOption o = new GlobalSpecOption(ram, unit, order);
        o.setId(UUID.randomUUID());
        return o;
    }

    private static ProductSpecGroup productGroup() {
        ProductSpecGroup g = new ProductSpecGroup(null, null, "ram");
        g.setId(UUID.randomUUID());
        return g;
    }

    private static ProductSpecOption copy(ProductSpecGroup group, GlobalSpecOption global, String value) {
        ProductSpecOption o = new ProductSpecOption(group, global, value, global.getUnit());
        o.setId(UUID.randomUUID());
        return o;
    }

    private static ProductVariant variant() {
        ProductVariant v = new ProductVariant();
        v.setId(UUID.randomUUID());
        return v;
    }

    private static CartItem cartItem() {
        CartItem c = new CartItem();
        c.setId(UUID.randomUUID());
        return c;
    }

    private ResponseEntity<ApiResponse<GlobalSpecGroupResponse>> merge(UUID keepId, UUID... mergeIds) {
        return service.mergeOptions(ram.getId(),
                new MergeSpecOptionsRequest(keepId, mergeIds == null ? null : Arrays.asList(mergeIds)));
    }

    // ── Validation ───────────────────────────────────────────────────────────

    private void assertRefused(Runnable call, String messagePart) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, call::run);
        assertTrue(e.getMessage().contains(messagePart), e.getMessage());
        verify(options, never()).deleteAll(any());
        verify(productOptions, never()).deleteAll(any());
    }

    @Test
    void anUnknownGroupIsRefused() {
        UUID unknown = UUID.randomUUID();
        when(groups.findById(unknown)).thenReturn(Optional.empty());
        assertRefused(() -> service.mergeOptions(unknown,
                new MergeSpecOptionsRequest(keep.getId(), List.of(m1.getId()))), "not found");
    }

    @Test
    void theKeptOptionIsRequired() {
        assertRefused(() -> merge(null, m1.getId()), "keepOptionId");
        assertRefused(() -> service.mergeOptions(ram.getId(), null), "keepOptionId");
    }

    @Test
    void somethingHasToBeMerged() {
        assertRefused(() -> merge(keep.getId()), "must not be empty");
        assertRefused(() -> service.mergeOptions(ram.getId(), new MergeSpecOptionsRequest(keep.getId(), null)),
                "must not be empty");
    }

    @Test
    void theKeptOptionCannotAlsoBeMerged() {
        assertRefused(() -> merge(keep.getId(), m1.getId(), keep.getId()), "must not contain keepOptionId");
    }

    @Test
    void anOptionCannotBeListedTwice() {
        assertRefused(() -> merge(keep.getId(), m1.getId(), m1.getId()), "duplicates");
    }

    @Test
    void aNullIdIsRefused() {
        assertRefused(() -> merge(keep.getId(), m1.getId(), null), "null");
    }

    @Test
    void everyOptionMustBelongToTheGroup() {
        UUID foreign = UUID.randomUUID();
        assertRefused(() -> merge(keep.getId(), foreign), "does not belong to group");
        assertRefused(() -> merge(foreign, m1.getId()), "does not belong to group");
    }

    // ── The merge ────────────────────────────────────────────────────────────

    @Test
    void withNothingReferencingThemTheMergedOptionsAreSimplyDeleted() {
        GlobalSpecGroupResponse group = merge(keep.getId(), m1.getId(), m2.getId()).getBody().getData();

        verify(optionTranslations).deleteAll(List.of(m1En));
        verify(optionTranslations).deleteAll(List.of(m2En));
        verify(options).deleteAll(List.of(m1, m2));
        verify(options).flush();
        verify(options, never()).delete(keep);

        assertEquals(ram.getId(), group.getId());
        assertEquals("ram", group.getCode());
        assertEquals("RAM", group.getTranslations().get(0).getName());
        assertEquals(List.of(keep.getId(), other.getId()),
                group.getOptions().stream().map(GlobalSpecGroupResponse.OptionDto::getId).toList());
    }

    @Test
    void productCopiesMoveToTheKeptOptionAndDuplicatesInsideAProductAreFolded() {
        ProductSpecGroup p1 = productGroup();   // already has the kept option AND a merged one
        ProductSpecGroup p2 = productGroup();   // two merged options, no kept one
        ProductSpecGroup p3 = productGroup();   // a single merged option
        ProductSpecOption a = copy(p1, keep, "16 GB");
        ProductSpecOption b = copy(p1, m1, "16GB");
        ProductSpecOption c = copy(p2, m1, "16GB");
        ProductSpecOption d = copy(p2, m2, "16 gb");
        ProductSpecOption e = copy(p3, m2, "16 gb");
        when(productOptions.findByGlobalSpecOption_IdInOrderByIdAsc(
                Set.of(keep.getId(), m1.getId(), m2.getId()))).thenReturn(List.of(a, b, c, d, e));

        // Variant links: (variant, option) is unique.
        ProductVariant v1 = variant();
        ProductVariant v2 = variant();
        ProductVariant v3 = variant();
        ProductVariantOption v1a = new ProductVariantOption(v1, a);
        ProductVariantOption v1b = new ProductVariantOption(v1, b);   // v1 already on a: dropped
        ProductVariantOption v2b = new ProductVariantOption(v2, b);   // moves to a
        ProductVariantOption v3c = new ProductVariantOption(v3, c);
        ProductVariantOption v3d = new ProductVariantOption(v3, d);   // v3 already on c: dropped
        when(variantLinks.findByOption_IdIn(Set.of(a.getId(), b.getId(), c.getId(), d.getId())))
                .thenReturn(List.of(v1a, v1b, v2b, v3c, v3d));

        CartItem line1 = cartItem();
        CartItem line2 = cartItem();
        CartItemSpecSelection pick1 = new CartItemSpecSelection(line1, b);   // moves to a
        CartItemSpecSelection pick2 = new CartItemSpecSelection(line2, c);
        CartItemSpecSelection pick3 = new CartItemSpecSelection(line2, d);   // line2 already picked c: dropped
        when(cartPicks.findBySpecOption_IdIn(Set.of(a.getId(), b.getId(), c.getId(), d.getId())))
                .thenReturn(List.of(pick1, pick2, pick3));

        ProductSpecOptionTranslation bTranslation = new ProductSpecOptionTranslation(b, Language.AZ, "16GB");
        when(productOptionTranslations.findAllByOption_IdIn(Set.of(b.getId(), d.getId())))
                .thenReturn(List.of(bTranslation));

        merge(keep.getId(), m1.getId(), m2.getId());

        // Survivors: a (already on keep, untouched), c (first of p2) and e, both repointed and relabelled.
        assertSame(keep, a.getGlobalSpecOption());
        assertEquals("16 GB", a.getValue());
        verify(productOptions, never()).save(a);
        for (ProductSpecOption survivor : List.of(c, e)) {
            assertSame(keep, survivor.getGlobalSpecOption());
            assertEquals("16 GB", survivor.getValue(), "the filters match on the copied English value");
            assertEquals(SpecUnit.GB, survivor.getUnit());
            verify(productOptions).save(survivor);
        }

        // Variant links follow their option; the ones that would duplicate are dropped.
        assertSame(a, v2b.getOption());
        verify(variantLinks).saveAll(List.of(v2b));
        verify(variantLinks).deleteAll(List.of(v1b, v3d));

        // Cart picks likewise.
        assertSame(a, pick1.getSpecOption());
        verify(cartPicks).saveAll(List.of(pick1));
        verify(cartPicks).deleteAll(List.of(pick3));

        // The folded copies go, with their translations; then the merged library options.
        verify(productOptionTranslations).deleteAll(List.of(bTranslation));
        verify(productOptions).deleteAll(List.of(b, d));
        verify(options).deleteAll(List.of(m1, m2));
    }

    @Test
    void aMergeWithNothingToFoldDeletesNoProductOption() {
        ProductSpecOption only = copy(productGroup(), m1, "16GB");
        when(productOptions.findByGlobalSpecOption_IdInOrderByIdAsc(anyCollection())).thenReturn(List.of(only));

        merge(keep.getId(), m1.getId());

        assertSame(keep, only.getGlobalSpecOption());
        assertEquals("16 GB", only.getValue());
        verify(productOptions, never()).deleteAll(any());
        verify(variantLinks, never()).findByOption_IdIn(anyCollection());
    }

    @Test
    void pendingSupplierEditsAreRepointedSoTheyStillApply() {
        SupplierProductChangeRequest naming = new SupplierProductChangeRequest();
        String payload = "{\"specs\":[{\"options\":[{\"globalOptionId\":\"" + m1.getId() + "\"},"
                + "{\"globalOptionId\":\"" + m2.getId().toString().toUpperCase() + "\"},"
                + "{\"globalOptionId\":\"" + other.getId() + "\"}]}]}";
        naming.setPayload(payload);
        SupplierProductChangeRequest unrelated = new SupplierProductChangeRequest();
        unrelated.setPayload("{\"titleEn\":\"x\"}");
        when(changeRequests.findByStatusAndPayloadIsNotNull(SupplierProductChangeRequest.Status.PENDING))
                .thenReturn(new ArrayList<>(List.of(naming, unrelated)));

        merge(keep.getId(), m1.getId(), m2.getId());

        String expected = "{\"specs\":[{\"options\":[{\"globalOptionId\":\"" + keep.getId() + "\"},"
                + "{\"globalOptionId\":\"" + keep.getId() + "\"},"
                + "{\"globalOptionId\":\"" + other.getId() + "\"}]}]}";
        assertEquals(expected, naming.getPayload());
        verify(changeRequests).save(naming);
        verify(changeRequests, never()).save(unrelated);
    }
}
