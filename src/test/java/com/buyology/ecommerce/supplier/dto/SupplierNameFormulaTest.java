package com.buyology.ecommerce.supplier.dto;

import com.buyology.ecommerce.supplier.domain.SupplierApplication.SellerType;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A supplier's name lands in the super admin's revenue CSV, where "=HYPERLINK(...)" is a live formula
 * (DSH-08). The export neutralises it; these names are also refused at the door.
 */
class SupplierNameFormulaTest {

    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();

    private static SupplierStep1Request application(String fullName, String businessName) {
        SupplierStep1Request request = new SupplierStep1Request();
        request.setFullName(fullName);
        request.setBusinessName(businessName);
        request.setSellerType(SellerType.values()[0]);
        return request;
    }

    private static boolean nameRefused(Object request, String field) {
        return VALIDATOR.validate(request).stream().anyMatch(v -> v.getPropertyPath().toString().equals(field));
    }

    @Test
    void formulaLikeNamesAreRefused() {
        for (String name : new String[]{"=HYPERLINK(\"https://x.example\",\"Click\")", "+1+1", "@SUM(A1)",
                "  =1+1", "\t=1", "\rShop"}) {
            assertTrue(nameRefused(application("Jane Doe", name), "businessName"), name);
            assertTrue(nameRefused(application(name, null), "fullName"), name);

            SupplierUpdateRequest update = new SupplierUpdateRequest();
            update.setBusinessName(name);
            assertTrue(nameRefused(update, "businessName"), name);
        }
    }

    @Test
    void ordinaryNamesStillPass() {
        for (String name : new String[]{"Acme Trading LLC", "A=B Electronics", "-Shop", "Shop @ Mall", "1+1 Store"}) {
            assertFalse(nameRefused(application("Jane Doe", name), "businessName"), name);
            SupplierUpdateRequest update = new SupplierUpdateRequest();
            update.setBusinessName(name);
            assertFalse(nameRefused(update, "businessName"), name);
        }
        assertFalse(nameRefused(application("Jane Doe", null), "businessName"), "no business name is fine");
    }
}
