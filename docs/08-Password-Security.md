# 08 — Password Security

## Why Password Security Matters

Passwords are the **single most attacked** part of any web application. Here's what's at stake:

- **LinkedIn (2012)**: 6.5 million password hashes leaked. They used **unsalted SHA-1** — crackers reversed millions of passwords in hours.
- **Adobe (2013)**: 153 million accounts leaked. They used **3DES encryption** (not hashing) with the same key for all passwords — one crack revealed millions.
- **RockYou (2009)**: 32 million passwords stored in **plaintext**. Every single account was instantly compromised.

The lesson: **how you store passwords determines whether a database breach is an inconvenience or a catastrophe.**

---

## The Golden Rules of Password Storage

### Rule 1: NEVER Store Plaintext Passwords

```
❌ database: { email: "john@example.com", password: "MyP@ssw0rd" }
```

If the database is breached, every password is immediately available.

### Rule 2: NEVER Use Simple Hashing (MD5, SHA-1, SHA-256)

```
❌ database: { email: "john@example.com", password: "5f4dcc3b5aa765d61d8327deb882cf99" }
   (MD5 of "password")
```

These are **fast** hashes — designed for speed. An attacker with a GPU can compute **billions** of MD5 hashes per second. Rainbow tables (precomputed hash → password maps) make this even faster.

### Rule 3: ALWAYS Use a Slow, Salted Hashing Algorithm

```
✅ database: { email: "john@example.com", password: "$2a$10$N9qo8uLOickgx2ZMRZoMye..." }
   (BCrypt)
```

---

## BCrypt — What We Use and Why

**BCrypt** is our password hashing algorithm of choice. It's configured in `SecurityConfig.java`:

```java
@Bean
public PasswordEncoder passwordEncoder() {
    return new BCryptPasswordEncoder();
}
```

### What Makes BCrypt Special?

#### 1. Intentionally Slow

BCrypt uses the **Blowfish cipher** internally and runs through many rounds of computation. While MD5 can compute billions of hashes per second, BCrypt computes only **a few thousand** per second on the same hardware.

```
MD5:    ~10,000,000,000 hashes/second (GPU)
SHA-256: ~5,000,000,000 hashes/second (GPU)
BCrypt:  ~       10,000 hashes/second (GPU)
```

This means brute-forcing a BCrypt hash takes **millions of times longer**.

#### 2. Built-in Salt

A **salt** is random data added to the password before hashing. This means:
- The same password produces a **different** hash for every user
- **Rainbow tables** (precomputed hash dictionaries) are useless

```
Without salt:
  "password" → always "5f4dcc3b5aa765d61d8327deb882cf99" (MD5)
  An attacker with a rainbow table instantly cracks it.

With salt (BCrypt):
  "password" + salt "N9qo8u" → "$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p..."
  "password" + salt "Xk3j9d" → "$2a$10$Xk3j9dKGvHp2BSTZqNa4n.GhEK0YDg1V..."
  Same password, different hashes! Rainbow tables won't help.
```

#### 3. Configurable Cost Factor

BCrypt has a **cost factor** (also called work factor or rounds). The default is **10**, meaning 2^10 = 1024 rounds of the internal algorithm.

```
Cost  4: ~3ms per hash      (too fast, insecure)
Cost 10: ~100ms per hash    (good default)
Cost 12: ~400ms per hash    (more secure, slower login)
Cost 14: ~1.6s per hash     (very secure, noticeable delay)
```

As computers get faster, you increase the cost factor. This is why BCrypt is **future-proof**.

### BCrypt Hash Format

```
$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy
 ││  ││ └──────── 22-char salt ────────┘└────── 31-char hash ──────┘
 ││  │└─ cost factor (10 = 2^10 = 1024 rounds)
 ││  └── $ separator
 │└───── version (2a = current)
 └────── $ separator
```

The salt is embedded in the hash string itself. This is why BCrypt's `matches()` works without needing to store the salt separately — it reads it from the stored hash.

---

## How Passwords Flow Through Our Application

### During Registration

```java
// AuthService.java
User user = User.builder()
    .email(request.getEmail())
    .password(passwordEncoder.encode(request.getPassword()))  // ← BCrypt hash
    .build();
```

What `passwordEncoder.encode("Admin@123")` does:
1. Generate a random 16-byte salt
2. Combine the salt with the password
3. Run through 1024 rounds (cost factor 10) of the Blowfish cipher
4. Return the hash string: `$2a$10$...`

### During Login

```java
// DaoAuthenticationProvider (internally):
if (!passwordEncoder.matches(rawPassword, storedHash)) {
    throw new BadCredentialsException("Bad credentials");
}
```

What `passwordEncoder.matches("Admin@123", "$2a$10$N9qo8u...")` does:
1. Extract the salt from the stored hash (`N9qo8u...`)
2. Extract the cost factor from the stored hash (`10`)
3. Hash the raw password with the same salt and cost factor
4. Compare the result with the stored hash
5. Return `true` if they match

---

## Password Strength Validation

We enforce strong passwords using **validation annotations** on our DTOs:

```java
// RegisterRequest.java
@NotBlank(message = "Password is required")
@Size(min = 8, max = 100, message = "Password must be at least 8 characters")
@Pattern(
    regexp = "^(?=.*[a-z])(?=.*[A-Z])(?=.*\\d)(?=.*[@$!%*?&])[A-Za-z\\d@$!%*?&]+$",
    message = "Password must contain at least one uppercase, one lowercase, one digit, and one special character"
)
private String password;
```

### The Regex Breakdown

```
^                    Start of string
(?=.*[a-z])         At least one lowercase letter
(?=.*[A-Z])         At least one uppercase letter
(?=.*\d)            At least one digit
(?=.*[@$!%*?&])     At least one special character
[A-Za-z\d@$!%*?&]+  Only these characters allowed
$                    End of string
```

### Examples:

```
"password"       → ❌ No uppercase, no digit, no special
"Password1"      → ❌ No special character
"Password1!"     → ✅ Has lowercase, uppercase, digit, special
"P@ss1"          → ❌ Less than 8 characters
"Admin@123"      → ✅ Valid
```

### Why Validate on the Server?

Even if the frontend validates passwords, an attacker can bypass the frontend and send raw HTTP requests. Server-side validation is the **last line of defense**.

---

## Change Password Flow

Authenticated users can change their password:

```java
// AuthService.java
public void changePassword(String email, ChangePasswordRequest request) {
    User user = userRepository.findByEmail(email)
            .orElseThrow(() -> new ResourceNotFoundException("User", "email", email));

    // Verify current password
    if (!passwordEncoder.matches(request.getCurrentPassword(), user.getPassword())) {
        throw new BadRequestException("Current password is incorrect");
    }

    // Set new password (encoded)
    user.setPassword(passwordEncoder.encode(request.getNewPassword()));
    userRepository.save(user);
}
```

Security measures:
1. **Requires current password** — Even with a valid JWT, the user must prove they know their current password. This protects against session hijacking.
2. **New password validation** — Same regex rules apply to the new password.
3. **BCrypt re-encoding** — The new password is hashed before storage.

---

## Forgot Password Flow (Token-Based Reset)

When a user forgets their password, we can't tell them what it is (we don't know — it's hashed). Instead, we use a **token-based reset flow**:

### Step 1: Request Reset

```java
// AuthService.java
public void forgotPassword(ForgotPasswordRequest request) {
    User user = userRepository.findByEmail(request.getEmail())
            .orElseThrow(() -> new ResourceNotFoundException("User", "email", request.getEmail()));

    // Generate a random token
    String token = UUID.randomUUID().toString();

    // Store it with a 1-hour expiry
    user.setPasswordResetToken(token);
    user.setPasswordResetTokenExpiry(LocalDateTime.now().plusHours(1));
    userRepository.save(user);

    // In production: send email with link containing the token
    // e.g., https://yourapp.com/reset-password?token=abc-123-def
}
```

### Step 2: Reset with Token

```java
// AuthService.java
public void resetPassword(ResetPasswordRequest request) {
    // Find user by the reset token
    User user = userRepository.findByPasswordResetToken(request.getToken())
            .orElseThrow(() -> new BadRequestException("Invalid or expired password reset token"));

    // Check if token has expired
    if (user.getPasswordResetTokenExpiry().isBefore(LocalDateTime.now())) {
        throw new BadRequestException("Password reset token has expired");
    }

    // Set new password and clear the reset token
    user.setPassword(passwordEncoder.encode(request.getNewPassword()));
    user.setPasswordResetToken(null);
    user.setPasswordResetTokenExpiry(null);
    userRepository.save(user);
}
```

### The Complete Flow Diagram

```
User: "I forgot my password"
    │
    ▼
POST /api/auth/forgot-password
{ "email": "john@example.com" }
    │
    ▼
Server: Generate UUID token
        Store in user record with 1-hour expiry
        Send email: "Click here to reset: https://app.com/reset?token=abc-123"
    │
    ▼
User clicks email link
    │
    ▼
Frontend shows "Enter new password" form
    │
    ▼
POST /api/auth/reset-password
{ "token": "abc-123", "newPassword": "NewP@ss1" }
    │
    ▼
Server: Find user by token
        Verify token not expired
        BCrypt-encode new password
        Clear reset token
        Save user
    │
    ▼
Response: "Password reset successfully"
```

### Security Measures in the Reset Flow

1. **Random UUID token** — Unguessable (128 bits of randomness)
2. **One-hour expiry** — Limits the window for token misuse
3. **One-time use** — Token is cleared after use (set to null)
4. **Same password validation** — New password must meet strength requirements
5. **No password in URL** — The token goes in the URL, the new password is in the POST body

---

## BCrypt vs. Other Password Hashing Algorithms

| Algorithm | Type | Speed | Salt | Adaptive | Recommendation |
|-----------|------|-------|------|----------|---------------|
| MD5 | Hash | Very fast | No | No | NEVER use for passwords |
| SHA-256 | Hash | Very fast | No | No | NEVER use for passwords |
| BCrypt | KDF | Slow | Yes | Yes (cost) | Good default |
| SCrypt | KDF | Slow | Yes | Yes (memory) | Better against GPU attacks |
| Argon2 | KDF | Slow | Yes | Yes (memory + time) | State of the art |
| PBKDF2 | KDF | Slow | Yes | Yes (iterations) | NIST approved |

**KDF** = Key Derivation Function (designed for password hashing).

Spring Security supports all of these:

```java
// BCrypt (our choice)
new BCryptPasswordEncoder()

// SCrypt
new SCryptPasswordEncoder()

// Argon2
new Argon2PasswordEncoder(saltLength, hashLength, parallelism, memory, iterations)

// PBKDF2
new Pbkdf2PasswordEncoder(secret, saltLength, iterations, hashWidth)

// Delegating encoder (supports multiple encoders for migration)
PasswordEncoderFactories.createDelegatingPasswordEncoder()
```

BCrypt is the most widely used and is a perfectly good choice. Argon2 is the most modern and won the Password Hashing Competition in 2015.

---

## Common Interview Questions

**Q: Why use BCrypt instead of SHA-256?**
A: SHA-256 is designed to be **fast** — great for file checksums, terrible for passwords. An attacker with a GPU can compute billions of SHA-256 hashes per second. BCrypt is intentionally **slow** and includes a built-in salt, making brute-force attacks impractical.

**Q: What is a salt and why is it important?**
A: A salt is random data added to the password before hashing. Without a salt, identical passwords produce identical hashes, enabling rainbow table attacks. With a salt, the same password produces different hashes for each user, forcing attackers to crack each hash individually.

**Q: What's the difference between hashing and encryption?**
A: **Hashing** is one-way — you can't recover the original input from the hash. **Encryption** is two-way — you can decrypt with the key. Passwords should always be **hashed**, never **encrypted**, because there's no reason to ever recover the original password.

**Q: How does BCrypt know the salt when verifying?**
A: The salt is embedded in the BCrypt hash string itself (characters 8-29 in the hash). When `matches()` is called, it extracts the salt from the stored hash, re-hashes the input password with that same salt, and compares.

**Q: What is the cost factor in BCrypt?**
A: It's an exponential work factor. Cost 10 means 2^10 = 1024 rounds. Each increment doubles the computation time. As hardware gets faster, you increase the cost factor to keep brute-force attacks impractical.

---

## Files in This Project Related to This Chapter

| File | Purpose |
|------|---------|
| `config/SecurityConfig.java` | Defines `BCryptPasswordEncoder` bean |
| `service/AuthService.java` | Encoding on register, matching on login, change and reset password |
| `dto/request/RegisterRequest.java` | Password validation regex |
| `dto/request/ChangePasswordRequest.java` | Change password validation |
| `dto/request/ResetPasswordRequest.java` | Reset password validation |
| `dto/request/ForgotPasswordRequest.java` | Forgot password email input |
| `entity/User.java` | Stores hashed password, reset token, and reset token expiry |
| `controller/AuthController.java` | Endpoints for change-password, forgot-password, reset-password |

---

*Previous: [07 — Refresh Tokens](./07-Refresh-Tokens.md) | Next: [09 — CSRF and CORS](./09-CSRF-and-CORS.md)*
