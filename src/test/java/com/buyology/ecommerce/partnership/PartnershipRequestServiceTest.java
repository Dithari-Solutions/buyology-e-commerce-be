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
        verify(repository,times(2)).insertOnce(eq(a.requestId()),anyString(),isNull());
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
        verify(repository).insertOnce(eq(a.requestId()),argThat(json->json.contains(a.whyBuyology())),isNull());
        when(repository.findAllByOrderByCreatedAtDesc(any())).thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(stored(a))));
        assertEquals(a.whyBuyology(),service.list(0,null).content().get(0).application().whyBuyology());
    }
    @Test void indiaSubmissionRecordsItsMarket() throws Exception {
        PartnershipApplication a=PartnershipApplicationTest.application(PartnershipApplicationTest.answers(),List.of("STOCKIST"),"₹50–75 lakh",null,"","IN");
        when(repository.findById(a.requestId())).thenReturn(Optional.of(stored(a)));
        service.submit(a);
        verify(repository).insertOnce(eq(a.requestId()),anyString(),eq("IN"));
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
        when(emails.sendPartnershipReceivedEmail(anyString(),anyString(),anyString(),anyString())).thenReturn(false);
        service.sendPendingEmails(); assertEquals("PENDING",request.getEmailStatus()); assertEquals(1,request.getEmailAttempts());
        for(int i=1;i<5;i++) service.sendPendingEmails();
        assertEquals("FAILED",request.getEmailStatus()); assertEquals(5,request.getEmailAttempts()); assertEquals(a,mapper.readValue(request.getPayload(),PartnershipApplication.class));
    }
    @Test void providerAcceptanceIsRecorded() throws Exception {
        PartnershipApplication a=PartnershipApplicationTest.valid(); PartnershipRequest request=stored(a);
        when(repository.lockPendingEmails()).thenReturn(List.of(request));
        when(emails.sendPartnershipReceivedEmail(a.email(),a.name(),a.company(),a.requestId().toString())).thenReturn(true);
        service.sendPendingEmails(); assertEquals("SENT",request.getEmailStatus()); assertEquals(1,request.getEmailAttempts());
    }
}
