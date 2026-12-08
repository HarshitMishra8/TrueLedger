package com.trueledger.common.config;

import org.springframework.context.annotation.Configuration;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.info.Info;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;

/**
 * OpenAPI metadata for Swagger UI (/swagger-ui.html). Declares the JWT bearer scheme so the
 * "Authorize" button works: paste the accessToken from POST /api/v1/auth/login.
 */
@Configuration
@OpenAPIDefinition(
        info = @Info(title = "TrueLedger API", version = "v1",
                description = "Double-entry ledger: accounts, deposits, withdrawals, transfers, reversals, "
                        + "reconciliation. Amounts are strings with at most 2 decimals (\"500.00\"). "
                        + "Money-moving POSTs require an Idempotency-Key header."),
        security = @SecurityRequirement(name = "bearer"))
@SecurityScheme(name = "bearer", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT")
public class OpenApiConfig {
}
