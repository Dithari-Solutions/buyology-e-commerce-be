package com.buyology.ecommerce.distributor.programme;

import com.buyology.ecommerce.distributor.agreement.AgreementRepository;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Where a distributor may build its network: the territory of its agreement with Dithari, or, before an agreement
 * is recorded, the company's own country.
 */
@Component
public class ProgrammeTerritory {

    private final AgreementRepository agreements;
    private final ProgrammeCompanies companies;

    public ProgrammeTerritory(AgreementRepository agreements, ProgrammeCompanies companies) {
        this.agreements = agreements;
        this.companies = companies;
    }

    /** Alpha-2 codes, at least one when the company's country is known. */
    @Transactional(readOnly = true)
    public List<String> of(UUID companyId) {
        List<String> out = new ArrayList<>();
        agreements.findByCompanyId(companyId).ifPresent(agreement -> {
            for (String code : ProgrammeJson.strings(agreement.getTerritoryJson())) {
                String c = Territory.alpha2(code);
                if (c != null && !out.contains(c)) out.add(c);
            }
        });
        if (out.isEmpty()) {
            DistributorCompany company = companies.get(companyId);
            String home = companies.homeCountry(company);
            if (home != null) out.add(home);
        }
        return out;
    }
}
