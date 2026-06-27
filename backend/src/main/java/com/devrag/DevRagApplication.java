package com.devrag;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class DevRagApplication {

    public static void main(String[] args) {
        // Reactor ThreadLocal propagation is a JVM-global switch that must be enabled before any
        // scheduler runs, so it happens here (pre-run) rather than in a @Configuration bean.
        ContextPropagation.enable();
        SpringApplication.run(DevRagApplication.class, args);
    }
}
