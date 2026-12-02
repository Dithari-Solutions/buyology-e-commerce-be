package com.buyology.ecommerce.distributor.company.service;

import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.store.domain.Country;
import com.buyology.ecommerce.store.domain.Store;
import com.buyology.ecommerce.store.repository.CountryRepository;
import com.buyology.ecommerce.store.repository.StoreRepository;
import org.springframework.stereotype.Component;

import java.util.UUID;

/** A company with its country and linked store, which most distributor reads need together. */
@Component
public class CompanyContextResolver {

    public record CompanyContext(DistributorCompany company, Country country, Store store) {
        public String countryCode() { return country == null ? null : country.getCode(); }
    }

    private final DistributorCompanyRepository companies;
    private final CountryRepository countries;
    private final StoreRepository stores;

    public CompanyContextResolver(DistributorCompanyRepository companies, CountryRepository countries,
                                  StoreRepository stores) {
        this.companies = companies;
        this.countries = countries;
        this.stores = stores;
    }

    public CompanyContext of(UUID companyId) {
        DistributorCompany company = companies.findById(companyId).orElseThrow(DistributorException::notFound);
        return of(company);
    }

    public CompanyContext of(DistributorCompany company) {
        Country country = company.getCountryId() == null ? null : countries.findById(company.getCountryId()).orElse(null);
        Store store = company.getStoreId() == null ? null
                : stores.findByIdAndDeletedAtIsNull(company.getStoreId()).orElse(null);
        return new CompanyContext(company, country, store);
    }
}
