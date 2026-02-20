# 07 — Refresh Tokens

## The Problem: Short-Lived Access Tokens Are Annoying

We set our JWT access token to expire in **15 minutes**. This is great for security — if a token is stolen, the damage window is small.

But it's terrible for user experience:

```
User logs in at 9:00 AM
    → Gets access token (expires 9:15 AM)

9:14 AM — User is reading a page
9:15 AM — Token expires
9:16 AM — User clicks a button → 401 Unauthorized!
           "Please log in again" 😤
```

Nobody wants to log in every 15 minutes. But we also don't want long-lived tokens (a 30-day token is a 30-day risk if stolen).

**Refresh tokens** solve this dilemma.

---

## The Solution: Two-Token Architecture

Instead of one token, we issue two:

| | Access Token | Refresh Token |
|---|---|---|
| **Purpose** | Access protected resources | Get new access tokens |
| **Lifetime** | Short (15 minutes) | Long (7 days) |
| **Sent with** | Every API request | Only the refresh endpoint |
| **Format** | JWT (self-contained) | Random UUID (opaque) |
| **Storage** | Client memory / localStorage | Client memory / secure storage |
| **Server-side state** | Stateless | Stored in database |
| **Revocable?** | No (until expiry) | Yes (delete from DB) |

### The Flow

```
INITIAL LOGIN:
──────────────
Client                          Server
  │ POST /api/auth/login          │
  │ {email, password}             │
  │──────────────────────────────►│
  │                               │ Verify credentials
  │                               │ Generate access token (JWT, 15min)
  │                               │ Generate refresh token (UUID, 7 days)
  │                               │ Store refresh token in database
  │   {accessToken, refreshToken} │
  │◄──────────────────────────────│


NORMAL API CALLS (using access token):
──────────────────────────────────────
Client                          Server
  │ GET /api/users/me             │
  │ Authorization: Bearer <JWT>   │
  │──────────────────────────────►│
  │                               │ Validate JWT → OK
  │           {user data}         │
  │◄──────────────────────────────│


WHEN ACCESS TOKEN EXPIRES (every 15 min):
─────────────────────────────────────────
Client                          Server
  │ GET /api/users/me             │
  │ Authorization: Bearer <expired JWT>
  │──────────────────────────────►│
  │                               │ Validate JWT → EXPIRED
  │         401 Unauthorized      │
  │◄──────────────────────────────│
  │                               │
  │ POST /api/auth/refresh-token  │
  │ {refreshToken: "abc-123"}     │
  │──────────────────────────────►│
  │                               │ Look up refresh token in DB → Found
  │                               │ Check expiry → Not expired
  │                               │ Generate NEW access token
  │                               │ Generate NEW refresh token (rotation)
  │                               │ Delete old refresh token
  │  {newAccessToken,             │
  │   newRefreshToken}            │
  │◄──────────────────────────────│
  │                               │
  │ Retry: GET /api/users/me      │
  │ Authorization: Bearer <new JWT>│
  │──────────────────────────────►│
  │                               │ Validate JWT → OK
  │           {user data}         │
  │◄──────────────────────────────│
```

---

## Why Not Just Use a Long-Lived JWT?

"Can't we just set the JWT to expire in 7 days instead of dealing with refresh tokens?"

Here's why that's a bad idea:

### Scenario: Token is stolen

**With a 7-day JWT:**
- Attacker has full access for 7 days
- You **cannot revoke** the JWT (it's stateless)
- You have to wait for it to expire, or change the signing key (which logs out ALL users)

**With 15-minute JWT + refresh token:**
- Attacker has full access for 15 minutes with the JWT
- If they also steal the refresh token, you can **revoke it** (delete from database)
- If you detect suspicious activity, revoke the refresh token immediately

### The key insight:

- **Access tokens** are sent with **every request** → Higher exposure, more likely to be leaked (logs, network sniffing)
- **Refresh tokens** are sent only to **one endpoint** → Lower exposure, less likely to be leaked
- **Refresh tokens** are stored in the **database** → Can be revoked instantly

---

## Our Refresh Token Entity

```java
@Entity
@Table(name = "refresh_tokens")
public class RefreshToken {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(unique = true, nullable = false)
    private String token;          // Random UUID

    @Column(nullable = false)
    private Instant expiryDate;    // When this token expires

    @OneToOne
    @JoinColumn(name = "user_id", referencedColumnName = "id")
    private User user;             // Which user this belongs to

    private boolean revoked;       // Has this been manually revoked?
}
```

Key design decisions:

1. **OneToOne with User**: Each user has at most one active refresh token. When a new one is created, the old one is deleted.

2. **UUID, not JWT**: The refresh token is a **random UUID**, not a JWT. It has no meaning on its own — the server must look it up in the database. This means it can't be forged.

3. **`revoked` flag**: Allows us to invalidate a token without deleting it (useful for audit trails).

---

## Refresh Token Service — The Full Implementation

```java
@Service
@RequiredArgsConstructor
public class RefreshTokenService {

    @Value("${app.jwt.refresh-expiration-ms}")
    private long refreshTokenDurationMs;  // 7 days = 604800000 ms

    private final RefreshTokenRepository refreshTokenRepository;
    private final UserRepository userRepository;

    @Transactional
    public RefreshToken createRefreshToken(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found"));

        // Delete any existing refresh token for this user (one-at-a-time policy)
        refreshTokenRepository.deleteByUser(user);

        // Create a new refresh token
        RefreshToken refreshToken = RefreshToken.builder()
                .user(user)
                .token(UUID.randomUUID().toString())     // Random, unguessable
                .expiryDate(Instant.now().plusMillis(refreshTokenDurationMs))
                .revoked(false)
                .build();

        return refreshTokenRepository.save(refreshToken);
    }

    public RefreshToken verifyExpiration(RefreshToken token) {
        // Check if manually revoked
        if (token.isRevoked()) {
            refreshTokenRepository.delete(token);
            throw new TokenRefreshException(token.getToken(), "Refresh token was revoked");
        }

        // Check if expired
        if (token.getExpiryDate().isBefore(Instant.now())) {
            refreshTokenRepository.delete(token);
            throw new TokenRefreshException(token.getToken(),
                    "Refresh token has expired. Please login again");
        }

        return token;
    }

    public RefreshToken findByToken(String token) {
        return refreshTokenRepository.findByToken(token)
                .orElseThrow(() -> new TokenRefreshException(token, "Refresh token not found"));
    }

    @Transactional
    public void revokeByUserId(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found"));
        refreshTokenRepository.deleteByUser(user);
    }
}
```

---

## Token Rotation

When a refresh token is used, we issue a **new** refresh token and **delete the old one**. This is called **token rotation**.

```java
// AuthService.java — refreshToken()
public AuthResponse refreshToken(RefreshTokenRequest request) {
    // 1. Find the refresh token
    RefreshToken refreshToken = refreshTokenService.findByToken(request.getRefreshToken());

    // 2. Verify it's not expired or revoked
    refreshToken = refreshTokenService.verifyExpiration(refreshToken);

    // 3. Get the user
    User user = refreshToken.getUser();

    // 4. Generate new access token
    UserDetailsImpl userDetails = UserDetailsImpl.build(user);
    String newAccessToken = jwtUtils.generateTokenFromEmail(user.getEmail(), userDetails);

    // 5. Generate NEW refresh token (rotation: old one is deleted)
    RefreshToken newRefreshToken = refreshTokenService.createRefreshToken(user.getId());

    return AuthResponse.of(newAccessToken, newRefreshToken.getToken(), UserResponse.fromEntity(user));
}
```

### Why Token Rotation Matters

Without rotation:
```
Refresh token: "abc-123" (valid for 7 days)

Day 1: User refreshes → Gets new access token, same refresh token "abc-123"
Day 2: Attacker steals "abc-123"
Day 3: Both user AND attacker can refresh using "abc-123"
Day 7: Token expires, but attacker had 5 days of access
```

With rotation:
```
Refresh token: "abc-123"

Day 1: User refreshes → Gets new access token, NEW refresh token "def-456"
         Old token "abc-123" is DELETED

Day 2: Attacker tries "abc-123" → NOT FOUND → Rejected!
        If the attacker refreshed first, the USER's token would fail,
        alerting them to the breach.
```

Token rotation provides **automatic breach detection**: If a stolen token is used, the legitimate user's token is invalidated, prompting them to log in again and report the issue.

---

## Logout — Token Revocation

When a user logs out, we delete their refresh token:

```java
// AuthService.java
public void logout(Long userId) {
    refreshTokenService.revokeByUserId(userId);
}
```

```java
// AuthController.java
@PostMapping("/logout")
public ResponseEntity<ApiResponse<Void>> logout(
        @AuthenticationPrincipal UserDetailsImpl currentUser
) {
    authService.logout(currentUser.getId());
    return ResponseEntity.ok(ApiResponse.success("Logged out successfully"));
}
```

After logout:
- The refresh token is deleted from the database
- The current access token (JWT) is **still valid** until it expires (up to 15 minutes)
- The client should discard the access token locally

### Why can't we fully invalidate the JWT on logout?

JWTs are **stateless**. The server doesn't track them. To fully invalidate a JWT, you'd need a **blacklist** — but that defeats the purpose of stateless tokens.

In practice, the 15-minute window is acceptable. If it's not, consider:
- **Shorter token lifetime** (5 minutes instead of 15)
- **Token blacklist** with Redis (fast lookups)
- **Token versioning** — store a version counter per user in the database

---

## Database Operations

### Repository

```java
@Repository
public interface RefreshTokenRepository extends JpaRepository<RefreshToken, Long> {

    Optional<RefreshToken> findByToken(String token);

    @Modifying
    @Query("DELETE FROM RefreshToken rt WHERE rt.user = :user")
    void deleteByUser(User user);
}
```

The `@Modifying` annotation is required for `DELETE` and `UPDATE` JPQL queries. Without it, Spring Data JPA expects a `SELECT` query and throws an error.

### Token Cleanup

In a production system, you should periodically clean up expired tokens to prevent the table from growing indefinitely:

```sql
-- Run as a scheduled task
DELETE FROM refresh_tokens WHERE expiry_date < NOW();
```

Or with a Spring `@Scheduled` task:

```java
@Scheduled(fixedRate = 86400000) // Run daily
@Transactional
public void purgeExpiredTokens() {
    refreshTokenRepository.deleteAllByExpiryDateBefore(Instant.now());
}
```

---

## How the Client Should Handle Token Refresh

Here's how a frontend (React, Angular, etc.) should implement this:

```javascript
// Pseudocode for an API interceptor

async function apiCall(url, options) {
    let response = await fetch(url, {
        ...options,
        headers: {
            'Authorization': `Bearer ${getAccessToken()}`,
            ...options.headers
        }
    });

    // If 401 (token expired), try refreshing
    if (response.status === 401) {
        const refreshResponse = await fetch('/api/auth/refresh-token', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ refreshToken: getRefreshToken() })
        });

        if (refreshResponse.ok) {
            const { accessToken, refreshToken } = await refreshResponse.json();

            // Store new tokens
            setAccessToken(accessToken);
            setRefreshToken(refreshToken);

            // Retry the original request with the new token
            response = await fetch(url, {
                ...options,
                headers: {
                    'Authorization': `Bearer ${accessToken}`,
                    ...options.headers
                }
            });
        } else {
            // Refresh token also expired — redirect to login
            redirectToLogin();
        }
    }

    return response;
}
```

---

## Refresh Token vs. Access Token — Summary

```
┌─────────────────────────────────────────────────────────────┐
│                    ACCESS TOKEN (JWT)                        │
│                                                             │
│  ✓ Self-contained (has user info + roles)                   │
│  ✓ Stateless (server doesn't store it)                      │
│  ✓ Sent with EVERY request                                  │
│  ✗ Cannot be revoked before expiry                          │
│  ✗ Short-lived (15 min) for security                        │
│                                                             │
│  Format: eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOi...                │
│  Lives:  15 minutes                                         │
│  Stored: Client memory / Authorization header               │
└─────────────────────────────────────────────────────────────┘

┌─────────────────────────────────────────────────────────────┐
│                   REFRESH TOKEN (UUID)                       │
│                                                             │
│  ✓ Can be revoked instantly (delete from DB)                │
│  ✓ Long-lived (7 days) for good UX                          │
│  ✓ Sent ONLY to /api/auth/refresh-token                     │
│  ✗ Requires database lookup (not stateless)                  │
│  ✗ Must be securely stored on the client                     │
│                                                             │
│  Format: 550e8400-e29b-41d4-a716-446655440000               │
│  Lives:  7 days                                             │
│  Stored: Database (server) + client secure storage           │
└─────────────────────────────────────────────────────────────┘
```

---

## Common Interview Questions

**Q: Why do we need refresh tokens? Why not just make the access token longer?**
A: Long-lived access tokens are a security risk — they're sent with every request and can't be revoked. Refresh tokens are only sent to one endpoint, are stored in the database, and can be revoked instantly. It's a tradeoff: short-lived access tokens for security, long-lived refresh tokens (with revocation) for user experience.

**Q: What is token rotation?**
A: When a refresh token is used, a new refresh token is issued and the old one is invalidated. This limits the usefulness of a stolen refresh token — if the attacker uses it, the legitimate user's token becomes invalid (alerting them), and if the legitimate user uses it first, the attacker's token is dead.

**Q: Where should the client store refresh tokens?**
A: The most secure option is an **HttpOnly, Secure, SameSite cookie** — JavaScript can't access it, preventing XSS attacks. In-memory storage is also secure but is lost on page refresh. localStorage is convenient but vulnerable to XSS.

**Q: What happens if both the access token and refresh token expire?**
A: The user must log in again. This is the normal flow after the refresh token's lifetime (7 days in our case).

---

## Files in This Project Related to This Chapter

| File | Purpose |
|------|---------|
| `entity/RefreshToken.java` | Refresh token entity (token, expiry, user, revoked) |
| `repository/RefreshTokenRepository.java` | Database operations for refresh tokens |
| `service/RefreshTokenService.java` | Create, verify, revoke refresh tokens |
| `service/AuthService.java` | Token refresh logic in `refreshToken()` method |
| `controller/AuthController.java` | `/refresh-token` and `/logout` endpoints |
| `exception/TokenRefreshException.java` | Custom exception for refresh token errors |

---

*Previous: [06 — OAuth2 Social Login](./06-OAuth2-Social-Login.md) | Next: [08 — Password Security](./08-Password-Security.md)*
