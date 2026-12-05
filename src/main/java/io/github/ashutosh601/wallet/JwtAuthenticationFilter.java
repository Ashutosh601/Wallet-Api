package io.github.ashutosh601.wallet;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

public class JwtAuthenticationFilter extends OncePerRequestFilter {
    private final TokenService tokens;
    public JwtAuthenticationFilter(TokenService tokens){this.tokens=tokens;}
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)throws ServletException,IOException{
        String header=request.getHeader("Authorization");
        if(header!=null&&header.startsWith("Bearer ")){
            try{
                AppPrincipal principal=tokens.verify(header.substring(7));
                var authentication=new UsernamePasswordAuthenticationToken(principal,null,
                        List.of(new SimpleGrantedAuthority("ROLE_"+principal.role())));
                SecurityContextHolder.getContext().setAuthentication(authentication);
            }catch(TokenService.InvalidTokenException invalid){
                response.sendError(HttpServletResponse.SC_UNAUTHORIZED,"Invalid or expired bearer token");return;
            }
        }
        chain.doFilter(request,response);
    }
}
