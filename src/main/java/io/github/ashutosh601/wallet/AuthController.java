package io.github.ashutosh601.wallet;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AuthService auth;private final LoginRateLimiter rateLimiter;
    public AuthController(AuthService auth,LoginRateLimiter rateLimiter){this.auth=auth;this.rateLimiter=rateLimiter;}
    @PostMapping("/register") @ResponseStatus(HttpStatus.CREATED)
    public AuthService.AuthResponse register(@Valid @RequestBody RegisterBody body){
        return auth.register(new AuthService.RegisterRequest(body.displayName(),body.email(),body.password()));
    }
    @PostMapping("/login")
    public AuthService.AuthResponse login(@Valid @RequestBody LoginBody body,HttpServletRequest request){
        String client=request.getRemoteAddr()==null?"unknown":request.getRemoteAddr();
        if(!rateLimiter.allow(client))throw new LoginRateLimitedException();
        return auth.login(body.email(),body.password());
    }
    public record RegisterBody(@NotBlank @Size(max=160)String displayName,@NotBlank @Email @Size(max=254)String email,
                               @NotBlank @Size(min=12,max=72)String password) { }
    public record LoginBody(@NotBlank @Email String email,@NotBlank String password) { }
    public static class LoginRateLimitedException extends RuntimeException {public LoginRateLimitedException(){super("Too many login attempts");}}
}
