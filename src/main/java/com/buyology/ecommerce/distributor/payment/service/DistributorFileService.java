package com.buyology.ecommerce.distributor.payment.service;

import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.SignedUrlView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.StoredFileView;
import com.buyology.ecommerce.distributor.payment.domain.DistributorFile;
import com.buyology.ecommerce.distributor.payment.repository.DistributorFileRepository;
import com.buyology.ecommerce.infrastructure.external.ContaboObjectService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Bank-transfer proofs: checked by their bytes, stored privately under {@code distributor-proofs/<companyId>/},
 * and only ever handed out as a 10-minute presigned link to that company or to Dithari staff.
 */
@Service
public class DistributorFileService {

    public static final String PREFIX = "distributor-proofs/";
    public static final Duration LINK_TTL = Duration.ofMinutes(10);

    private final DistributorFileRepository files;
    private final ContaboObjectService storage;
    private final DistributorAudit audit;

    public DistributorFileService(DistributorFileRepository files, ContaboObjectService storage, DistributorAudit audit) {
        this.files = files;
        this.storage = storage;
        this.audit = audit;
    }

    @Transactional
    public StoredFileView upload(DistributorPrincipal principal, MultipartFile upload, String purpose) {
        if (purpose != null && !purpose.isBlank() && !"bank_transfer_proof".equalsIgnoreCase(purpose.trim())) {
            throw DistributorException.invalid("purpose", "purpose must be bank_transfer_proof");
        }
        if (upload == null || upload.isEmpty()) throw DistributorException.badRequest("document_type", "Choose a file");
        if (upload.getSize() > ProofFileInspector.MAX_BYTES) {
            throw DistributorException.badRequest("document_size", "Each proof must be 10 MB or smaller");
        }
        byte[] bytes;
        try {
            bytes = upload.getBytes();
        } catch (IOException e) {
            throw DistributorException.badRequest("document_type", "The file could not be read");
        }
        ProofFileInspector.Kind kind = ProofFileInspector.inspect(bytes);
        String key = PREFIX + principal.companyId() + "/" + UUID.randomUUID() + "." + kind.extension();
        storage.uploadBytes(key, bytes, kind.contentType());

        DistributorFile file = new DistributorFile();
        file.setCompanyId(principal.companyId());
        file.setPurpose(DistributorFile.Purpose.BANK_TRANSFER_PROOF);
        file.setObjectKey(key);
        file.setFileName(ProofFileInspector.displayName(upload.getOriginalFilename(), kind));
        file.setContentType(kind.contentType());
        file.setSizeBytes(bytes.length);
        file.setUploadedByMemberId(principal.memberId());
        file.setCreatedAt(Instant.now());
        DistributorFile saved = files.save(file);
        audit.success("DISTRIBUTOR_FILE_UPLOAD", DistributorAudit.FILE, saved.getId(), "to", kind.contentType());
        return view(saved);
    }

    /** A short-lived link to one of the company's files. */
    @Transactional(readOnly = true)
    public SignedUrlView url(UUID companyId, UUID fileId) {
        DistributorFile file = files.findByIdAndCompanyId(fileId, companyId).orElseThrow(DistributorException::notFound);
        return sign(file);
    }

    /** For staff: any file, by id. */
    public SignedUrlView sign(DistributorFile file) {
        if (!ContaboObjectService.isKeyUnder(file.getObjectKey(), PREFIX + file.getCompanyId() + "/")) {
            // A key outside the company's folder is never signed, whatever the row says.
            throw DistributorException.notFound();
        }
        Instant expires = Instant.now().plus(LINK_TTL);
        return new SignedUrlView(storage.getShortLivedPrivateUrl(file.getObjectKey(), LINK_TTL), expires);
    }

    public static StoredFileView view(DistributorFile file) {
        return new StoredFileView(file.getId(), file.getFileName(), file.getContentType(), file.getSizeBytes(), file.getCreatedAt());
    }
}
