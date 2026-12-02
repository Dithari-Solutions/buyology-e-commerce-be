package com.buyology.ecommerce.distributor.packages;

import com.buyology.ecommerce.common.exception.FileValidationException;
import com.buyology.ecommerce.common.utils.CountryCodeUtil;
import com.buyology.ecommerce.common.utils.FileValidationUtils;
import com.buyology.ecommerce.distributor.catalog.CatalogDtos.ProductView;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItem;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItemRepository;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogService;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.company.service.CompanyContextResolver;
import com.buyology.ecommerce.distributor.company.service.CompanyContextResolver.CompanyContext;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderLineRepository;
import com.buyology.ecommerce.distributor.packages.PackageDtos.AdminPackageLineView;
import com.buyology.ecommerce.distributor.packages.PackageDtos.AdminPackageView;
import com.buyology.ecommerce.distributor.packages.PackageDtos.PackageContentLine;
import com.buyology.ecommerce.distributor.packages.PackageDtos.PackageDetails;
import com.buyology.ecommerce.distributor.packages.PackageDtos.PackageInput;
import com.buyology.ecommerce.distributor.packages.PackageDtos.PackageItemView;
import com.buyology.ecommerce.distributor.packages.PackageDtos.PackageLineInput;
import com.buyology.ecommerce.infrastructure.external.ContaboObjectService;
import com.buyology.ecommerce.store.repository.CountryRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Admin CRUD for packages, and the package list a distributor sees. */
@Service
public class DistributorPackageService {

    private static final String CODE_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final long IMAGE_MAX_BYTES = 5L * 1024 * 1024;
    /** An uploaded package picture's storage key, as uploadImage writes it, inside a (signed) link to it. */
    private static final Pattern PACKAGE_IMAGE_KEY =
            Pattern.compile("(distributor-packages/[0-9a-fA-F-]{36}/[0-9a-fA-F-]{36}\\.[a-z]{3,4})(?:\\?.*)?$");

    private final DistributorPackageRepository packages;
    private final DistributorPackageLineRepository lines;
    private final DistributorCatalogItemRepository catalogItems;
    private final DistributorCatalogService catalog;
    private final DistributorOrderLineRepository orderLines;
    private final DistributorCompanyRepository companies;
    private final CountryRepository countries;
    private final CompanyContextResolver contexts;
    private final ContaboObjectService storage;
    private final DistributorAudit audit;

    public DistributorPackageService(DistributorPackageRepository packages, DistributorPackageLineRepository lines,
                                     DistributorCatalogItemRepository catalogItems, DistributorCatalogService catalog,
                                     DistributorOrderLineRepository orderLines, DistributorCompanyRepository companies,
                                     CountryRepository countries, CompanyContextResolver contexts,
                                     ContaboObjectService storage, DistributorAudit audit) {
        this.packages = packages;
        this.lines = lines;
        this.catalogItems = catalogItems;
        this.catalog = catalog;
        this.orderLines = orderLines;
        this.companies = companies;
        this.countries = countries;
        this.contexts = contexts;
        this.storage = storage;
        this.audit = audit;
    }

    // ── distributor side ─────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<PackageDetails> listForCompany(UUID companyId, Boolean featuredOnly) {
        CompanyContext context = contexts.of(companyId);
        Instant now = Instant.now();
        List<DistributorPackage> offered = packages.findByStatusOrderByCreatedAtDesc(DistributorPackage.Status.PUBLISHED)
                .stream()
                .filter(p -> PackageRules.offerProblem(p, companyId, context.countryCode(), now) == null)
                .filter(p -> !Boolean.TRUE.equals(featuredOnly) || p.isFeatured())
                .toList();
        return details(offered, context, now);
    }

    @Transactional(readOnly = true)
    public PackageDetails getForCompany(UUID companyId, UUID packageId) {
        CompanyContext context = contexts.of(companyId);
        Instant now = Instant.now();
        DistributorPackage pkg = packages.findById(packageId)
                .filter(p -> PackageRules.offerProblem(p, companyId, context.countryCode(), now) == null)
                .orElseThrow(DistributorException::notFound);
        return details(List.of(pkg), context, now).get(0);
    }

    private List<PackageDetails> details(List<DistributorPackage> list, CompanyContext context, Instant now) {
        if (list.isEmpty()) return List.of();
        List<UUID> ids = list.stream().map(DistributorPackage::getId).toList();
        Map<UUID, List<DistributorPackageLine>> linesByPackage = linesOf(ids);
        Map<String, DistributorCatalogItem> itemsByCode = itemsFor(linesByPackage.values());
        Map<String, Integer> available = catalog.available(itemsByCode.values());
        Map<UUID, Long> ordered = orderedBy(context.company().getId(), ids);
        List<PackageDetails> out = new ArrayList<>();
        for (DistributorPackage pkg : list) {
            List<DistributorPackageLine> pkgLines = linesByPackage.getOrDefault(pkg.getId(), List.of());
            PackageRules.Availability availability = PackageRules.evaluate(pkg, pkgLines, itemsByCode, available,
                    catalog::isSellable, context.company().getId(), context.countryCode(),
                    ordered.getOrDefault(pkg.getId(), 0L), now);
            out.add(toDetails(pkg, pkgLines, itemsByCode, available, availability, ordered.getOrDefault(pkg.getId(), 0L)));
        }
        return out;
    }

    private PackageDetails toDetails(DistributorPackage pkg, List<DistributorPackageLine> pkgLines,
                                     Map<String, DistributorCatalogItem> itemsByCode, Map<String, Integer> available,
                                     PackageRules.Availability availability, long orderedByCompany) {
        List<PackageItemView> items = new ArrayList<>();
        List<PackageContentLine> contents = new ArrayList<>();
        BigDecimal separate = Money.ZERO;
        boolean allPriced = true;
        int totalUnits = 0;
        for (DistributorPackageLine line : pkgLines) {
            DistributorCatalogItem item = itemsByCode.get(line.getItemCode());
            totalUnits += line.getQuantity();
            items.add(new PackageItemView(item == null ? null : item.getId(), line.getItemCode(),
                    item == null ? line.getItemCode() : item.getName(), line.getQuantity()));
            BigDecimal unit = item == null ? null : catalog.priceOf(item).amount();
            if (unit == null) {
                allPriced = false;
                contents.add(new PackageContentLine(null, line.getQuantity(), null, null));
                continue;
            }
            ProductView product = catalog.toProduct(item, available.getOrDefault(item.getItemCode(), 0));
            BigDecimal lineTotal = Money.times(unit, line.getQuantity());
            separate = separate.add(lineTotal);
            contents.add(new PackageContentLine(product, line.getQuantity(), unit, lineTotal));
        }
        BigDecimal price = Money.of(pkg.getPrice());
        BigDecimal separatePrice = allPriced ? Money.of(separate) : null;
        BigDecimal savings = separatePrice == null ? null : Money.max(Money.ZERO, separatePrice.subtract(price));
        BigDecimal savingsRate = separatePrice == null || separatePrice.signum() == 0 ? null
                : savings.divide(separatePrice, 4, RoundingMode.HALF_UP);
        BigDecimal perDevice = totalUnits == 0 ? null : price.divide(BigDecimal.valueOf(totalUnits), 2, RoundingMode.HALF_UP);
        return new PackageDetails(pkg.getId(), pkg.getCode(), pkg.getName(), pkg.getDescription(), imageOf(pkg), items,
                price, pkg.getCurrency(), availability.stock(), pkg.getWarrantyMonths(), pkg.isFeatured(), contents,
                totalUnits, totalUnits, perDevice, separatePrice, savings, savingsRate, pkg.getAvailableFrom(),
                pkg.getAvailableUntil(), pkg.getMaxPerDistributor(), (int) orderedByCompany, availability.remaining(),
                availability.buyable(), availability.reason() == null ? null : availability.reason().api());
    }

    // ── shared with checkout ─────────────────────────────────────────────────────

    public Map<UUID, List<DistributorPackageLine>> linesOf(Collection<UUID> packageIds) {
        if (packageIds.isEmpty()) return Map.of();
        return lines.findByPackageIdInOrderByPositionAsc(packageIds).stream()
                .collect(Collectors.groupingBy(DistributorPackageLine::getPackageId));
    }

    public Map<String, DistributorCatalogItem> itemsFor(Collection<List<DistributorPackageLine>> lineGroups) {
        Set<String> codes = new HashSet<>();
        lineGroups.forEach(group -> group.forEach(line -> codes.add(line.getItemCode())));
        if (codes.isEmpty()) return new HashMap<>();
        return catalogItems.findByItemCodeIn(codes).stream()
                .collect(Collectors.toMap(DistributorCatalogItem::getItemCode, Function.identity(), (a, b) -> a, HashMap::new));
    }

    /** Packages a company already ordered (not cancelled), per package. */
    public Map<UUID, Long> orderedBy(UUID companyId, Collection<UUID> packageIds) {
        Map<UUID, Long> out = new HashMap<>();
        if (packageIds.isEmpty()) return out;
        for (Object[] row : orderLines.packagesOrderedByCompany(companyId, packageIds, DistributorOrderStatus.CANCELLED)) {
            out.put((UUID) row[0], row[1] == null ? 0L : ((Number) row[1]).longValue());
        }
        return out;
    }

    public String imageOf(DistributorPackage pkg) {
        if (pkg.getImageKey() != null && !pkg.getImageKey().isBlank()) {
            return storage.getPresignedUrl(pkg.getImageKey());
        }
        return pkg.getImageUrl();
    }

    // ── admin side ───────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<AdminPackageView> adminList(String status) {
        DistributorPackage.Status filter = DistributorPackage.Status.fromApi(status);
        if (status != null && !status.isBlank() && filter == null) {
            throw DistributorException.invalid("status", "Unknown status");
        }
        List<DistributorPackage> list = filter == null ? packages.findAllByOrderByCreatedAtDesc()
                : packages.findByStatusOrderByCreatedAtDesc(filter);
        return adminViews(list);
    }

    @Transactional(readOnly = true)
    public AdminPackageView adminGet(UUID id) {
        return adminViews(List.of(packages.findById(id).orElseThrow(DistributorException::notFound))).get(0);
    }

    @Transactional
    public AdminPackageView create(PackageInput input, UUID adminId) {
        DistributorPackage pkg = new DistributorPackage();
        pkg.setCreatedBy(adminId);
        pkg.setCurrency(catalog.currency());
        pkg.setStatus(DistributorPackage.Status.DRAFT);
        List<DistributorPackageLine> newLines = applyInput(pkg, input, true);
        DistributorPackage saved = packages.save(pkg);
        int position = 0;
        for (DistributorPackageLine line : newLines) {
            line.setPackageId(saved.getId());
            line.setPosition(position++);
        }
        lines.saveAll(newLines);
        audit.success("DISTRIBUTOR_PACKAGE_CREATE", DistributorAudit.PACKAGE, saved.getId(), "count", newLines.size());
        // A status sent with the package is applied after the save, by the same rule as POST /{id}/status.
        if (input != null && input.status() != null && !input.status().isBlank()) return setStatus(saved.getId(), input.status());
        return adminGet(saved.getId());
    }

    /**
     * A draft copy of a package: its lines, price, window, limit, flags, eligible companies and countries and its
     * picture (by storage key, so the copy's picture does not expire with a signed link).
     */
    @Transactional
    public AdminPackageView duplicate(UUID id, PackageDtos.DuplicateInput input, UUID adminId) {
        DistributorPackage source = packages.findById(id).orElseThrow(DistributorException::notFound);
        DistributorPackage copy = new DistributorPackage();
        copy.setCreatedBy(adminId);
        copy.setCurrency(source.getCurrency());
        copy.setStatus(DistributorPackage.Status.DRAFT);
        String code = input == null ? null : trim(input.code());
        if (code == null) {
            copy.setCode(newCode());
        } else {
            code = code.toUpperCase();
            if (!code.matches("[A-Z0-9][A-Z0-9_-]{1,39}")) {
                throw DistributorException.invalid("code", "The code is 2 to 40 letters, digits, - or _");
            }
            if (packages.existsByCodeIgnoreCase(code)) throw DistributorException.conflict("package_code_taken", "Another package uses this code");
            copy.setCode(code);
        }
        String name = input == null ? null : trim(input.name());
        if (name == null) {
            String base = source.getName() == null ? "Package" : source.getName();
            name = base.length() > 153 ? base.substring(0, 153) + " (copy)" : base + " (copy)";
        }
        if (name.length() > 160) throw DistributorException.invalid("name", "The name is up to 160 characters");
        copy.setName(name);
        copy.setDescription(source.getDescription());
        copy.setImageUrl(source.getImageUrl());
        copy.setImageKey(source.getImageKey());
        copy.setPrice(source.getPrice());
        copy.setAvailableFrom(source.getAvailableFrom());
        copy.setAvailableUntil(source.getAvailableUntil());
        copy.setMaxPerDistributor(source.getMaxPerDistributor());
        copy.setFeatured(source.isFeatured());
        copy.setWarrantyMonths(source.getWarrantyMonths());
        copy.setCompanyIds(new HashSet<>(source.getCompanyIds()));
        copy.setCountryCodes(new HashSet<>(source.getCountryCodes()));
        DistributorPackage saved = packages.save(copy);
        List<DistributorPackageLine> copied = new ArrayList<>();
        int position = 0;
        for (DistributorPackageLine line : lines.findByPackageIdOrderByPositionAsc(source.getId())) {
            copied.add(new DistributorPackageLine(saved.getId(), line.getItemCode(), line.getQuantity(), position++));
        }
        lines.saveAll(copied);
        audit.success("DISTRIBUTOR_PACKAGE_DUPLICATE", DistributorAudit.PACKAGE, saved.getId(), "from", source.getCode(),
                "count", copied.size());
        return adminGet(saved.getId());
    }

    @Transactional
    public AdminPackageView update(UUID id, PackageInput input) {
        DistributorPackage pkg = packages.findById(id).orElseThrow(DistributorException::notFound);
        List<DistributorPackageLine> newLines = applyInput(pkg, input, false);
        packages.save(pkg);
        lines.deleteByPackage(pkg.getId());
        lines.flush();
        int position = 0;
        for (DistributorPackageLine line : newLines) {
            line.setPackageId(pkg.getId());
            line.setPosition(position++);
        }
        lines.saveAll(newLines);
        audit.success("DISTRIBUTOR_PACKAGE_UPDATE", DistributorAudit.PACKAGE, pkg.getId(), "count", newLines.size());
        if (input != null && input.status() != null && !input.status().isBlank()) return setStatus(pkg.getId(), input.status());
        return adminGet(pkg.getId());
    }

    @Transactional
    public AdminPackageView setStatus(UUID id, String status) {
        DistributorPackage pkg = packages.findById(id).orElseThrow(DistributorException::notFound);
        DistributorPackage.Status next = DistributorPackage.Status.fromApi(status);
        if (next == null) throw DistributorException.invalid("status", "status must be draft, published or archived");
        if (next == DistributorPackage.Status.PUBLISHED) {
            List<DistributorPackageLine> current = lines.findByPackageIdOrderByPositionAsc(id);
            if (current.isEmpty()) {
                throw DistributorException.conflict("package_invalid", "A package needs at least one line to be published");
            }
        }
        String from = pkg.getStatus().api();
        pkg.setStatus(next);
        packages.save(pkg);
        audit.success("DISTRIBUTOR_PACKAGE_STATUS", DistributorAudit.PACKAGE, pkg.getId(), "from", from, "to", next.api());
        return adminGet(pkg.getId());
    }

    @Transactional
    public void delete(UUID id) {
        DistributorPackage pkg = packages.findById(id).orElseThrow(DistributorException::notFound);
        if (pkg.getStatus() != DistributorPackage.Status.DRAFT || orderLines.existsByPackageId(id)) {
            throw DistributorException.conflict("package_in_use",
                    "Only a draft package that was never ordered can be deleted; archive it instead");
        }
        lines.deleteByPackage(id);
        packages.delete(pkg);
        audit.success("DISTRIBUTOR_PACKAGE_DELETE", DistributorAudit.PACKAGE, id);
    }

    @Transactional
    public AdminPackageView uploadImage(UUID id, MultipartFile file) {
        DistributorPackage pkg = packages.findById(id).orElseThrow(DistributorException::notFound);
        if (file == null || file.isEmpty()) throw DistributorException.badRequest("document_type", "Choose an image");
        if (file.getSize() > IMAGE_MAX_BYTES) throw DistributorException.badRequest("document_size", "The image must be 5 MB or smaller");
        FileValidationUtils.CustomerImage image;
        try {
            image = FileValidationUtils.inspectCustomerImage(file);
        } catch (FileValidationException e) {
            throw DistributorException.badRequest("document_type", "Upload a JPEG, PNG or WebP image");
        }
        if (!Set.of("image/jpeg", "image/png", "image/webp").contains(image.contentType())) {
            throw DistributorException.badRequest("document_type", "Upload a JPEG, PNG or WebP image");
        }
        String key = "distributor-packages/" + pkg.getId() + "/" + UUID.randomUUID() + "." + image.extension();
        try {
            storage.uploadBytes(key, file.getBytes(), image.contentType());
        } catch (IOException e) {
            throw DistributorException.badRequest("document_type", "The image could not be read");
        }
        pkg.setImageKey(key);
        pkg.setImageUrl(null); // the upload replaces an image link
        packages.save(pkg);
        audit.success("DISTRIBUTOR_PACKAGE_IMAGE", DistributorAudit.PACKAGE, pkg.getId());
        return adminGet(pkg.getId());
    }

    private List<DistributorPackageLine> applyInput(DistributorPackage pkg, PackageInput input, boolean creating) {
        if (input == null) throw DistributorException.invalid("body", "A package is required");
        String name = trim(input.name());
        if (name == null || name.length() > 160) throw DistributorException.invalid("name", "The name is required (up to 160 characters)");
        pkg.setName(name);

        String code = trim(input.code());
        if (code == null) {
            if (creating) pkg.setCode(newCode());
        } else {
            code = code.toUpperCase();
            if (!code.matches("[A-Z0-9][A-Z0-9_-]{1,39}")) {
                throw DistributorException.invalid("code", "The code is 2 to 40 letters, digits, - or _");
            }
            boolean taken = creating ? packages.existsByCodeIgnoreCase(code)
                    : packages.existsByCodeIgnoreCaseAndIdNot(code, pkg.getId());
            if (taken) throw DistributorException.conflict("package_code_taken", "Another package uses this code");
            pkg.setCode(code);
        }

        String description = trim(input.description());
        if (description != null && description.length() > 4000) {
            throw DistributorException.invalid("description", "The description is too long (4000 characters at most)");
        }
        pkg.setDescription(description);

        String imageUrl = trim(input.imageUrl());
        if (imageUrl != null && (!imageUrl.startsWith("https://") || imageUrl.length() > 2000 || imageUrl.contains(" "))) {
            throw DistributorException.invalid("imageUrl", "The image address must be an https:// URL");
        }
        // The admin dashboard's "duplicate" sends the signed link it was shown for an uploaded picture, and
        // that link expires within hours: keep the picture's storage key instead. Only a package-picture key
        // is taken, so no other stored file can be reached this way. An image link replaces an upload; no
        // link keeps it.
        Matcher uploaded = imageUrl == null ? null : PACKAGE_IMAGE_KEY.matcher(imageUrl);
        if (uploaded != null && uploaded.find()) {
            pkg.setImageKey(uploaded.group(1));
            pkg.setImageUrl(null);
        } else {
            if (imageUrl != null) pkg.setImageKey(null);
            pkg.setImageUrl(imageUrl);
        }

        BigDecimal price = input.price();
        if (!Money.positive(price) || price.compareTo(Money.MAX_AMOUNT) > 0 || !Money.hasCents(price)) {
            throw DistributorException.invalid("price", "The price must be above 0 with at most 2 decimals");
        }
        pkg.setPrice(Money.of(price));

        if (input.availableFrom() != null && input.availableUntil() != null
                && !input.availableUntil().isAfter(input.availableFrom())) {
            throw DistributorException.invalid("availableUntil", "The window must end after it starts");
        }
        pkg.setAvailableFrom(input.availableFrom());
        pkg.setAvailableUntil(input.availableUntil());

        if (input.maxPerDistributor() != null && (input.maxPerDistributor() < 1 || input.maxPerDistributor() > 1_000_000)) {
            throw DistributorException.invalid("maxPerDistributor", "The maximum must be 1 or more");
        }
        pkg.setMaxPerDistributor(input.maxPerDistributor());
        pkg.setFeatured(Boolean.TRUE.equals(input.featured()));
        if (input.warrantyMonths() != null && (input.warrantyMonths() < 0 || input.warrantyMonths() > 120)) {
            throw DistributorException.invalid("warrantyMonths", "Warranty is 0 to 120 months");
        }
        pkg.setWarrantyMonths(input.warrantyMonths());

        Set<UUID> companyIds = new LinkedHashSet<>(input.companyIds() == null ? List.of() : input.companyIds());
        companyIds.remove(null);
        if (!companyIds.isEmpty() && companies.findAllById(companyIds).size() != companyIds.size()) {
            throw DistributorException.invalid("companyIds", "A distributor in the list does not exist");
        }
        pkg.setCompanyIds(new HashSet<>(companyIds));

        Set<String> countryCodes = new LinkedHashSet<>();
        for (String raw : input.countryCodes() == null ? List.<String>of() : input.countryCodes()) {
            String normalized = CountryCodeUtil.catalogCode(raw);
            if (normalized == null) continue;
            if (countries.findByCode(normalized).isEmpty()) {
                throw DistributorException.invalid("countryCodes", "Unknown country " + normalized);
            }
            countryCodes.add(normalized);
        }
        pkg.setCountryCodes(new HashSet<>(countryCodes));

        List<PackageLineInput> requested = input.lines() == null ? List.of() : input.lines();
        if (requested.isEmpty() || requested.size() > 50) {
            throw DistributorException.invalid("lines", "A package has 1 to 50 lines");
        }
        Map<String, Integer> quantities = new java.util.LinkedHashMap<>();
        for (PackageLineInput line : requested) {
            String itemCode = line == null ? null : trim(line.itemCode());
            if (itemCode == null || itemCode.length() > 140) throw DistributorException.invalid("lines", "Each line needs an item code");
            int quantity = line.quantity() == null ? 0 : line.quantity();
            if (quantity < 1 || quantity > 10_000) throw DistributorException.invalid("lines", "Each line needs a quantity of 1 or more");
            if (quantities.putIfAbsent(itemCode, quantity) != null) {
                throw DistributorException.invalid("lines", "Item " + itemCode + " appears twice");
            }
        }
        Set<String> known = catalogItems.findByItemCodeIn(quantities.keySet()).stream()
                .map(DistributorCatalogItem::getItemCode).collect(Collectors.toSet());
        for (String itemCode : quantities.keySet()) {
            if (!known.contains(itemCode)) {
                throw DistributorException.badRequest("item_not_found",
                        "Item " + itemCode + " is not in the distributor catalog; sync ERPNext first").with("itemCode", itemCode);
            }
        }
        List<DistributorPackageLine> out = new ArrayList<>();
        quantities.forEach((itemCode, quantity) -> out.add(new DistributorPackageLine(null, itemCode, quantity, 0)));
        return out;
    }

    private List<AdminPackageView> adminViews(List<DistributorPackage> list) {
        if (list.isEmpty()) return List.of();
        List<UUID> ids = list.stream().map(DistributorPackage::getId).toList();
        Map<UUID, List<DistributorPackageLine>> linesByPackage = linesOf(ids);
        Map<String, DistributorCatalogItem> itemsByCode = itemsFor(linesByPackage.values());
        Map<String, Integer> available = catalog.available(itemsByCode.values());
        Map<UUID, Long> ordered = new HashMap<>();
        for (Object[] row : orderLines.packagesOrdered(ids, DistributorOrderStatus.CANCELLED)) {
            ordered.put((UUID) row[0], row[1] == null ? 0L : ((Number) row[1]).longValue());
        }
        List<AdminPackageView> out = new ArrayList<>();
        for (DistributorPackage pkg : list) {
            List<DistributorPackageLine> pkgLines = linesByPackage.getOrDefault(pkg.getId(), List.of());
            List<AdminPackageLineView> lineViews = pkgLines.stream().map(line -> {
                DistributorCatalogItem item = itemsByCode.get(line.getItemCode());
                return new AdminPackageLineView(line.getItemCode(), line.getQuantity(),
                        item == null ? line.getItemCode() : item.getName(),
                        available.getOrDefault(line.getItemCode(), 0), item == null ? null : item.getId());
            }).toList();
            int stock = PackageRules.stock(pkgLines, itemsByCode, available, catalog::isSellable);
            out.add(new AdminPackageView(pkg.getId(), pkg.getCode(), pkg.getName(), pkg.getDescription(), imageOf(pkg),
                    pkg.getImageUrl(), lineViews, pkg.getPrice(), pkg.getCurrency(), pkg.getStatus().api(),
                    pkg.getAvailableFrom(), pkg.getAvailableUntil(), pkg.getMaxPerDistributor(), pkg.isFeatured(),
                    pkg.getWarrantyMonths(), new ArrayList<>(pkg.getCompanyIds()), new ArrayList<>(pkg.getCountryCodes()),
                    stock, ordered.getOrDefault(pkg.getId(), 0L), pkg.getCreatedAt(), pkg.getUpdatedAt()));
        }
        return out;
    }

    private String newCode() {
        for (int attempt = 0; attempt < 10; attempt++) {
            StringBuilder code = new StringBuilder("PKG-");
            for (int i = 0; i < 6; i++) code.append(CODE_ALPHABET.charAt(RANDOM.nextInt(CODE_ALPHABET.length())));
            if (!packages.existsByCodeIgnoreCase(code.toString())) return code.toString();
        }
        throw new IllegalStateException("Could not generate a package code");
    }

    private static String trim(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
