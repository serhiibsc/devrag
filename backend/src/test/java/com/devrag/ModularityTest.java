package com.devrag;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

class ModularityTest {

    @Test
    void verifyModuleBoundaries() {
        ApplicationModules.of(DevRagApplication.class).verify();
    }
}
