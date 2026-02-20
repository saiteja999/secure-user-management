package com.security.usermanagement.config;

import com.security.usermanagement.entity.Role;
import com.security.usermanagement.entity.User;
import com.security.usermanagement.enums.AuthProvider;
import com.security.usermanagement.enums.RoleName;
import com.security.usermanagement.repository.RoleRepository;
import com.security.usermanagement.repository.UserRepository;
import com.security.usermanagement.service.RefreshTokenService;
import com.security.usermanagement.util.JwtUtils;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationSuccessHandler;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.Map;
import java.util.Set;

@Component
@RequiredArgsConstructor
public class OAuth2AuthenticationSuccessHandler extends SimpleUrlAuthenticationSuccessHandler {

    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final JwtUtils jwtUtils;
    private final RefreshTokenService refreshTokenService;

    @Value("${app.oauth2.redirect-uri:http://localhost:3000/oauth2/redirect}")
    private String redirectUri;

    @Override
    public void onAuthenticationSuccess(
            HttpServletRequest request,
            HttpServletResponse response,
            Authentication authentication
    ) throws IOException {
        OAuth2AuthenticationToken oauthToken = (OAuth2AuthenticationToken) authentication;
        OAuth2User oAuth2User = oauthToken.getPrincipal();
        Map<String, Object> attributes = oAuth2User.getAttributes();

        String email = (String) attributes.get("email");
        String name = (String) attributes.getOrDefault("name", "");
        String[] nameParts = name.split(" ", 2);

        String registrationId = oauthToken.getAuthorizedClientRegistrationId();
        AuthProvider provider = registrationId.equalsIgnoreCase("google")
                ? AuthProvider.GOOGLE : AuthProvider.GITHUB;

        User user = userRepository.findByEmail(email).orElseGet(() -> {
            Role defaultRole = roleRepository.findByName(RoleName.ROLE_USER)
                    .orElseThrow(() -> new RuntimeException("Default role not found"));

            User newUser = User.builder()
                    .firstName(nameParts.length > 0 ? nameParts[0] : "User")
                    .lastName(nameParts.length > 1 ? nameParts[1] : "")
                    .email(email)
                    .provider(provider)
                    .providerId(String.valueOf(attributes.get("sub")))
                    .roles(Set.of(defaultRole))
                    .build();
            return userRepository.save(newUser);
        });

        UserDetailsImpl userDetails = UserDetailsImpl.build(user);
        UsernamePasswordAuthenticationToken authToken =
                new UsernamePasswordAuthenticationToken(userDetails, null, userDetails.getAuthorities());
        SecurityContextHolder.getContext().setAuthentication(authToken);

        String accessToken = jwtUtils.generateAccessToken(authToken);
        String refreshToken = refreshTokenService.createRefreshToken(user.getId()).getToken();

        String targetUrl = redirectUri + "?token=" + accessToken + "&refreshToken=" + refreshToken;
        getRedirectStrategy().sendRedirect(request, response, targetUrl);
    }
}
