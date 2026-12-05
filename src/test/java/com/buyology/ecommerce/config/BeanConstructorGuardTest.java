package com.buyology.ecommerce.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every class Spring finds by component scan must have a constructor Spring can choose.
 *
 * <p>Spring uses a class's only constructor, or the one marked {@code @Autowired}. With two or more
 * constructors and none marked, it falls back to a no-argument constructor, and without one the
 * application does not start. The unit tests build such classes with {@code new}, so they pass while
 * production cannot start: release 3f4b982 failed its deploy twice on CatalogueVersionController.
 * This test applies Spring's rule to every scanned class instead of starting the whole application.
 */
class BeanConstructorGuardTest {

    @Test
    void everyScannedClassHasAConstructorSpringCanChoose() throws ClassNotFoundException {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(true);
        List<String> problems = new ArrayList<>();
        int scanned = 0;
        for (BeanDefinition candidate : scanner.findCandidateComponents("com.buyology.ecommerce")) {
            Class<?> type = Class.forName(candidate.getBeanClassName(), false, getClass().getClassLoader());
            scanned++;
            Constructor<?>[] constructors = type.getDeclaredConstructors();
            if (constructors.length <= 1) continue;
            boolean marked = false;
            boolean noArgs = false;
            for (Constructor<?> c : constructors) {
                if (c.isAnnotationPresent(Autowired.class)) marked = true;
                if (c.getParameterCount() == 0) noArgs = true;
            }
            if (!marked && !noArgs) {
                problems.add(type.getName() + " has " + constructors.length
                        + " constructors and none is @Autowired");
            }
        }
        assertTrue(scanned > 100, "the scan found only " + scanned + " classes; is the package right?");
        assertEquals(List.of(), problems, "Spring cannot choose a constructor for these classes");
    }
}
