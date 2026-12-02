package com.buyology.ecommerce.partnership;

import com.buyology.ecommerce.common.service.EmailService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PartnershipRequestServiceTest {
    private final PartnershipRequestRepository repository=mock(PartnershipRequestRepository.class);
    private final EmailService emails=mock(EmailService.class);
    private final ObjectMapper mapper=new ObjectMapper();
    private final PartnershipRequestService service=new PartnershipRequestService(repository,mapper,emails);
    private PartnershipRequest stored(PartnershipApplication application) throws Exception {
        PartnershipRequest request=new PartnershipRequest();
        ReflectionTestUtils.setField(request,"id",application.requestId());
        ReflectionTestUtils.setField(request,"payload",mapper.writeValueAsString(application));
        ReflectionTestUtils.setField(request,"createdAt",Instant.now());
        return request;
    }
    @Test void retriesReturnSameReceiptAndDoNotSendBeforeCommit() throws Exception {
        PartnershipApplication a=PartnershipApplicationTest.valid();
        when(repository.findById(a.requestId())).thenReturn(Optional.of(stored(a)));
        assertEquals(a.requestId(),service.submit(a).id()); assertEquals(a.requestId(),service.submit(a).id());
        verify(repository,times(2)).insertOnce(eq(a.requestId()),anyString(),isNull(),anyString());
        verifyNoInteractions(emails);
    }
    @Test void sameReferenceCannotOverwriteDifferentApplication() throws Exception {
        PartnershipApplication a=PartnershipApplicationTest.valid();
        when(repository.findById(a.requestId())).thenReturn(Optional.of(stored(a)));
        PartnershipApplication other=new PartnershipApplication(a.requestId(),"Another Name",a.company(),a.cityCountry(),a.phone(),a.email(),a.website(),a.answers(),a.investment(),a.partnerships(),a.whyBuyology(),"",null);
        assertThrows(ResponseStatusException.class,()->service.submit(other)); verifyNoInteractions(emails);
    }
    @Test void reasonIsSavedAndReturnedToDashboard() throws Exception {
        PartnershipApplication a=PartnershipApplicationTest.valid();
        when(repository.findById(a.requestId())).thenReturn(Optional.of(stored(a)));
        service.submit(a);
        verify(repository).insertOnce(eq(a.requestId()),argThat(json->json.contains(a.whyBuyology())),isNull(),eq(PartnershipRequestService.emailHash(a.email())));
        when(repository.findAllByOrderByCreatedAtDesc(any())).thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(stored(a))));
        assertEquals(a.whyBuyology(),service.list(0,null).content().get(0).application().whyBuyology());
    }
    @Test void indiaSubmissionRecordsItsMarket() throws Exception {
        PartnershipApplication a=PartnershipApplicationTest.india();
        when(repository.findById(a.requestId())).thenReturn(Optional.of(stored(a)));
        service.submit(a);
        verify(repository).insertOnce(eq(a.requestId()),anyString(),eq("IN"),anyString());
    }
    @Test void listFiltersByPartnerSite() throws Exception {
        org.springframework.data.domain.Page<PartnershipRequest> empty=org.springframework.data.domain.Page.empty();
        when(repository.findAllByOrderByCreatedAtDesc(any())).thenReturn(empty);
        when(repository.findAllByMarketIsNullOrderByCreatedAtDesc(any())).thenReturn(empty);
        when(repository.findAllByMarketOrderByCreatedAtDesc(eq("IN"),any())).thenReturn(empty);
        service.list(0,null); service.list(0,""); verify(repository,times(2)).findAllByOrderByCreatedAtDesc(any());
        service.list(0,"MAIN"); verify(repository).findAllByMarketIsNullOrderByCreatedAtDesc(any());
        service.list(0,"IN"); verify(repository).findAllByMarketOrderByCreatedAtDesc(eq("IN"),any());
        assertThrows(ResponseStatusException.class,()->service.list(0,"AE"));
    }
    @Test void historicalApplicationWithoutReasonRemainsReadable() throws Exception {
        PartnershipRequest request=stored(PartnershipApplicationTest.valid());
        com.fasterxml.jackson.databind.node.ObjectNode payload=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.readTree(request.getPayload());
        payload.remove("whyBuyology");
        ReflectionTestUtils.setField(request,"payload",mapper.writeValueAsString(payload));
        when(repository.findAllByOrderByCreatedAtDesc(any())).thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(request)));
        assertNull(service.list(0,null).content().get(0).application().whyBuyology());
    }
    @Test void providerFailureRetainsSavedApplicationAndRetriesThenReportsFailure() throws Exception {
        PartnershipApplication a=PartnershipApplicationTest.valid(); PartnershipRequest request=stored(a);
        when(repository.lockPendingEmails()).thenReturn(List.of(request));
        when(emails.sendPartnershipReceivedEmail(anyString(),anyString())).thenReturn(false);
        service.sendPendingEmails(); assertEquals("PENDING",request.getEmailStatus()); assertEquals(1,request.getEmailAttempts());
        for(int i=1;i<5;i++) service.sendPendingEmails();
        assertEquals("FAILED",request.getEmailStatus()); assertEquals(5,request.getEmailAttempts()); assertEquals(a,mapper.readValue(request.getPayload(),PartnershipApplication.class));
    }
    @Test void providerAcceptanceIsRecorded() throws Exception {
        PartnershipApplication a=PartnershipApplicationTest.valid(); PartnershipRequest request=stored(a);
        when(repository.lockPendingEmails()).thenReturn(List.of(request));
        when(emails.sendPartnershipReceivedEmail(a.email(),a.requestId().toString())).thenReturn(true);
        service.sendPendingEmails(); assertEquals("SENT",request.getEmailStatus()); assertEquals(1,request.getEmailAttempts());
        assertNotNull(request.getEmailSentAt()); assertEquals(PartnershipRequestService.emailHash(a.email()),request.getContactEmailHash());
    }
    @Test void anAddressAlreadyConfirmedTodayGetsNoSecondEmailButTheRequestIsKept() throws Exception {
        PartnershipApplication a=PartnershipApplicationTest.valid(); PartnershipRequest request=stored(a);
        when(repository.lockPendingEmails()).thenReturn(List.of(request));
        when(repository.existsByContactEmailHashAndEmailSentAtAfter(eq(PartnershipRequestService.emailHash(a.email())),any())).thenReturn(true);
        service.sendPendingEmails();
        assertEquals("SKIPPED",request.getEmailStatus()); assertEquals(0,request.getEmailAttempts());
        verifyNoInteractions(emails); verify(repository,never()).delete(any());
    }
    @Test void twoRequestsForOneAddressInOneRunSendOneEmail() throws Exception {
        PartnershipApplication a=PartnershipApplicationTest.valid();
        PartnershipApplication b=new PartnershipApplication(UUID.randomUUID(),a.name(),a.company(),a.cityCountry(),a.phone(),"  "+a.email().toUpperCase()+" ",a.website(),a.answers(),a.investment(),a.partnerships(),a.whyBuyology(),"",null);
        PartnershipRequest first=stored(a), second=stored(b);
        when(repository.lockPendingEmails()).thenReturn(List.of(first,second));
        when(emails.sendPartnershipReceivedEmail(anyString(),anyString())).thenReturn(true);
        service.sendPendingEmails();
        assertEquals("SENT",first.getEmailStatus()); assertEquals("SKIPPED",second.getEmailStatus());
        verify(emails,times(1)).sendPartnershipReceivedEmail(anyString(),anyString());
    }
    @Test void theConfirmationNeverCarriesWhatTheApplicantTyped() throws Exception {
        // The signature itself is the guarantee: only the address and the reference reach the email.
        PartnershipApplication a=PartnershipApplicationTest.valid(); PartnershipRequest request=stored(a);
        when(repository.lockPendingEmails()).thenReturn(List.of(request));
        service.sendPendingEmails();
        verify(emails).sendPartnershipReceivedEmail(a.email(),a.requestId().toString());
    }
    @Test void anAdminDeleteRemovesTheRequestAndAnUnknownIdIs404() throws Exception {
        PartnershipApplication a=PartnershipApplicationTest.valid(); PartnershipRequest request=stored(a);
        when(repository.findById(a.requestId())).thenReturn(Optional.of(request));
        service.delete(a.requestId());
        verify(repository).delete(request);
        UUID unknown=UUID.randomUUID();
        when(repository.findById(unknown)).thenReturn(Optional.empty());
        ResponseStatusException missing=assertThrows(ResponseStatusException.class,()->service.delete(unknown));
        assertEquals(404,missing.getStatusCode().value());
    }
    @Test void retentionDeletesOnlyWhenAPeriodIsSet() {
        assertEquals(0,service.deleteOlderThan(0)); verify(repository,never()).deleteCreatedBefore(any());
        when(repository.deleteCreatedBefore(any())).thenReturn(3);
        Instant before=Instant.now();
        assertEquals(3,service.deleteOlderThan(730));
        verify(repository).deleteCreatedBefore(argThat(cutoff->!cutoff.isAfter(before.minus(java.time.Duration.ofDays(730)).plusSeconds(5))
                && cutoff.isAfter(before.minus(java.time.Duration.ofDays(731)))));
    }
    @Test void theRetentionJobIsOffByDefault() {
        PartnershipRequestService mocked=mock(PartnershipRequestService.class);
        new PartnershipRetentionJob(mocked,0).purge(); verifyNoInteractions(mocked);
        new PartnershipRetentionJob(mocked,365).purge(); verify(mocked).deleteOlderThan(365);
    }
}
