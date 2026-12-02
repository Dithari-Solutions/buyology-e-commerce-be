package com.buyology.ecommerce.infrastructure.external;

import com.anthropic.client.AnthropicClient;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.b2b.productrequest.domain.B2bProductRequest;
import com.buyology.ecommerce.b2b.productrequest.repository.B2bProductRequestRepository;
import com.buyology.ecommerce.b2b.productrequest.service.B2bProductRequestService;
import com.buyology.ecommerce.common.exception.FileValidationException;
import com.buyology.ecommerce.common.service.EmailService;
import com.buyology.ecommerce.common.utils.ImageFixtures;
import com.buyology.ecommerce.membership.domain.B2bMembership;
import com.buyology.ecommerce.membership.repository.B2bMembershipRepository;
import com.buyology.ecommerce.newsletter.domain.NewsArticle;
import com.buyology.ecommerce.newsletter.dto.CreateNewsArticleRequest;
import com.buyology.ecommerce.newsletter.repository.NewsArticleRepository;
import com.buyology.ecommerce.newsletter.service.NewsletterService;
import com.buyology.ecommerce.order.domain.Order;
import com.buyology.ecommerce.order.domain.enums.OrderStatus;
import com.buyology.ecommerce.order.repository.OrderRepository;
import com.buyology.ecommerce.order.service.OrderService;
import com.buyology.ecommerce.refund.domain.RefundRequest;
import com.buyology.ecommerce.refund.domain.RefundSetting;
import com.buyology.ecommerce.refund.repository.RefundRequestRepository;
import com.buyology.ecommerce.refund.service.RefundRequestService;
import com.buyology.ecommerce.refund.service.RefundSettingService;
import com.buyology.ecommerce.repair.domain.RepairRequest;
import com.buyology.ecommerce.repair.service.RepairAiEstimateService;
import com.buyology.ecommerce.repair.service.RepairService;
import com.buyology.ecommerce.sell.domain.SellRequest;
import com.buyology.ecommerce.sell.service.SellAiEstimateService;
import com.buyology.ecommerce.sell.service.SellService;
import com.buyology.ecommerce.support.domain.SupportTicket;
import com.buyology.ecommerce.support.service.SupportTicketService;
import com.buyology.ecommerce.user.domain.UserProfiles;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserProfilesRepository;
import com.buyology.ecommerce.user.repository.UserRepository;
import com.buyology.ecommerce.user.service.UserProfileService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.multipart.MultipartFile;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.buyology.ecommerce.common.utils.ImageFixtures.encoded;
import static com.buyology.ecommerce.common.utils.ImageFixtures.isoFile;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalAnswers.returnsFirstArg;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Every place a customer's file reaches storage, and what a customer's photo keys can be read back as.
 *
 * <p>The rule under test is that nothing the client said survives: the type comes from the bytes and
 * the name is generated. The other half is that iPhone photos keep working, because refund, repair,
 * sell and support all take HEIC today and the installed app cannot be changed to stop sending it.
 */
class CustomerUploadPathsTest {

    private static final byte[] HEIC = isoFile("heic", "mif1", "heic");
    private static final byte[] PAGE = "<!DOCTYPE html><html><body>Sign in</body></html>".getBytes();

    private final ContaboObjectService contabo = mock(ContaboObjectService.class);

    private static MockMultipartFile file(String name, String type, byte[] bytes) {
        return new MockMultipartFile("images", name, type, bytes);
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    /** The private uploadImages of a service, run on an instance with only its storage wired in. */
    @SuppressWarnings("unchecked")
    private <T> T serviceWithStorage(Class<T> type) {
        T service = mock(type, CALLS_REAL_METHODS);
        ReflectionTestUtils.setField(service, "contaboObjectService", contabo);
        return service;
    }

    private Object uploadingService(String name) {
        return switch (name) {
            case "sell" -> serviceWithStorage(SellService.class);
            case "repair" -> serviceWithStorage(RepairService.class);
            case "support" -> serviceWithStorage(SupportTicketService.class);
            default -> throw new IllegalArgumentException(name);
        };
    }

    private String storedKey(MultipartFile image, String contentType) {
        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(contabo).uploadFile(key.capture(), eq(image), eq(contentType));
        return key.getValue();
    }

    // ── Sell, repair and support ─────────────────────────────────────────────

    @ParameterizedTest
    @CsvSource({"sell, sell-requests/", "repair, repairs/", "support, support/"})
    void anIphonePhotoIsStoredAsHeicUnderAGeneratedName(String form, String prefix) {
        MockMultipartFile photo = file("IMG_0001.HEIC", "image/heic", HEIC);
        when(contabo.uploadFile(anyString(), any(), anyString())).thenAnswer(returnsFirstArg());

        String stored = ReflectionTestUtils.invokeMethod(uploadingService(form), "uploadImages", List.of(photo));

        assertThat(stored).startsWith(prefix).endsWith("/image.heic").doesNotContain("IMG_0001");
        assertThat(storedKey(photo, "image/heic")).isEqualTo(stored);
    }

    @ParameterizedTest
    @CsvSource({"sell", "repair", "support"})
    void aPageDressedAsAPhotoNeverReachesStorage(String form) {
        Object service = uploadingService(form);

        for (MultipartFile page : List.of(file("x.html", "text/html", PAGE), file("x.jpg", "image/jpeg", PAGE))) {
            assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "uploadImages", List.of(page)))
                    .isInstanceOf(FileValidationException.class);
        }
        verifyNoInteractions(contabo);
    }

    /** The FIX-35 file name: Spring decodes filename*= into a real line feed. */
    @ParameterizedTest
    @CsvSource({"sell", "repair", "support"})
    void aFileNameCannotSmuggleASecondKey(String form) {
        MockMultipartFile photo = file("a.jpg\ndocuments/b2b-licenses/9/license.pdf", "text/html", encoded("png", 8, 8));
        when(contabo.uploadFile(anyString(), any(), anyString())).thenAnswer(returnsFirstArg());

        String stored = ReflectionTestUtils.invokeMethod(uploadingService(form), "uploadImages", List.of(photo));

        assertThat(stored).doesNotContain("\n").doesNotContain("documents").endsWith("/image.png");
        storedKey(photo, "image/png");
    }

    @Test
    void sellReadsItsKeysOnlyFromItsOwnPrefix() {
        SellService service = serviceWithStorage(SellService.class);
        SellRequest request = new SellRequest();
        request.setImageKeys("sell-requests/1/a.jpg\ndocuments/b2b-licenses/9/license.pdf");

        ReflectionTestUtils.invokeMethod(service, "toResponse", request);

        verify(contabo).getPresignedUrlsUnder("sell-requests/", request.getImageKeys());
        verify(contabo, never()).getPresignedUrl(anyString());
    }

    @Test
    void repairReadsItsKeysOnlyFromItsOwnPrefix() {
        RepairService service = serviceWithStorage(RepairService.class);
        RepairRequest request = new RepairRequest();
        request.setImageKeys("repairs/1/a.jpg\ndocuments/b2b-licenses/9/license.pdf");

        ReflectionTestUtils.invokeMethod(service, "toResponse", request);

        verify(contabo).getPresignedUrlsUnder("repairs/", request.getImageKeys());
        verify(contabo, never()).getPresignedUrl(anyString());
    }

    @Test
    void supportReadsItsKeysOnlyFromItsOwnPrefix() {
        SupportTicketService service = serviceWithStorage(SupportTicketService.class);
        SupportTicket ticket = new SupportTicket();
        ticket.setImageKeys("support/1/a.jpg\ndocuments/b2b-licenses/9/license.pdf");

        ReflectionTestUtils.invokeMethod(service, "toResponse", ticket, false);

        verify(contabo).getPresignedUrlsUnder("support/", ticket.getImageKeys());
        verify(contabo, never()).getPresignedUrl(anyString());
    }

    /**
     * The AI estimates read the same column, and a line they follow becomes model input. The call
     * past the photo loop is not what is under test, so it is left to fail on the mock client.
     */
    @Test
    void theAiEstimatesNeverFetchASmuggledKey() {
        SellAiEstimateService sell = serviceWithStorage(SellAiEstimateService.class);
        ReflectionTestUtils.setField(sell, "client", mock(AnthropicClient.class));
        SellRequest sellRequest = new SellRequest();
        sellRequest.setImageKeys("sell-requests/1/a.jpg\ndocuments/b2b-licenses/9/license.pdf");
        RepairAiEstimateService repair = serviceWithStorage(RepairAiEstimateService.class);
        ReflectionTestUtils.setField(repair, "client", mock(AnthropicClient.class));
        RepairRequest repairRequest = new RepairRequest();
        repairRequest.setImageKeys("repairs/1/a.jpg\ndocuments/b2b-licenses/9/license.pdf");

        for (Runnable call : List.<Runnable>of(
                () -> ReflectionTestUtils.invokeMethod(sell, "callClaude", sellRequest),
                () -> ReflectionTestUtils.invokeMethod(repair, "callClaude", repairRequest))) {
            try {
                call.run();
            } catch (RuntimeException expectedPastThePhotos) {
                // See the method comment.
            }
        }

        verify(contabo).downloadBytes("sell-requests/1/a.jpg");
        verify(contabo).downloadBytes("repairs/1/a.jpg");
        verify(contabo, never()).downloadBytes("documents/b2b-licenses/9/license.pdf");
    }

    /** Shrinking still works, and a photo too big to decode falls back instead of taking the JVM down. */
    @Test
    void theAiShrinkHandlesAnOrdinaryPhotoAndABomb() {
        byte[] photo = encoded("jpeg", 3_000, 2_000);
        byte[] bomb = ImageFixtures.pngDeclaring(30_000, 30_000);

        for (Class<?> type : List.of(SellAiEstimateService.class, RepairAiEstimateService.class)) {
            Object shrunk = ReflectionTestUtils.invokeMethod(type, "shrink", photo, "x/image.jpg");
            byte[] data = ReflectionTestUtils.invokeMethod(shrunk, "data");
            assertThat(data.length).isLessThan(photo.length);

            Object fallback = ReflectionTestUtils.invokeMethod(type, "shrink", bomb, "x/image.png");
            assertThat((byte[]) ReflectionTestUtils.invokeMethod(fallback, "data")).isEqualTo(bomb);
        }
    }

    // ── B2B product requests ─────────────────────────────────────────────────

    private B2bProductRequestService productRequestService() {
        B2bProductRequestRepository requests = mock(B2bProductRequestRepository.class);
        when(requests.save(any(B2bProductRequest.class))).thenAnswer(returnsFirstArg());
        B2bMembershipRepository memberships = mock(B2bMembershipRepository.class);
        B2bMembership membership = new B2bMembership();
        membership.setStatus(B2bMembership.MembershipStatus.ACTIVE);
        when(memberships.findByUserId(any())).thenReturn(Optional.of(membership));
        return new B2bProductRequestService(requests, memberships, mock(AuthCredentialRepository.class),
                contabo, mock(EmailService.class));
    }

    @Test
    void aProductRequestPhotoIsStoredUnderAGeneratedNameAndItsRealType() {
        MockMultipartFile photo = file("page.html", "text/html", encoded("png", 8, 8));

        productRequestService().create(UUID.randomUUID(), "Laptops", 100, null, photo);

        assertThat(storedKey(photo, "image/png")).startsWith("b2b-requests/").endsWith("/image.png");
    }

    @Test
    void aProductRequestRefusesAPage() {
        assertThatThrownBy(() -> productRequestService()
                .create(UUID.randomUUID(), "Laptops", 100, null, file("x.jpg", "image/jpeg", PAGE)))
                .isInstanceOf(FileValidationException.class);
        verifyNoInteractions(contabo);
    }

    // ── Avatars ──────────────────────────────────────────────────────────────

    private UserProfileService avatarService(UUID userId) {
        UserProfileService service = serviceWithStorage(UserProfileService.class);
        Users user = new Users();
        user.setId(userId);
        UserRepository users = mock(UserRepository.class);
        when(users.findById(userId)).thenReturn(Optional.of(user));
        UserProfilesRepository profiles = mock(UserProfilesRepository.class);
        when(profiles.findByUser(user)).thenReturn(Optional.of(new UserProfiles()));
        ReflectionTestUtils.setField(service, "userRepo", users);
        ReflectionTestUtils.setField(service, "profilesRepo", profiles);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(userId, null, List.of()));
        return service;
    }

    @Test
    void anAvatarIsStoredAsItsRealTypeWithTheMatchingExtension() {
        UUID userId = UUID.randomUUID();
        MockMultipartFile photo = file("me.jpg", "image/jpeg", HEIC);

        try {
            avatarService(userId).updateAvatar(userId, photo);
        } catch (NullPointerException responseMappingIsNotUnderTest) {
            // The profile response needs repositories this test has no reason to wire up.
        }

        assertThat(storedKey(photo, "image/heic")).isEqualTo("users/" + userId + "/avatar/" + userId + ".heic");
    }

    @Test
    void anAvatarRefusesAPageAndAnSvg() {
        UUID userId = UUID.randomUUID();
        UserProfileService service = serviceWithStorage(UserProfileService.class);

        assertThatThrownBy(() -> service.updateAvatar(userId, file("me.jpg", "image/jpeg", PAGE)))
                .isInstanceOf(FileValidationException.class);
        assertThatThrownBy(() -> service.updateAvatar(userId, file("me.svg", "image/svg+xml",
                "<svg xmlns=\"http://www.w3.org/2000/svg\" onload=\"alert(1)\"/>".getBytes())))
                .isInstanceOf(FileValidationException.class);
        verifyNoInteractions(contabo);
    }

    // ── Refunds ──────────────────────────────────────────────────────────────

    private RefundRequestService refundService(UUID orderId, UUID userId) {
        RefundRequestService service = mock(RefundRequestService.class, CALLS_REAL_METHODS);
        RefundSettingService settings = mock(RefundSettingService.class, RETURNS_DEEP_STUBS);
        RefundSetting setting = mock(RefundSetting.class);
        when(setting.isEnabled()).thenReturn(true);
        when(setting.getRefundWindowDays()).thenReturn(14);
        when(settings.getOrCreate()).thenReturn(setting);

        Order order = mock(Order.class);
        when(order.getStatus()).thenReturn(OrderStatus.DELIVERED);
        when(order.getDeliveredAt()).thenReturn(Instant.now().minus(1, ChronoUnit.DAYS));
        when(order.getPaymentTransactionId()).thenReturn(UUID.randomUUID());
        OrderRepository orders = mock(OrderRepository.class);
        when(orders.findByIdAndUserId(orderId, userId)).thenReturn(Optional.of(order));

        RefundRequestRepository requests = mock(RefundRequestRepository.class);
        when(requests.save(any(RefundRequest.class))).thenAnswer(returnsFirstArg());

        ReflectionTestUtils.setField(service, "settingService", settings);
        ReflectionTestUtils.setField(service, "orderRepository", orders);
        ReflectionTestUtils.setField(service, "repository", requests);
        ReflectionTestUtils.setField(service, "objectService", contabo);
        return service;
    }

    private List<MultipartFile> refundPhotos(MultipartFile first) {
        // Three is the minimum; only the first varies.
        MockMultipartFile real = file("b.png", "image/png", encoded("png", 8, 8));
        return List.of(first, real, real);
    }

    @Test
    void refundEvidenceInHeicKeepsWorkingUnderAGeneratedName() {
        UUID orderId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        MockMultipartFile photo = file("IMG_0001.HEIC", "image/heic", HEIC);
        when(contabo.uploadFile(anyString(), any(), anyString())).thenAnswer(returnsFirstArg());

        try {
            refundService(orderId, userId).createRequest(userId, orderId, "Screen arrived cracked", refundPhotos(photo));
        } catch (NullPointerException notificationsAreNotUnderTest) {
            // Past the upload this emails and notifies, which needs nothing checked here.
        }

        assertThat(storedKey(photo, "image/heic")).startsWith("refunds/").endsWith(".heic").doesNotContain("IMG_0001");
    }

    @Test
    void refundEvidenceRefusesAPageThatDeclaresItselfAnImage() {
        UUID orderId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        MultipartFile page = file("x.png", "image/png", PAGE);

        assertThatThrownBy(() -> refundService(orderId, userId)
                .createRequest(userId, orderId, "Screen arrived cracked", refundPhotos(page)))
                .isInstanceOf(FileValidationException.class);
        verifyNoInteractions(contabo);
    }

    // ── News images ──────────────────────────────────────────────────────────

    /** Admin only, but the gallery is one more newline-joined column, so a name still must not split it. */
    @Test
    void aNewsGalleryNameCannotSplitItsKeyList() {
        NewsletterService service = serviceWithStorage(NewsletterService.class);
        NewsArticleRepository articles = mock(NewsArticleRepository.class);
        when(articles.save(any(NewsArticle.class))).thenAnswer(returnsFirstArg());
        ReflectionTestUtils.setField(service, "articleRepo", articles);
        when(contabo.uploadFile(anyString(), any())).thenAnswer(returnsFirstArg());
        CreateNewsArticleRequest request = new CreateNewsArticleRequest();
        request.setTitle("Title");
        MockMultipartFile photo = file("a\nrefunds/1/b.png", "image/png", encoded("png", 8, 8));

        service.createArticle(request, UUID.randomUUID(), null, List.of(photo));

        ArgumentCaptor<NewsArticle> saved = ArgumentCaptor.forClass(NewsArticle.class);
        verify(articles).save(saved.capture());
        assertThat(saved.getValue().getGalleryKeys()).startsWith("news/").doesNotContain("\n");
    }

    // ── Order proofs ─────────────────────────────────────────────────────────

    private OrderService orderServiceHolding(UUID orderId) {
        OrderService service = serviceWithStorage(OrderService.class);
        Order order = new Order();
        order.setId(orderId);
        OrderRepository orders = mock(OrderRepository.class);
        when(orders.findById(orderId)).thenReturn(Optional.of(order));
        ReflectionTestUtils.setField(service, "orderRepo", orders);
        return service;
    }

    @Test
    void anAdminOrderProofIsCheckedLikeACustomerPhoto() {
        UUID orderId = UUID.randomUUID();
        MockMultipartFile photo = file("proof.jpg", "image/jpeg", encoded("jpeg", 8, 8));

        try {
            orderServiceHolding(orderId).adminUploadProof(orderId, UUID.randomUUID(), OrderService.ProofType.PICKUP, photo);
        } catch (NullPointerException trackingIsNotUnderTest) {
            // The tracking event and admin response past the upload need nothing checked here.
        }

        assertThat(storedKey(photo, "image/jpeg")).startsWith("orders/" + orderId + "/pickup-").endsWith(".jpg");
    }

    @Test
    void anAdminOrderProofRefusesAPage() {
        UUID orderId = UUID.randomUUID();

        assertThatThrownBy(() -> orderServiceHolding(orderId).adminUploadProof(orderId, UUID.randomUUID(),
                OrderService.ProofType.DROPOFF, file("x.jpg", "image/jpeg", PAGE)))
                .isInstanceOf(FileValidationException.class);
        verifyNoInteractions(contabo);
    }
}
