package com.documentplatform.database.spring;

import org.junit.jupiter.api.Test;
import org.springframework.boot.diagnostics.FailureAnalyzer;
import org.springframework.core.io.support.SpringFactoriesLoader;

import java.lang.reflect.Modifier;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The failure analyzer is package-private; Spring Boot still creates it from {@code spring.factories}. */
class FailureAnalyzerRegistrationTest {

    @Test
    void springBootCreatesThePackagePrivateFailureAnalyzer() {
        List<FailureAnalyzer> all = SpringFactoriesLoader.forDefaultResourceLocation(getClass().getClassLoader())
                .load(FailureAnalyzer.class, null, (type, name, failure) -> { });
        assertTrue(all.stream().anyMatch(a -> a instanceof DatabaseFailureAnalyzer), all.toString());
    }

    /** Wiring only, not for apps. */
    @Test
    void theWiringTypesAreNotPublic() {
        for (Class<?> c : List.<Class<?>>of(DatabaseFailureAnalyzer.class, DatabasePools.class)) {
            assertFalse(Modifier.isPublic(c.getModifiers()), c.getName());
        }
    }
}
