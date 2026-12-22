package com.tomato.live.common;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.auth.Actor;
import com.tomato.live.auth.ActorArgumentResolver;
import io.swagger.v3.core.jackson.ModelResolver;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.util.List;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {
    static {
        SpringDocUtils.getConfig().addRequestWrapperToIgnore(Actor.class);
    }

    private final RateLimitInterceptor rateLimit;

    public WebConfig(RateLimitInterceptor rateLimit) { this.rateLimit = rateLimit; }

    @Override
    public void addInterceptors(InterceptorRegistry registry) { registry.addInterceptor(rateLimit).addPathPatterns("/api/**"); }

    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) { resolvers.add(new ActorArgumentResolver()); }

    /** Makes the OpenAPI schemas use the same snake_case names as the real JSON. */
    @Bean
    ModelResolver modelResolver(ObjectMapper mapper) { return new ModelResolver(mapper); }

    @Bean
    OpenAPI openApi() {
        return new OpenAPI()
                .info(new Info().title("Tomato Live API").version("1.0")
                        .description("Order dispatch and live tracking. Sign in at /api/auth/login (or create test actors at "
                                + "/api/eval/actors when enabled), then press Authorize and paste the token.\n\n"
                                + "Every error has the shape `{\"error\": {\"code\", \"message\", \"details\", \"request_id\"}}`."))
                .components(new Components().addSecuritySchemes("bearer", new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearer"));
    }
}
