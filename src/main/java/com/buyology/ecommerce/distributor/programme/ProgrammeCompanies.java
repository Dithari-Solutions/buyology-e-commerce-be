package com.buyology.ecommerce.distributor.programme;

import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.buyology.ecommerce.store.domain.Country;
import com.buyology.ecommerce.store.repository.CountryRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Distributor companies as the programme shows them: refs for admin lists, and each company's home country. */
@Component
public class ProgrammeCompanies {

    private final DistributorCompanyRepository companies;
    private final CountryRepository countries;

    public ProgrammeCompanies(DistributorCompanyRepository companies, CountryRepository countries) {
        this.companies = companies;
        this.countries = countries;
    }

    @Transactional(readOnly = true)
    public DistributorCompany get(UUID companyId) {
        if (companyId == null) throw DistributorException.badRequest("company_not_found", "Choose a distributor");
        return companies.findById(companyId)
                .orElseThrow(() -> DistributorException.badRequest("company_not_found", "That distributor was not found"));
    }

    /** A company Dithari may hand work to: it exists and is not suspended. */
    @Transactional(readOnly = true)
    public DistributorCompany active(UUID companyId) {
        DistributorCompany company = get(companyId);
        if (!company.isActive()) {
            throw DistributorException.badRequest("company_not_found", "That distributor is suspended");
        }
        return company;
    }

    @Transactional(readOnly = true)
    public CompanyRef ref(UUID companyId) {
        return refs(List.of(companyId)).get(companyId);
    }

    @Transactional(readOnly = true)
    public Map<UUID, CompanyRef> refs(Collection<UUID> companyIds) {
        Map<UUID, CompanyRef> out = new HashMap<>();
        Set<UUID> ids = new HashSet<>(companyIds);
        ids.remove(null);
        if (ids.isEmpty()) return out;
        List<DistributorCompany> found = companies.findAllById(ids);
        Set<UUID> countryIds = new HashSet<>();
        found.forEach(c -> countryIds.add(c.getCountryId()));
        Map<UUID, String> codes = new HashMap<>();
        countries.findAllById(countryIds).forEach(country -> codes.put(country.getId(), country.getCode()));
        for (DistributorCompany company : found) {
            out.put(company.getId(), new CompanyRef(company.getId(), company.getName(), codes.get(company.getCountryId())));
        }
        return out;
    }

    /** The company's country as an alpha-2 code ("AE" for the platform's "UAE"), or null when unknown. */
    @Transactional(readOnly = true)
    public String homeCountry(DistributorCompany company) {
        if (company == null || company.getCountryId() == null) return null;
        return countries.findById(company.getCountryId()).map(Country::getCode).map(Territory::alpha2Of).orElse(null);
    }
}
