package com.buyology.ecommerce.distributor.schema;

import com.buyology.ecommerce.distributor.common.DocumentNumbers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.jdbc.core.JdbcTemplate;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Spring builds a component through its constructor only when there is exactly one, one marked {@code @Autowired},
 * or a no-argument one. A second constructor added for tests (a fixed Clock) without {@code @Autowired} on the real
 * one fails the start-up with "No default constructor found", which no unit test sees and production does at once.
 * This was the case for DocumentNumbers and DistributorStripeService; it checks every distributor component.
 */
class DistributorBeansAreConstructibleTest {

    @Test
    void everyDistributorComponentHasAConstructorSpringCanUse() throws Exception {
        var scanner = new ClassPathScanningCandidateComponentProvider(true);
        List<String> problems = new ArrayList<>();
        int checked = 0;
        for (var candidate : scanner.findCandidateComponents("com.buyology.ecommerce.distributor")) {
            Class<?> type = Class.forName(candidate.getBeanClassName());
            Constructor<?>[] constructors = type.getDeclaredConstructors();
            long autowired = Arrays.stream(constructors).filter(c -> c.isAnnotationPresent(Autowired.class)).count();
            boolean noArgs = Arrays.stream(constructors).anyMatch(c -> c.getParameterCount() == 0);
            if (constructors.length > 1 && autowired != 1 && !noArgs) problems.add(type.getName());
            checked++;
        }
        assertThat(checked).isGreaterThan(60);
        assertThat(problems).isEmpty();
    }

    @Test
    void documentNumbersIsBuiltTheWaySpringBuildsAScannedComponent() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class));
            context.register(DocumentNumbers.class);
            context.refresh();
            assertThat(context.getBean(DocumentNumbers.class)).isNotNull();
        }
    }
}
