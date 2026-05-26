package com.devrag;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class DevRagApplication {

    public static void main(String[] args) {
        SpringApplication.run(DevRagApplication.class, args);
    }
}
