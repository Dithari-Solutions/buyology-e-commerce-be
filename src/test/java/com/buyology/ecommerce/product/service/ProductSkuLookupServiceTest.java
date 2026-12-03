package com.buyology.ecommerce.product.service;

import com.buyology.ecommerce.infrastructure.external.ContaboObjectService;
import com.buyology.ecommerce.product.domain.Product;
import com.buyology.ecommerce.product.domain.ProductMedia;
import com.buyology.ecommerce.product.domain.ProductSpecOption;
import com.buyology.ecommerce.product.domain.ProductVariant;
import com.buyology.ecommerce.product.dto.SkuLookupResult;
import com.buyology.ecommerce.product.repository.ProductMediaRepository;
import com.buyology.ecommerce.product.repository.ProductRepository;
import com.buyology.ecommerce.product.repository.ProductTranslationRepository;
import com.buyology.ecommerce.product.repository.ProductVariantRepository;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The admin form's live "this item code is already used" check. */
class ProductSkuLookupServiceTest {

    private final ProductRepository products = mock(ProductRepository.class);
    private final ProductVariantRepository variants = mock(ProductVariantRepository.class);
    private final ProductTranslationRepository translations = mock(ProductTranslationRepository.class);
    private final ProductMediaRepository media = mock(ProductMediaRepository.class);
    private final ContaboObjectService contabo = mock(ContaboObjectService.class);
    private final ProductSkuLookupService service =
            new ProductSkuLookupService(products, variants, translations, media, contabo);

    ProductSkuLookupServiceTest() {
        when(contabo.getPresignedUrl(anyString())).thenAnswer(inv -> "signed:" + inv.getArgument(0));
        when(products.findAllBySkuIgnoreCase(anyString())).thenReturn(List.of());
        when(variants.findAllBySkuIgnoreCaseWithProduct(anyString())).thenReturn(List.of());
        when(translations.findTitleRowsByProductIds(anyList())).thenReturn(List.of());
        when(media.findByProductIdIn(anyList())).thenReturn(List.of());
    }

    private static Product product(String sku, String status) {
        Product p = new Product();
        p.setId(UUID.randomUUID());
        p.setSku(sku);
        p.setStatus(status);
        return p;
    }

    private static ProductVariant variant(Product product, String sku) {
        ProductVariant v = new ProductVariant(product, sku);
        v.setId(UUID.randomUUID());
        return v;
    }

    private static ProductMedia media(Product p, ProductMedia.MediaType type, String url, boolean primary,
                                      int order, ProductSpecOption colour) {
        return new ProductMedia(p, colour, type, url, null, primary, order);
    }

    @Test
    void aBlankSkuFindsNothingAndQueriesNothing() {
        assertTrue(service.lookup(null, "EN", null).isEmpty());
        assertTrue(service.lookup("   ", "EN", null).isEmpty());
        verifyNoInteractions(products, variants);
    }

    @Test
    void theSkuIsTrimmedBeforeItIsLookedUp() {
        service.lookup("  MBP-14  ", "EN", null);

        verify(products).findAllBySkuIgnoreCase("MBP-14");
        verify(variants).findAllBySkuIgnoreCaseWithProduct("MBP-14");
    }

    @Test
    void aTrashedProductIsReportedWithItsStatusTitleAndImage() {
        Product trashed = product("MBP-14", "DELETED");
        when(products.findAllBySkuIgnoreCase("mbp-14")).thenReturn(List.of(trashed));
        when(translations.findTitleRowsByProductIds(anyList())).thenReturn(List.of(
                new Object[]{trashed.getId(), "AZ", "MacBook AZ"},
                new Object[]{trashed.getId(), "EN", "MacBook Pro 14"}));
        when(media.findByProductIdIn(anyList())).thenReturn(List.of(
                media(trashed, ProductMedia.MediaType.VIDEO, "products/x/video.mp4", true, 0, null),
                media(trashed, ProductMedia.MediaType.IMAGE, "products/x/second.jpg", false, 1, null),
                media(trashed, ProductMedia.MediaType.IMAGE, "products/x/primary.jpg", true, 2, null)));

        List<SkuLookupResult> results = service.lookup("mbp-14", "en", null);

        assertEquals(1, results.size());
        SkuLookupResult r = results.get(0);
        assertEquals(trashed.getId(), r.productId());
        assertEquals("MBP-14", r.productSku());
        assertNull(r.variantId());
        assertNull(r.variantSku());
        assertEquals("MacBook Pro 14", r.title());
        assertEquals("DELETED", r.status(), "so the dashboard can say the code is held by a product in Trash");
        assertEquals("signed:products/x/primary.jpg", r.thumbnailUrl(), "the primary image, never the video");
    }

    @Test
    void aVariantMatchNamesTheVariantAndItsProduct() {
        Product parent = product("IPH-15", "ACTIVE");
        ProductVariant v = variant(parent, "IPH-15-256");
        when(variants.findAllBySkuIgnoreCaseWithProduct("iph-15-256")).thenReturn(List.of(v));

        List<SkuLookupResult> results = service.lookup("iph-15-256", "EN", null);

        assertEquals(1, results.size());
        SkuLookupResult r = results.get(0);
        assertEquals(parent.getId(), r.productId());
        assertEquals("IPH-15", r.productSku());
        assertEquals(v.getId(), r.variantId());
        assertEquals("IPH-15-256", r.variantSku());
        assertEquals("ACTIVE", r.status());
        assertNull(r.title(), "no title in that language");
        assertNull(r.thumbnailUrl(), "no media");
    }

    @Test
    void theProductBeingEditedAndItsOwnVariantsAreNotReported() {
        Product editing = product("SKU-1", "ACTIVE");
        Product other = product("OTHER", "INACTIVE");
        when(products.findAllBySkuIgnoreCase("SKU-1")).thenReturn(List.of(editing));
        when(variants.findAllBySkuIgnoreCaseWithProduct("SKU-1"))
                .thenReturn(List.of(variant(editing, "SKU-1"), variant(other, "SKU-1")));

        List<SkuLookupResult> results = service.lookup("SKU-1", "EN", editing.getId());

        assertEquals(1, results.size());
        assertEquals(other.getId(), results.get(0).productId());
        assertEquals("INACTIVE", results.get(0).status());
    }

    @Test
    void productMatchesComeBeforeVariantMatches() {
        Product a = product("DUP", "ACTIVE");
        Product b = product("B", "ACTIVE");
        when(products.findAllBySkuIgnoreCase("DUP")).thenReturn(List.of(a));
        when(variants.findAllBySkuIgnoreCaseWithProduct("DUP")).thenReturn(List.of(variant(b, "dup")));

        List<SkuLookupResult> results = service.lookup("DUP", "EN", null);

        assertEquals(2, results.size());
        assertNull(results.get(0).variantId());
        assertNotNull(results.get(1).variantId());
    }

    @Test
    void aProductImageLeadsOverAColourImage() {
        Product p = product("X", "ACTIVE");
        ProductSpecOption colour = new ProductSpecOption();
        ProductMedia colourImage = media(p, ProductMedia.MediaType.IMAGE, "colour.jpg", true, 0, colour);
        ProductMedia productImage = media(p, ProductMedia.MediaType.IMAGE, "main.jpg", false, 5, null);

        assertSame(productImage, ProductSkuLookupService.firstImage(List.of(colourImage, productImage)));
        assertSame(colourImage, ProductSkuLookupService.firstImage(List.of(colourImage)),
                "a colour image is still better than nothing");
        assertNull(ProductSkuLookupService.firstImage(List.of(
                media(p, ProductMedia.MediaType.VIDEO, "v.mp4", true, 0, null))));
    }
}
