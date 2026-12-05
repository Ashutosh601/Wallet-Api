package io.github.ashutosh601.wallet;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.http.HttpMethod;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableMethodSecurity
public class SecurityConfiguration {
    @Bean PasswordEncoder passwordEncoder(){return new BCryptPasswordEncoder(12);}
    @Bean SecurityFilterChain securityFilterChain(HttpSecurity http,TokenService tokens)throws Exception{
        http.csrf(csrf->csrf.disable())
                .sessionManagement(session->session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth->auth
                        .requestMatchers("/api/auth/register","/api/auth/login","/api/webhooks/mock-payments").permitAll()
                        .requestMatchers("/v3/api-docs/**","/swagger-ui/**","/swagger-ui.html","/actuator/health").permitAll()
                        .requestMatchers("/actuator/**").hasRole("ADMIN")
                        .requestMatchers("/api/reconciliations/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST,"/api/customers").hasRole("ADMIN")
                        .anyRequest().authenticated())
                .httpBasic(basic->basic.disable()).formLogin(form->form.disable())
                .exceptionHandling(ex->ex.authenticationEntryPoint((request,response,error)->response.sendError(401))
                        .accessDeniedHandler((request,response,error)->response.sendError(403)))
                .addFilterBefore(new JwtAuthenticationFilter(tokens),UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
}
