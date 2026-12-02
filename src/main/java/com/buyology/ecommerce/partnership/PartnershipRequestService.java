package com.buyology.ecommerce.partnership;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.buyology.ecommerce.common.service.EmailService;
import com.buyology.ecommerce.common.utils.SecurityUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.time.Instant;
import java.util.*;

@Service
public class PartnershipRequestService {
    private static final Logger log=LoggerFactory.getLogger(PartnershipRequestService.class);
    /** One confirmation per address per this long. Anyone can type any address into the form. */
    static final java.time.Duration CONFIRMATION_INTERVAL=java.time.Duration.ofHours(24);
    private final PartnershipRequestRepository repository;
    private final ObjectMapper mapper;
    private final EmailService emails;
    public PartnershipRequestService(PartnershipRequestRepository repository, ObjectMapper mapper, EmailService emails) {
        this.repository=repository; this.mapper=mapper; this.emails=emails;
    }
    public record Receipt(UUID id) {}
    public record Detail(UUID id, PartnershipApplication application, String status, String adminNotes, Instant createdAt, String emailStatus, int emailAttempts) {}
    public record RequestPage(List<Detail> content, long totalElements, int totalPages, int number) {}
    @Transactional
    public Receipt submit(PartnershipApplication application) {
        // A retry after a lost response must neither duplicate the request nor send a second email.
        String payload=encode(application);
        repository.insertOnce(application.requestId(), payload, application.market(), emailHash(application.email()));
        PartnershipRequest saved=repository.findById(application.requestId()).orElseThrow();
        if (!decode(saved.getPayload()).equals(application)) throw new ResponseStatusException(HttpStatus.CONFLICT, "This submission reference was already used. Reload the form to submit a new application.");
        return new Receipt(saved.getId());
    }
    /**
     * Requests from one partner site, newest first. market: null for every site, "MAIN" for
     * business.buyology.online (no market in the form), or a site's market code such as "IN".
     */
    @Transactional(readOnly=true)
    public RequestPage list(int page, String market) {
        Pageable pageable=PageRequest.of(Math.max(0,page),25);
        Page<PartnershipRequest> result;
        if (market == null || market.isBlank()) result=repository.findAllByOrderByCreatedAtDesc(pageable);
        else if ("MAIN".equals(market)) result=repository.findAllByMarketIsNullOrderByCreatedAtDesc(pageable);
        else if ("IN".equals(market)) result=repository.findAllByMarketOrderByCreatedAtDesc(market,pageable);
        else throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Unknown partner market");
        return new RequestPage(result.getContent().stream().map(this::detail).toList(), result.getTotalElements(), result.getTotalPages(), result.getNumber());
    }
    @Transactional
    public Detail update(UUID id, String status, String notes) {
        if (!Set.of("NEW","REVIEWED","RESPONDED").contains(status)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid status");
        PartnershipRequest request=repository.findById(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Partnership request not found"));
        request.setStatus(status); request.setAdminNotes(notes);
        return detail(request);
    }
    /**
     * Erases one application. The payload is the only copy of the applicant's data, so this is final.
     */
    @Transactional
    public void delete(UUID id) {
        PartnershipRequest request=repository.findById(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Partnership request not found"));
        repository.delete(request);
        log.info("[PARTNERSHIP] Request {} deleted by an admin", id);
    }
    /** Deletes applications older than {@code retentionDays}. Called by the retention job only when a period is set. */
    @Transactional
    public int deleteOlderThan(int retentionDays) {
        if (retentionDays <= 0) return 0;
        return repository.deleteCreatedBefore(Instant.now().minus(java.time.Duration.ofDays(retentionDays)));
    }
    @Transactional
    public void sendPendingEmails() {
        Instant now=Instant.now();
        Set<String> sentThisRun=new HashSet<>();
        for (PartnershipRequest request : repository.lockPendingEmails()) {
            PartnershipApplication app=decode(request.getPayload());
            String hash=request.getContactEmailHash() != null ? request.getContactEmailHash() : emailHash(app.email());
            request.setContactEmailHash(hash);
            // The form takes any address, so without this a script could have Buyology mail one person
            // without end. The application is kept; only the repeat confirmation is skipped.
            if (hash != null && (sentThisRun.contains(hash)
                    || repository.existsByContactEmailHashAndEmailSentAtAfter(hash, now.minus(CONFIRMATION_INTERVAL)))) {
                request.setEmailStatus("SKIPPED");
                continue;
            }
            request.setEmailAttempts(request.getEmailAttempts()+1);
            boolean sent=emails.sendPartnershipReceivedEmail(app.email(),request.getId().toString());
            if (sent) { request.setEmailSentAt(now); if (hash != null) sentThisRun.add(hash); }
            request.setEmailStatus(sent ? "SENT" : request.getEmailAttempts() >= 5 ? "FAILED" : "PENDING");
            request.setNextEmailAttempt(Instant.now().plusSeconds(60L * (1L << request.getEmailAttempts())));
        }
    }
    static String emailHash(String email) {
        if (email == null || email.isBlank()) return null;
        return SecurityUtils.sha256Hex(email.trim().toLowerCase(Locale.ROOT));
    }
    private Detail detail(PartnershipRequest request) { return new Detail(request.getId(),decode(request.getPayload()),request.getStatus(),request.getAdminNotes(),request.getCreatedAt(),request.getEmailStatus(),request.getEmailAttempts()); }
    private String encode(PartnershipApplication application) {
        try { return mapper.writeValueAsString(application); } catch (JsonProcessingException e) { throw new IllegalStateException("Unable to serialize application",e); }
    }
    private PartnershipApplication decode(String payload) {
        try { return mapper.readValue(payload,PartnershipApplication.class); } catch (JsonProcessingException e) { throw new IllegalStateException("Unable to read application",e); }
    }
}
