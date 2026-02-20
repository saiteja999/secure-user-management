# 03 — JWT Token Security

## What is JWT?

**JWT** stands for **JSON Web Token** (pronounced "jot"). It's an open standard (RFC 7519) for securely transmitting information between parties as a JSON object. The information can be verified and trusted because it is **digitally signed**.

Think of a JWT like a **tamper-proof wristband at a music festival**. Once you get the wristband at the gate (login), you can access different stages (endpoints) without going back to the gate. The wristband is encoded with your ticket type (authorities), and if anyone tries to alter it, the security team (server) can tell because the seal is broken (signature is invalid).

---

## Why JWT? (The Problem It Solves)

In traditional web apps, when you log in, the server creates a **session** — a record stored on the server that remembers who you are. Your browser gets a **session cookie** that contains a reference to that record.

The problem:

```
Session-Based Architecture:

Client ──cookie──► Server 1 (has session) ✓
Client ──cookie──► Server 2 (no session)  ✗  ← PROBLEM!
```

In a distributed system (multiple servers behind a load balancer), sessions don't scale easily. You need **sticky sessions** or a **shared session store** (like Redis).

JWT solves this:

```
JWT-Based Architecture:

Client ──JWT──► Server 1 (validates token) ✓
Client ──JWT──► Server 2 (validates token) ✓
Client ──JWT──► Server 3 (validates token) ✓
```

Every server can independently verify the JWT because the **verification key** is shared, and the **user's data is inside the token itself**. No server-side session storage needed.

---

## JWT Structure

A JWT has three parts, separated by dots:

```
eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJhZG1pbkBleGFtcGxlLmNvbSIsInJvbGVzIjoiUk9MRV9BRE1JTiIsInVzZXJJZCI6MSwiaWF0IjoxNzA5MTM4MDAwLCJleHAiOjE3MDkxMzg5MDB9.abc123signature
└─────── Header ───────┘└──────────────────────────── Payload ──────────────────────────────────────────────────────────────┘└── Signature ──┘
```

### Part 1: Header

```json
{
    "alg": "HS256",
    "typ": "JWT"
}
```

- `alg` — The signing algorithm. We use **HMAC-SHA256** (symmetric key).
- `typ` — Token type, always "JWT".

This JSON is **Base64Url encoded** to form the first part.

### Part 2: Payload (Claims)

```json
{
    "sub": "admin@example.com",
    "roles": "ROLE_ADMIN,READ_USERS,CREATE_USERS,UPDATE_USERS,DELETE_USERS",
    "userId": 1,
    "iat": 1709138000,
    "exp": 1709138900
}
```

Claims are statements about the user:
- `sub` (subject) — The user's email (identifier)
- `roles` — Custom claim with the user's authorities
- `userId` — Custom claim with the database ID
- `iat` (issued at) — When the token was created (Unix timestamp)
- `exp` (expiration) — When the token expires (Unix timestamp)

**Important**: The payload is **Base64Url encoded, NOT encrypted**. Anyone can decode it and read the contents. Never put sensitive data (passwords, credit card numbers) in a JWT.

### Part 3: Signature

```
HMAC-SHA256(
    base64UrlEncode(header) + "." + base64UrlEncode(payload),
    secret_key
)
```

The signature is created by:
1. Taking the encoded header and payload
2. Signing them with the secret key using the specified algorithm

This ensures that:
- The token hasn't been **tampered with** (integrity)
- The token was created by **someone who has the secret key** (authenticity)

If anyone changes a single character in the header or payload, the signature won't match, and the token will be rejected.

---

## JWT Generation in Our Project

```java
// JwtUtils.java
public String generateTokenFromEmail(String email, UserDetailsImpl userDetails) {
    String authorities = userDetails.getAuthorities().stream()
            .map(GrantedAuthority::getAuthority)
            .collect(Collectors.joining(","));

    return Jwts.builder()
            .subject(email)                                          // sub claim
            .claim("roles", authorities)                             // custom claim
            .claim("userId", userDetails.getId())                    // custom claim
            .issuedAt(new Date())                                    // iat claim
            .expiration(new Date(System.currentTimeMillis() + jwtExpirationMs))  // exp claim
            .signWith(getSigningKey())                               // sign with HMAC key
            .compact();                                              // build the string
}
```

The `getSigningKey()` method:

```java
private SecretKey getSigningKey() {
    byte[] keyBytes = Decoders.BASE64.decode(jwtSecret);  // decode Base64 secret from config
    return Keys.hmacShaKeyFor(keyBytes);                   // create HMAC key
}
```

The secret key comes from `application.yml`:

```yaml
app:
  jwt:
    secret: dGhpcyBpcyBhIHZlcnkgc2VjdXJlIGtleSBmb3Igand0IHRva2VuIGdlbmVyYXRpb24gMTIzNDU2Nzg5MA==
    expiration-ms: 900000  # 15 minutes
```

**In production**, this secret should be at least 256 bits (32 bytes) of cryptographically random data, stored in an environment variable or secrets manager — never hardcoded.

---

## JWT Validation in Our Project

```java
// JwtUtils.java
public boolean validateToken(String token) {
    try {
        Jwts.parser()
                .verifyWith(getSigningKey())   // set the verification key
                .build()
                .parseSignedClaims(token);     // parse and verify
        return true;
    } catch (MalformedJwtException e) {
        logger.error("Invalid JWT token: {}", e.getMessage());
    } catch (ExpiredJwtException e) {
        logger.error("JWT token is expired: {}", e.getMessage());
    } catch (UnsupportedJwtException e) {
        logger.error("JWT token is unsupported: {}", e.getMessage());
    } catch (IllegalArgumentException e) {
        logger.error("JWT claims string is empty: {}", e.getMessage());
    }
    return false;
}
```

When the JJWT library parses a token, it:

1. **Decodes** the header and payload from Base64Url
2. **Recomputes** the signature using the provided key
3. **Compares** the computed signature with the token's signature
4. **Checks expiration** — if `exp` is in the past, throws `ExpiredJwtException`
5. If everything passes, returns the claims

### What each exception means:

| Exception | Meaning |
|-----------|---------|
| `MalformedJwtException` | The token string is not a valid JWT format |
| `ExpiredJwtException` | The `exp` claim is in the past |
| `UnsupportedJwtException` | The token uses an unsupported algorithm |
| `IllegalArgumentException` | The token string is null or empty |
| `SecurityException` | The signature verification failed (tampered token) |

---

## Extracting Data from the Token

```java
public String getEmailFromToken(String token) {
    return Jwts.parser()
            .verifyWith(getSigningKey())
            .build()
            .parseSignedClaims(token)
            .getPayload()
            .getSubject();       // returns the "sub" claim → email
}
```

We only extract the email because we then load the full user from the database. This ensures we always have the **latest** user data (roles might have changed since the token was issued).

---

## The JWT Authentication Filter

This is where JWT meets Spring Security. Our `JwtAuthenticationFilter` extends `OncePerRequestFilter`:

```java
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        try {
            // 1. Extract JWT from the Authorization header
            String jwt = extractJwtFromRequest(request);

            // 2. Validate the token
            if (jwt != null && jwtUtils.validateToken(jwt)) {
                // 3. Get the email from the token
                String email = jwtUtils.getEmailFromToken(jwt);

                // 4. Load full user details from database
                UserDetails userDetails = userDetailsService.loadUserByUsername(email);

                // 5. Create an authenticated token
                UsernamePasswordAuthenticationToken authentication =
                        new UsernamePasswordAuthenticationToken(
                                userDetails,
                                null,                        // no credentials needed
                                userDetails.getAuthorities() // roles + permissions
                        );

                // 6. Set it in the SecurityContext
                SecurityContextHolder.getContext().setAuthentication(authentication);
            }
        } catch (Exception e) {
            logger.error("Cannot set user authentication: {}", e.getMessage());
        }

        // 7. Continue the filter chain
        filterChain.doFilter(request, response);
    }
}
```

### Why `OncePerRequestFilter`?

In Spring, a filter might be invoked multiple times for a single request (e.g., due to request dispatching). `OncePerRequestFilter` guarantees our JWT validation logic runs **exactly once per request**.

### How the JWT is Extracted

```java
private String extractJwtFromRequest(HttpServletRequest request) {
    String bearerToken = request.getHeader("Authorization");
    if (StringUtils.hasText(bearerToken) && bearerToken.startsWith("Bearer ")) {
        return bearerToken.substring(7);  // strip "Bearer " prefix
    }
    return null;
}
```

The `Authorization` header format follows the **Bearer token scheme** (RFC 6750):

```
Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOi...
```

---

## Token Expiration Strategy

Our configuration:

```yaml
app:
  jwt:
    expiration-ms: 900000        # Access token: 15 minutes
    refresh-expiration-ms: 604800000  # Refresh token: 7 days
```

### Why 15 minutes for access tokens?

Short-lived access tokens are a security best practice. If a token is stolen:
- **15-minute token**: The attacker has a 15-minute window.
- **24-hour token**: The attacker has 24 hours.
- **Never-expiring token**: The attacker has forever.

But 15 minutes is too short for user experience — you don't want users to log in every 15 minutes. That's where **refresh tokens** come in (covered in Chapter 07).

---

## HMAC vs. RSA Signing

Our project uses **HMAC-SHA256** (symmetric):
- One key for both signing and verification
- Simpler — good for monolithic apps
- The same secret must be on every server

Alternative: **RSA** (asymmetric):
- Private key signs, public key verifies
- Better for microservices — only the auth service needs the private key
- Other services only need the public key (which can be shared safely)

```
HMAC (Symmetric):
Auth Server ──secret key──► signs JWT
API Server  ──secret key──► verifies JWT
                ↑ same key

RSA (Asymmetric):
Auth Server ──private key──► signs JWT
API Server  ──public key───► verifies JWT
                ↑ different keys
```

For a single Spring Boot app, HMAC is perfectly fine. For microservices, consider RSA.

---

## Security Considerations

### 1. Never Store JWTs in localStorage

`localStorage` is accessible via JavaScript, making it vulnerable to **XSS (Cross-Site Scripting)** attacks. If an attacker injects malicious JavaScript, they can steal the token.

Better options:
- **HttpOnly cookies** — JavaScript can't access them
- **In-memory** (JavaScript variable) — Lost on page refresh, but secure
- **SessionStorage** — Cleared when the tab is closed

### 2. Always Use HTTPS

JWTs are sent in every request header. If you're using HTTP, anyone on the network can sniff the token.

### 3. Keep Payloads Small

Every request sends the entire JWT. Large tokens increase bandwidth usage and latency. Only include necessary claims.

### 4. Implement Token Revocation

JWTs are **stateless** — the server can't invalidate them before they expire. Strategies:
- **Short expiration** + refresh tokens (our approach)
- **Token blacklist** — Store revoked token IDs (requires server-side state)
- **Token versioning** — Track a version number per user; increment to invalidate all tokens

### 5. Validate Everything

Always verify:
- Signature (automatic with JJWT)
- Expiration (automatic with JJWT)
- Issuer (`iss` claim) — optional but recommended
- Audience (`aud` claim) — optional but recommended

---

## Debugging JWTs

You can decode any JWT at [jwt.io](https://jwt.io). Paste the token string and it shows you the header, payload, and verifies the signature (if you enter the secret).

You can also decode in code:

```java
// Split the token and decode the payload (no verification)
String[] parts = token.split("\\.");
String payload = new String(Base64.getUrlDecoder().decode(parts[1]));
System.out.println(payload);
// {"sub":"admin@example.com","roles":"ROLE_ADMIN,...","userId":1,"iat":...,"exp":...}
```

---

## The JJWT Library

We use **JJWT** (Java JWT) version 0.12.5. It consists of three artifacts:

| Artifact | Purpose | Scope |
|----------|---------|-------|
| `jjwt-api` | Public API (interfaces, builders) | compile |
| `jjwt-impl` | Implementation | runtime |
| `jjwt-jackson` | JSON serialization with Jackson | runtime |

The `impl` and `jackson` dependencies are `runtime` scope because you only need the `api` dependency for your code to compile. The implementations are loaded at runtime via Java's `ServiceLoader` mechanism.

---

## Common Interview Questions

**Q: What happens if someone modifies the payload of a JWT?**
A: The signature will no longer match. When the server recomputes the signature using the original header + modified payload + secret key, it produces a different value than the one in the token. The token is rejected.

**Q: Can you "log out" a user with JWT?**
A: Not directly, because JWTs are stateless. The server doesn't track issued tokens. Strategies include: using short expiration times with refresh tokens (our approach), maintaining a blacklist of revoked tokens, or changing the signing key (which invalidates ALL tokens).

**Q: What's the difference between encoding, encryption, and signing?**
A: **Encoding** (Base64Url) is a format conversion — anyone can decode it. **Encryption** makes data unreadable without a key. **Signing** creates a verifiable fingerprint. JWT payloads are encoded (not encrypted) and signed.

**Q: Why not encrypt the JWT?**
A: For most use cases, signing is sufficient. The server only needs to verify that the token hasn't been tampered with and was issued by a trusted party. If you need to hide the payload, use JWE (JSON Web Encryption) instead of JWS (JSON Web Signature).

---

## Files in This Project Related to This Chapter

| File | Purpose |
|------|---------|
| `util/JwtUtils.java` | JWT generation, validation, email extraction |
| `filter/JwtAuthenticationFilter.java` | Extracts JWT from requests, validates, sets SecurityContext |
| `config/SecurityConfig.java` | Registers the JWT filter before `UsernamePasswordAuthenticationFilter` |
| `service/AuthService.java` | Calls `jwtUtils.generateAccessToken()` on login/register |

---

*Previous: [02 — Authentication Deep Dive](./02-Authentication-Deep-Dive.md) | Next: [04 — Authorization and RBAC](./04-Authorization-and-RBAC.md)*
