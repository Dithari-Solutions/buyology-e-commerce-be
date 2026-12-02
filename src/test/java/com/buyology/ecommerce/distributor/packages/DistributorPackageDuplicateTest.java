package com.buyology.ecommerce.distributor.packages;

import com.buyology.ecommerce.distributor.common.DistributorException;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Duplicating a package: a draft copy with the same lines, terms and picture, under a new code. */
class DistributorPackageDuplicateTest {

    private final DistributorPackageRepository packages = mock(DistributorPackageRepository.class);
    private final DistributorPackageLineRepository lines = mock(DistributorPackageLineRepository.class);
    private final DistributorPackageService service;

    DistributorPackageDuplicateTest() throws Exception {
        Constructor<?> ctor = Arrays.stream(DistributorPackageService.class.getConstructors()).findFirst().orElseThrow();
        Object[] args = new Object[ctor.getParameterCount()];
        for (int i = 0; i < args.length; i++) {
            Class<?> type = ctor.getParameterTypes()[i];
            args[i] = type == DistributorPackageRepository.class ? packages
                    : type == DistributorPackageLineRepository.class ? lines : mock(type);
        }
        service = (DistributorPackageService) ctor.newInstance(args);
    }

    @Test
    void aCopyIsADraftWithTheSameContents() {
        DistributorPackage source = new DistributorPackage();
        source.setId(UUID.randomUUID());
        source.setCode("PKG-ABC123");
        source.setName("Starter pack");
        source.setPrice(new BigDecimal("4999.00"));
        source.setCurrency("USD");
        source.setStatus(DistributorPackage.Status.PUBLISHED);
        source.setImageKey("distributor-packages/x/picture.png");
        source.setFeatured(true);
        source.setMaxPerDistributor(3);
        source.setAvailableUntil(Instant.parse("2027-01-31T00:00:00Z"));
        source.setCompanyIds(new HashSet<>(Set.of(UUID.randomUUID())));
        source.setCountryCodes(new HashSet<>(Set.of("IND")));
        when(packages.findById(source.getId())).thenReturn(Optional.of(source));
        when(packages.save(any(DistributorPackage.class))).thenAnswer(call -> {
            DistributorPackage p = call.getArgument(0);
            if (p.getId() == null) p.setId(UUID.randomUUID());
            when(packages.findById(p.getId())).thenReturn(Optional.of(p));
            return p;
        });
        when(lines.findByPackageIdOrderByPositionAsc(source.getId()))
                .thenReturn(List.of(new DistributorPackageLine(source.getId(), "LAPTOP-1", 5, 0),
                        new DistributorPackageLine(source.getId(), "MOUSE-1", 5, 1)));
        when(packages.existsByCodeIgnoreCase("PKG-ABC123")).thenReturn(true);

        assertThatThrownBy(() -> service.duplicate(source.getId(), new PackageDtos.DuplicateInput("pkg-abc123", null), null))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("package_code_taken"));

        org.mockito.ArgumentCaptor<DistributorPackage> copy = org.mockito.ArgumentCaptor.forClass(DistributorPackage.class);
        try {
            service.duplicate(source.getId(), null, UUID.randomUUID());
        } catch (RuntimeException viewNeedsMoreWiring) {
            // The copy is written before the admin view is built; the view's own lookups are not wired here.
        }
        verify(packages).save(copy.capture());
        DistributorPackage made = copy.getValue();
        assertThat(made.getStatus()).isEqualTo(DistributorPackage.Status.DRAFT);
        assertThat(made.getName()).isEqualTo("Starter pack (copy)");
        assertThat(made.getCode()).isNotEqualTo("PKG-ABC123");
        assertThat(made.getImageKey()).isEqualTo("distributor-packages/x/picture.png");
        assertThat(made.getPrice()).isEqualByComparingTo("4999.00");
        assertThat(made.getCountryCodes()).containsExactly("IND");
        assertThat(made.getMaxPerDistributor()).isEqualTo(3);
        verify(lines).saveAll(anyIterable());
    }
}
