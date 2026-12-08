package com.airecharge.config;

import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class DatabaseMappingConfig {
    @Bean
    HibernatePropertiesCustomizer mysqlUuidMapping(DataSourceProperties datasource) {
        return properties -> {
            // Order queries search the hyphenated UUID text. PostgreSQL keeps its native UUID type.
            if (datasource.determineUrl().startsWith("jdbc:mysql:")) {
                properties.put("hibernate.type.preferred_uuid_jdbc_type", "CHAR");
            }
        };
    }
}
