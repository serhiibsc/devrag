package com.devrag;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

class ModularityTest {

    private final ApplicationModules modules = ApplicationModules.of(DevRagApplication.class);

    /**
     * {@code verify()} is whole-application: it checks every detected module's allowed
     * dependencies, boundary access, and cycle-freedom in one pass (invariant 3). Covers all six
     * modules at once.
     */
    @Test
    void verifyModuleBoundaries() {
        modules.verify();
    }

    /**
     * Guards that all six modules are actually in the model — dropping an
     * {@code @ApplicationModule} package-info would silently remove that module's boundary checks
     * from {@code verify()}; this fails loudly instead.
     */
    @Test
    void allExpectedModulesAreDetected() {
        assertThat(modules.stream().map(m -> m.getIdentifier().toString()))
                .contains("api", "agent", "retrieval", "ingestion", "common", "eval");
    }
}
