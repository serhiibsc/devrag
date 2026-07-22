package com.devrag;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class DevRagApplication {

    public static void main(String[] args) {
        // Pre-run() so the JVM-global Reactor switch takes effect before any scheduler.
        ContextPropagation.enable();
        SpringApplication.run(DevRagApplication.class, args);
    }
}
