package io.github.ashutosh601.wallet;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfiguration {
    @Bean OpenAPI walletApi(){return new OpenAPI().info(new Info().title("Wallet Billing and Reconciliation API")
            .version("1.0.0").description("Paise-denominated wallet, billing, payment and reconciliation endpoints."))
            .components(new Components().addSecuritySchemes("bearerAuth",new SecurityScheme()
                    .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")));}
}
