package com.buyology.ecommerce.distributor.packages;

import com.buyology.ecommerce.distributor.packages.PackageDtos.PackageInput;
import com.buyology.ecommerce.infrastructure.config.ObjectMapperConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * PackageInput has a second, status-less constructor (checkpoint 1's shape). The admin dashboard's "Save and
 * publish" sends {@code status}, so the app's ObjectMapper must bind JSON through the full record constructor.
 */
class PackageInputJsonTest {

    private static ObjectMapper appObjectMapper() throws Exception {
        Method factory = ObjectMapperConfig.class.getDeclaredMethod("objectMapper");
        factory.setAccessible(true);
        return (ObjectMapper) factory.invoke(new ObjectMapperConfig());
    }

    @Test
    void theStatusBindsThroughTheFullRecordConstructor() throws Exception {
        ObjectMapper json = appObjectMapper();

        PackageInput published = json.readValue("""
                {"code":"PKG-STARTER","name":"Starter kit","lines":[{"itemCode":"SKU-1","quantity":2}],
                 "price":1250.50,"featured":true,"countryCodes":["AE"],"status":"published"}""", PackageInput.class);
        assertThat(published.status()).isEqualTo("published");
        assertThat(published.lines()).hasSize(1);
        assertThat(published.lines().get(0).quantity()).isEqualTo(2);
        assertThat(published.price()).isEqualByComparingTo("1250.50");
        assertThat(published.countryCodes()).containsExactly("AE");

        PackageInput draft = json.readValue("{\"code\":\"PKG-STARTER\",\"name\":\"Starter kit\"}", PackageInput.class);
        assertThat(draft.status()).isNull();
    }

    @Test
    void anUnknownFieldIsStillRefused() throws Exception {
        ObjectMapper json = appObjectMapper();
        assertThatThrownBy(() -> json.readValue("{\"code\":\"PKG-STARTER\",\"publish\":true}", PackageInput.class))
                .isInstanceOf(UnrecognizedPropertyException.class);
    }
}
