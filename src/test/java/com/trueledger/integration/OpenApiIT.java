package com.trueledger.integration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** The OpenAPI spec and Swagger UI are reachable without a token, and describe the real API. */
@AutoConfigureMockMvc
class OpenApiIT extends AbstractIntegrationTest {

    @Autowired MockMvcTester mvc;

    @Test
    void specIsPublicAndListsTheMoneyEndpointsAndTheBearerScheme() {
        var spec = mvc.get().uri("/v3/api-docs").exchange();

        assertThat(spec).hasStatusOk();
        assertThat(spec).bodyJson().extractingPath("$.paths['/api/v1/transfers'].post").isNotNull();
        assertThat(spec).bodyJson().extractingPath("$.paths['/api/v1/transactions/{id}/reversals'].post").isNotNull();
        assertThat(spec).bodyJson().extractingPath("$.components.securitySchemes.bearer.scheme").isEqualTo("bearer");
    }

    @Test
    void swaggerUiIsPublic() {
        assertThat(mvc.get().uri("/swagger-ui/index.html")).hasStatusOk();
    }

    @Test
    void docsDoNotOpenTheApiItself() {
        assertThat(mvc.get().uri("/api/v1/accounts/00000000-0000-0000-0000-000000000000"))
                .hasStatus(HttpStatus.UNAUTHORIZED);
    }
}
