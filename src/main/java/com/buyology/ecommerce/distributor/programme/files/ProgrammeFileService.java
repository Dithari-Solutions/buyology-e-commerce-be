package com.buyology.ecommerce.distributor.programme.files;

import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.SignedUrlView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.StoredFileView;
import com.buyology.ecommerce.distributor.payment.service.ProofFileInspector;
import com.buyology.ecommerce.distributor.programme.files.ProgrammeFile.Purpose;
import com.buyology.ecommerce.infrastructure.external.ContaboObjectService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Programme files: checked by their bytes (PDF, PNG or JPEG up to 10 MB; sell-out CSVs as UTF-8 text up to 5 MB;
 * agreements PDF only), stored privately under {@code distributor-programme/<companyId>/<purpose>/} with a
 * generated name, attached once to the record they belong to, and only ever handed out as a 10-minute presigned
 * link through that record's own endpoint, after its company and role checks.
 */
@Service
public class ProgrammeFileService {

    private static final Logger log = LoggerFactory.getLogger(ProgrammeFileService.class);

    public static final String PREFIX = "distributor-programme/";
    public static final Duration LINK_TTL = Duration.ofMinutes(10);
    /** Uploads per company per hour: generous for real use, a ceiling for a runaway client or a script. */
    static final int HOURLY_UPLOAD_LIMIT = 60;
    /** A file never attached to anything is removed after this long. */
    static final Duration UNATTACHED_TTL = Duration.ofHours(24);

    private static final ProofFileInspector.Kind CSV = new ProofFileInspector.Kind("text/csv", "csv");

    private final ProgrammeFileRepository files;
    private final ContaboObjectService storage;
    private final DistributorAudit audit;

    public ProgrammeFileService(ProgrammeFileRepository files, ContaboObjectService storage, DistributorAudit audit) {
        this.files = files;
        this.storage = storage;
        this.audit = audit;
    }

    /** Stores an upload for a company. {@code memberId} is null for Dithari staff, {@code userId} the login. */
    @Transactional
    public ProgrammeFile upload(UUID companyId, UUID memberId, UUID userId, MultipartFile upload, Purpose purpose) {
        if (purpose == null) throw DistributorException.invalid("purpose", "Choose what the file is for");
        if (upload == null || upload.isEmpty()) throw DistributorException.badRequest("document_type", "Choose a file");
        long max = purpose == Purpose.SELL_OUT_CSV ? CsvFileInspector.MAX_BYTES : ProofFileInspector.MAX_BYTES;
        if (upload.getSize() > max) {
            throw DistributorException.badRequest("document_size", "The file is larger than " + (max / (1024 * 1024)) + " MB");
        }
        byte[] bytes;
        try {
            bytes = upload.getBytes();
        } catch (IOException e) {
            throw DistributorException.badRequest("document_type", "The file could not be read");
        }
        return store(companyId, memberId, userId, bytes, upload.getOriginalFilename(), purpose);
    }

    @Transactional
    public ProgrammeFile store(UUID companyId, UUID memberId, UUID userId, byte[] bytes, String originalName, Purpose purpose) {
        Instant now = Instant.now();
        if (files.countByCompanyIdAndCreatedAtAfter(companyId, now.minus(Duration.ofHours(1))) >= HOURLY_UPLOAD_LIMIT) {
            throw new DistributorException(HttpStatus.TOO_MANY_REQUESTS, "upload_limit",
                    "Too many files uploaded in the last hour. Try again later.");
        }
        ProofFileInspector.Kind kind = kindOf(bytes, purpose);
        String key = PREFIX + companyId + "/" + purpose.api() + "/" + UUID.randomUUID() + "." + kind.extension();
        storage.uploadBytes(key, bytes, kind.contentType());

        ProgrammeFile file = new ProgrammeFile();
        file.setCompanyId(companyId);
        file.setPurpose(purpose);
        file.setObjectKey(key);
        file.setFileName(displayName(originalName, kind, purpose));
        file.setContentType(kind.contentType());
        file.setSizeBytes(bytes.length);
        file.setUploadedByMemberId(memberId);
        file.setUploadedByUserId(userId);
        file.setCreatedAt(now);
        ProgrammeFile saved = files.save(file);
        audit.success("DISTRIBUTOR_PROGRAMME_FILE_UPLOAD", "DistributorProgrammeFile", saved.getId(),
                "purpose", purpose.api(), "to", kind.contentType());
        return saved;
    }

    static ProofFileInspector.Kind kindOf(byte[] bytes, Purpose purpose) {
        if (purpose == Purpose.SELL_OUT_CSV) {
            CsvFileInspector.text(bytes);
            return CSV;
        }
        ProofFileInspector.Kind kind = ProofFileInspector.inspect(bytes);
        if (purpose == Purpose.AGREEMENT && kind != ProofFileInspector.PDF) {
            throw DistributorException.badRequest("document_type", "Upload the agreement as a PDF");
        }
        return kind;
    }

    /**
     * Attaches uploaded files to a record: each must be this company's, uploaded for {@code purpose}, and not yet
     * used. Anything else is {@code file_invalid}, so another company's file id can never be borrowed.
     */
    @Transactional
    public List<ProgrammeFile> attach(UUID companyId, Collection<UUID> ids, Purpose purpose, String ownerType, UUID ownerId) {
        List<ProgrammeFile> out = new ArrayList<>();
        if (ids == null || ids.isEmpty()) return out;
        Set<UUID> unique = new HashSet<>(ids);
        if (unique.size() != ids.size()) throw fileInvalid();
        Map<UUID, ProgrammeFile> found = new LinkedHashMap<>();
        files.findByCompanyIdAndIdIn(companyId, unique).forEach(f -> found.put(f.getId(), f));
        Instant now = Instant.now();
        for (UUID id : ids) {
            ProgrammeFile file = found.get(id);
            if (file == null || file.getPurpose() != purpose || file.isAttached()) throw fileInvalid();
            file.setOwnerType(ownerType);
            file.setOwnerId(ownerId);
            file.setAttachedAt(now);
            out.add(files.save(file));
        }
        return out;
    }

    /** Files attached to these records, oldest first, by record. */
    @Transactional(readOnly = true)
    public Map<UUID, List<StoredFileView>> viewsByOwner(String ownerType, Collection<UUID> ownerIds) {
        Map<UUID, List<StoredFileView>> out = new LinkedHashMap<>();
        if (ownerIds == null || ownerIds.isEmpty()) return out;
        for (ProgrammeFile file : files.findByOwnerTypeAndOwnerIdInOrderByCreatedAtAsc(ownerType, ownerIds)) {
            out.computeIfAbsent(file.getOwnerId(), k -> new ArrayList<>()).add(view(file));
        }
        return out;
    }

    @Transactional(readOnly = true)
    public StoredFileView viewOf(UUID fileId) {
        if (fileId == null) return null;
        return files.findById(fileId).map(ProgrammeFileService::view).orElse(null);
    }

    /**
     * A short-lived link to a file of {@code companyId} attached to one of {@code owners} of {@code ownerType}
     * (the records the caller may see). Any other file id is 404.
     */
    @Transactional(readOnly = true)
    public SignedUrlView url(UUID companyId, UUID fileId, String ownerType, Collection<UUID> owners) {
        ProgrammeFile file = files.findByIdAndCompanyId(fileId, companyId).orElseThrow(DistributorException::notFound);
        if (owners == null || owners.stream().noneMatch(owner -> file.belongsTo(ownerType, owner))) {
            throw DistributorException.notFound();
        }
        return sign(file);
    }

    /** A short-lived link to a file of {@code companyId} that {@code allowed} accepts (owned by one of several records). */
    @Transactional(readOnly = true)
    public SignedUrlView url(UUID companyId, UUID fileId, java.util.function.Predicate<ProgrammeFile> allowed) {
        ProgrammeFile file = files.findByIdAndCompanyId(fileId, companyId).orElseThrow(DistributorException::notFound);
        if (!allowed.test(file)) throw DistributorException.notFound();
        return sign(file);
    }

    /** A link to one of the company's own uploads that is not attached yet (a sell-out CSV being imported). */
    @Transactional(readOnly = true)
    public SignedUrlView urlOfFile(UUID companyId, UUID fileId) {
        return sign(files.findByIdAndCompanyId(fileId, companyId).orElseThrow(DistributorException::notFound));
    }

    public SignedUrlView sign(ProgrammeFile file) {
        if (!ContaboObjectService.isKeyUnder(file.getObjectKey(), PREFIX + file.getCompanyId() + "/")) {
            // A key outside the company's folder is never signed, whatever the row says.
            throw DistributorException.notFound();
        }
        return new SignedUrlView(storage.getShortLivedPrivateUrl(file.getObjectKey(), LINK_TTL), Instant.now().plus(LINK_TTL));
    }

    /** Reads an upload's bytes back (the server-side CSV parse). */
    public byte[] bytesOf(ProgrammeFile file) {
        byte[] bytes = storage.downloadBytes(file.getObjectKey());
        if (bytes == null) throw DistributorException.notFound();
        return bytes;
    }

    /** Removes files uploaded more than a day ago and never attached. Returns how many went. */
    @Transactional
    public int purgeUnattached(Instant now) {
        int removed = 0;
        for (ProgrammeFile file : files.findTop200ByAttachedAtIsNullAndCreatedAtBeforeOrderByCreatedAtAsc(now.minus(UNATTACHED_TTL))) {
            // Sell-out CSVs stay until the report is saved; they are attached then, or purged like the rest.
            try {
                storage.deleteFile(file.getObjectKey());
            } catch (RuntimeException e) {
                log.warn("[DISTRIBUTOR] could not delete unattached programme file {}: {}", file.getId(), e.toString());
                continue;
            }
            files.delete(file);
            removed++;
        }
        return removed;
    }

    public static StoredFileView view(ProgrammeFile file) {
        return new StoredFileView(file.getId(), file.getFileName(), file.getContentType(), file.getSizeBytes(), file.getCreatedAt());
    }

    static String displayName(String original, ProofFileInspector.Kind kind, Purpose purpose) {
        String name = original == null ? "" : original;
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) name = name.substring(slash + 1);
        name = name.replaceAll("[\\p{Cntrl}\"<>]", "").trim();
        if (name.isEmpty()) name = purpose.api().replace('_', '-') + "." + kind.extension();
        return name.length() <= 200 ? name : name.substring(name.length() - 200);
    }

    private static DistributorException fileInvalid() {
        return DistributorException.badRequest("file_invalid", "One of the files is unknown or was already used. Upload it again.");
    }
}
