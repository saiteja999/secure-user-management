# 06 — OAuth2 Social Login (Google & GitHub)

## What is OAuth2?

**OAuth 2.0** is an **authorization framework** that allows a third-party application to obtain limited access to an HTTP service. In simpler terms, it lets users **log in to your app using their Google/GitHub/Facebook account** without sharing their password with you.

### The Analogy

Imagine you're at a hotel and you want room service. Instead of giving the waiter the master key to your house, you give them a **temporary room key** that only works for the minibar. That's OAuth2 — it provides limited, temporary access.

### Why OAuth2?

Without OAuth2:
```
User: "Here's my Google password so you can check my email"
Your App: *stores Google password* (TERRIBLE idea)
```

With OAuth2:
```
User: "Let me log in to Google directly"
Google: "This app wants to see your email and name. Allow?"
User: "Yes"
Google: "Here's a temporary token for this app"
Your App: *uses token to get email and name* (SAFE)
```

---

## The OAuth2 Authorization Code Flow

Our application uses the **Authorization Code flow** — the most secure and common flow for server-side applications.

```
┌──────────┐                ┌──────────────┐              ┌──────────┐
│  Browser  │                │  Your Spring  │              │  Google   │
│  (User)   │                │  Boot App     │              │  (OAuth2  │
│           │                │               │              │  Provider)│
└─────┬─────┘                └──────┬────────┘              └─────┬────┘
      │                             │                             │
      │ 1. Click "Login with Google"│                             │
      │────────────────────────────►│                             │
      │                             │                             │
      │ 2. Redirect to Google       │                             │
      │◄────────────────────────────│                             │
      │                             │                             │
      │ 3. User goes to Google      │                             │
      │─────────────────────────────────────────────────────────►│
      │                             │                             │
      │ 4. Google shows consent     │                             │
      │◄─────────────────────────────────────────────────────────│
      │                             │                             │
      │ 5. User approves            │                             │
      │─────────────────────────────────────────────────────────►│
      │                             │                             │
      │ 6. Google redirects back    │                             │
      │   with authorization code   │                             │
      │────────────────────────────►│                             │
      │                             │                             │
      │                             │ 7. Exchange code for token  │
      │                             │────────────────────────────►│
      │                             │                             │
      │                             │ 8. Google returns           │
      │                             │    access token + user info │
      │                             │◄────────────────────────────│
      │                             │                             │
      │                             │ 9. Create/find user in DB   │
      │                             │   Generate JWT              │
      │                             │                             │
      │ 10. Redirect with JWT       │                             │
      │◄────────────────────────────│                             │
      │                             │                             │
```

### Step-by-Step Explanation:

1. **User clicks "Login with Google"** — The browser hits `GET /oauth2/authorization/google` on your Spring Boot app.

2. **Spring redirects to Google** — Spring Security automatically builds the Google authorization URL:
   ```
   https://accounts.google.com/o/oauth2/v2/auth
     ?client_id=YOUR_CLIENT_ID
     &redirect_uri=http://localhost:8080/login/oauth2/code/google
     &scope=email+profile
     &response_type=code
     &state=random-csrf-token
   ```

3. **User sees Google's login page** — They enter their Google email and password (on Google's servers, not yours).

4. **Google shows a consent screen** — "This application wants to access your email and profile. Allow?"

5. **User clicks Allow** — Google has confirmed the user's identity.

6. **Google redirects back** with an **authorization code**:
   ```
   http://localhost:8080/login/oauth2/code/google?code=4/0AfJohX...&state=random-csrf-token
   ```

7. **Spring Boot exchanges the code for tokens** — A server-to-server request (the user never sees this):
   ```
   POST https://oauth2.googleapis.com/token
   {
     "code": "4/0AfJohX...",
     "client_id": "YOUR_CLIENT_ID",
     "client_secret": "YOUR_CLIENT_SECRET",
     "redirect_uri": "http://localhost:8080/login/oauth2/code/google",
     "grant_type": "authorization_code"
   }
   ```

8. **Google responds** with an access token and user information (email, name, profile picture).

9. **Our `OAuth2AuthenticationSuccessHandler` fires** — We create/find the user in our database and generate a JWT.

10. **We redirect the user** to the frontend with the JWT in the URL.

---

## Configuration in Spring Boot

### application.yml

```yaml
spring:
  security:
    oauth2:
      client:
        registration:
          google:
            client-id: ${GOOGLE_CLIENT_ID:your-google-client-id}
            client-secret: ${GOOGLE_CLIENT_SECRET:your-google-client-secret}
            scope: email,profile
          github:
            client-id: ${GITHUB_CLIENT_ID:your-github-client-id}
            client-secret: ${GITHUB_CLIENT_SECRET:your-github-client-secret}
            scope: user:email,read:user
```

### Getting Client Credentials

**Google:**
1. Go to [Google Cloud Console](https://console.cloud.google.com/)
2. Create a project → APIs & Services → Credentials → Create OAuth Client ID
3. Application type: Web Application
4. Authorized redirect URI: `http://localhost:8080/login/oauth2/code/google`
5. Copy the Client ID and Client Secret

**GitHub:**
1. Go to GitHub → Settings → Developer Settings → OAuth Apps → New OAuth App
2. Homepage URL: `http://localhost:8080`
3. Authorization callback URL: `http://localhost:8080/login/oauth2/code/github`
4. Copy the Client ID and Client Secret

### SecurityConfig

```java
// SecurityConfig.java
http.oauth2Login(oauth2 -> oauth2
    .successHandler(oAuth2SuccessHandler)  // Our custom handler
);
```

That's it! Spring Boot auto-configures everything else based on the `application.yml` properties.

---

## Our OAuth2 Success Handler

When OAuth2 login succeeds, Spring Security calls our custom handler:

```java
@Component
@RequiredArgsConstructor
public class OAuth2AuthenticationSuccessHandler extends SimpleUrlAuthenticationSuccessHandler {

    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final JwtUtils jwtUtils;
    private final RefreshTokenService refreshTokenService;

    @Override
    public void onAuthenticationSuccess(
            HttpServletRequest request,
            HttpServletResponse response,
            Authentication authentication
    ) throws IOException {

        // 1. Extract user info from the OAuth2 response
        OAuth2AuthenticationToken oauthToken = (OAuth2AuthenticationToken) authentication;
        OAuth2User oAuth2User = oauthToken.getPrincipal();
        Map<String, Object> attributes = oAuth2User.getAttributes();

        String email = (String) attributes.get("email");
        String name = (String) attributes.getOrDefault("name", "");

        // 2. Determine the OAuth2 provider (Google vs GitHub)
        String registrationId = oauthToken.getAuthorizedClientRegistrationId();
        AuthProvider provider = registrationId.equalsIgnoreCase("google")
                ? AuthProvider.GOOGLE : AuthProvider.GITHUB;

        // 3. Find existing user or create a new one
        User user = userRepository.findByEmail(email).orElseGet(() -> {
            Role defaultRole = roleRepository.findByName(RoleName.ROLE_USER)
                    .orElseThrow(() -> new RuntimeException("Default role not found"));

            User newUser = User.builder()
                    .firstName(nameParts[0])
                    .lastName(nameParts.length > 1 ? nameParts[1] : "")
                    .email(email)
                    .provider(provider)
                    .roles(Set.of(defaultRole))
                    .build();
            return userRepository.save(newUser);
        });

        // 4. Generate JWT and refresh token
        UserDetailsImpl userDetails = UserDetailsImpl.build(user);
        UsernamePasswordAuthenticationToken authToken =
                new UsernamePasswordAuthenticationToken(userDetails, null, userDetails.getAuthorities());

        String accessToken = jwtUtils.generateAccessToken(authToken);
        String refreshToken = refreshTokenService.createRefreshToken(user.getId()).getToken();

        // 5. Redirect to frontend with tokens
        String targetUrl = redirectUri + "?token=" + accessToken + "&refreshToken=" + refreshToken;
        getRedirectStrategy().sendRedirect(request, response, targetUrl);
    }
}
```

### What's happening here:

1. **Extract user info**: Google/GitHub provides the user's email and name in the OAuth2 attributes.

2. **Determine provider**: We check `getAuthorizedClientRegistrationId()` to know if the user logged in via Google or GitHub.

3. **Find or create user**: If the email exists in our database, we use that user. If not, we create a new user with `ROLE_USER` and mark their `provider` as GOOGLE or GITHUB.

4. **Generate tokens**: We create the same JWT and refresh token as we would for a regular login.

5. **Redirect**: We redirect the user to the frontend with the tokens in the URL. The frontend JavaScript reads them and stores them.

### Important: No password for OAuth2 users

Notice that OAuth2 users have a **null password**. They authenticate through Google/GitHub, so there's no password to store. The `provider` field on the `User` entity distinguishes local users from OAuth2 users.

```java
// User entity
@Enumerated(EnumType.STRING)
@Builder.Default
private AuthProvider provider = AuthProvider.LOCAL;  // LOCAL, GOOGLE, or GITHUB
```

---

## How Google vs. GitHub Differ

### User Attributes from Google

```json
{
    "sub": "110248495921238986420",
    "name": "John Doe",
    "given_name": "John",
    "family_name": "Doe",
    "picture": "https://lh3.googleusercontent.com/...",
    "email": "john@gmail.com",
    "email_verified": true,
    "locale": "en"
}
```

### User Attributes from GitHub

```json
{
    "login": "johndoe",
    "id": 12345678,
    "avatar_url": "https://avatars.githubusercontent.com/...",
    "name": "John Doe",
    "email": "john@gmail.com",
    "bio": "Software Engineer"
}
```

Key differences:
- Google uses `sub` as the unique ID; GitHub uses `id`
- Google provides `given_name` and `family_name`; GitHub only provides `name`
- GitHub email might be null if the user hasn't made their email public (that's why we request the `user:email` scope)

---

## The OAuth2 Flow in Spring Security's Filter Chain

Spring Boot auto-configures several filters for OAuth2:

```
Request: GET /oauth2/authorization/google
    │
    ▼
[OAuth2AuthorizationRequestRedirectFilter]
    "This URL matches /oauth2/authorization/{registrationId}"
    "Building Google authorization URL..."
    "Redirecting to https://accounts.google.com/..."
    │
    ▼
User authenticates on Google...
    │
    ▼
Request: GET /login/oauth2/code/google?code=xxx&state=yyy
    │
    ▼
[OAuth2LoginAuthenticationFilter]
    "This URL matches /login/oauth2/code/{registrationId}"
    "Exchanging code for token with Google..."
    "Got user info: {email: john@gmail.com, name: John Doe}"
    "Authentication successful!"
    │
    ▼
[OAuth2AuthenticationSuccessHandler] ← OUR HANDLER
    "Find or create user in database"
    "Generate JWT"
    "Redirect to frontend with tokens"
```

---

## The AuthProvider Enum

We track how each user registered:

```java
public enum AuthProvider {
    LOCAL,    // Registered with email + password
    GOOGLE,   // Registered via Google OAuth2
    GITHUB    // Registered via GitHub OAuth2
}
```

This is useful for:
- **Preventing password login for OAuth2 users** (they don't have a password)
- **Showing the user how they registered** in their profile
- **Handling account linking** (what if someone registers with email, then tries Google with the same email?)

---

## Security Considerations for OAuth2

### 1. State Parameter (CSRF Protection)

The `state` parameter in the OAuth2 flow is a **CSRF token**. Spring Security generates a random value, sends it to Google, and verifies it when Google redirects back. This prevents an attacker from initiating an OAuth2 flow and tricking a user into completing it.

### 2. Token in URL (Security Risk)

In our implementation, we pass the JWT in the redirect URL:
```
http://localhost:3000/oauth2/redirect?token=eyJ...&refreshToken=abc123
```

This is visible in browser history, logs, and referrer headers. In production, consider:
- Using a **one-time authorization code** instead (redirect with a code, then the frontend exchanges it for tokens via a POST request)
- Using **HttpOnly cookies** to set the token

### 3. Account Linking

What happens if:
1. User registers with email `john@gmail.com` and a password
2. Later, they click "Login with Google" (which also uses `john@gmail.com`)

In our implementation, we find the existing user and don't create a new one. But we should ideally check the `provider` field and either:
- Link the accounts (allow both login methods)
- Reject the OAuth2 login (tell the user to use their password)

### 4. Scope Minimization

Only request the scopes you actually need:
```yaml
google:
  scope: email,profile    # We need email and name, nothing more
github:
  scope: user:email,read:user   # Email + basic profile
```

Don't request `write` permissions or access to repositories unless needed.

---

## Common Interview Questions

**Q: What is the difference between OAuth2 and OpenID Connect?**
A: OAuth2 is an **authorization** framework — it's about what an app can access. OpenID Connect (OIDC) is built on top of OAuth2 and adds **authentication** — it provides an ID token that proves the user's identity. Google login actually uses OIDC under the hood.

**Q: Why use Authorization Code flow instead of Implicit flow?**
A: The Authorization Code flow exchanges a code for tokens in a **server-to-server** request. The client secret never reaches the browser. The Implicit flow returned tokens directly in the URL, which is less secure. The Implicit flow is now deprecated.

**Q: How does Spring Boot know how to talk to Google?**
A: Spring Boot has **built-in** OAuth2 provider configurations for Google, GitHub, Facebook, and Okta in `CommonOAuth2Provider`. When you set `spring.security.oauth2.client.registration.google`, it automatically configures the authorization URL, token URL, user info URL, etc. You only need to provide the client ID and secret.

**Q: What happens if the user denies the consent screen?**
A: Google redirects back with an `error` parameter instead of a `code`. Spring Security catches this and calls the configured failure handler (by default, redirects to `/login?error`).

---

## Files in This Project Related to This Chapter

| File | Purpose |
|------|---------|
| `config/OAuth2AuthenticationSuccessHandler.java` | Handles successful OAuth2 login, creates user, generates JWT |
| `config/SecurityConfig.java` | Enables OAuth2 login with `.oauth2Login()` |
| `enums/AuthProvider.java` | Enum for LOCAL, GOOGLE, GITHUB |
| `entity/User.java` | Has `provider` and `providerId` fields |
| `application.yml` | Google and GitHub client credentials |

---

*Previous: [05 — Security Filter Chain](./05-Security-Filter-Chain.md) | Next: [07 — Refresh Tokens](./07-Refresh-Tokens.md)*
