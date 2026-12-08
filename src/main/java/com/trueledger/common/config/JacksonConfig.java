package com.trueledger.common.config;

import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.type.LogicalType;

/**
 * Strict JSON input.
 *
 * <p>By default Jackson silently turns a JSON number or boolean into a String field:
 * {@code {"amount": 500.5}} becomes {@code "500.5"}. For money that is dangerous: the client
 * may have computed the number in binary floating point ({@code 0.1 + 0.2 = 0.30000000000000004}).
 * We require amounts as JSON strings, so every number/boolean to String coercion fails, and
 * the client gets 400 MALFORMED_REQUEST naming the field.
 *
 * <p>Customizes Spring Boot's auto-configured JsonMapper rather than replacing it, so all
 * other Boot defaults (java.time support, ProblemDetail mixin, ...) are kept.
 */
@Configuration(proxyBeanMethods = false)
public class JacksonConfig {

    @Bean
    JsonMapperBuilderCustomizer rejectScalarToStringCoercion() {
        return builder -> builder.withCoercionConfig(LogicalType.Textual, cfg -> cfg
                .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail));
    }
}
