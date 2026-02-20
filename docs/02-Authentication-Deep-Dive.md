# 02 — Authentication Deep Dive

## What is Authentication?

Authentication is the process of verifying **who someone claims to be**. When you show your driver's license at a bar, the bartender is performing authentication — they're confirming that you are who you say you are.

In web applications, authentication typically means verifying a username/email and password combination. But it can also mean verifying a JWT token, an OAuth2 token from Google, a fingerprint, or even a hardware key.

---

## The Authentication Flow in Spring Security

Let's trace exactly what happens when a user sends a login request to our application:

```
POST /api/auth/login
{
    "email": "admin@example.com",
    "password": "Admin@123"
}
```

### Step 1: Controller Receives the Request

```java
// AuthController.java
@PostMapping("/login")
public ResponseEntity<ApiResponse<AuthResponse>> login(@Valid @RequestBody LoginRequest request) {
    AuthResponse response = authService.login(request);
    return ResponseEntity.ok(ApiResponse.success("Login successful", response));
}
```

The `@Valid` annotation triggers validation on the `LoginRequest` DTO, ensuring the email format is valid and the password is not blank.

### Step 2: AuthService Creates an Authentication Token

```java
// AuthService.java
Authentication authentication = authenticationManager.authenticate(
    new UsernamePasswordAuthenticationToken(request.getEmail(), request.getPassword())
);
```

Here we create an **unauthenticated** `UsernamePasswordAuthenticationToken`. This object holds the **credentials** (email + raw password) but hasn't been verified yet.

Think of it like filling out a form at the hotel reception — you've submitted your info, but they haven't checked it yet.

### Step 3: AuthenticationManager Delegates to AuthenticationProvider

The `AuthenticationManager` (which is just an interface) receives our token and asks: "Does any of my providers know how to handle this type of authentication?"

In our case, we have one provider: `DaoAuthenticationProvider`.

```java
// SecurityConfig.java
@Bean
public AuthenticationProvider authenticationProvider() {
    DaoAuthenticationProvider provider = new DaoAuthenticationProvider();
    provider.setUserDetailsService(userDetailsService);
    provider.setPasswordEncoder(passwordEncoder());
    return provider;
}
```

### Step 4: DaoAuthenticationProvider Loads the User

The `DaoAuthenticationProvider` calls our `UserDetailsService.loadUserByUsername()`:

```java
// CustomUserDetailsService.java
@Override
public UserDetails loadUserByUsername(String email) throws UsernameNotFoundException {
    User user = userRepository.findByEmail(email)
            .orElseThrow(() -> new UsernameNotFoundException("User not found with email: " + email));
    return UserDetailsImpl.build(user);
}
```

This method:
1. Queries PostgreSQL for a user with the given email
2. If not found, throws `UsernameNotFoundException` (which becomes a `BadCredentialsException`)
3. If found, converts the `User` entity into a `UserDetailsImpl` object

### Step 5: Password Verification

The `DaoAuthenticationProvider` then compares the submitted raw password with the stored hashed password:

```java
// Internally, DaoAuthenticationProvider does something like:
if (!passwordEncoder.matches(rawPassword, userDetails.getPassword())) {
    throw new BadCredentialsException("Bad credentials");
}
```

BCrypt's `matches()` method takes the raw password, hashes it with the same salt as the stored hash, and compares. We'll cover this in detail in the Password Security chapter.

### Step 6: Authentication Object is Created

If the password matches, Spring Security creates a **fully authenticated** `Authentication` object. This object now contains:
- The `UserDetails` principal (not the raw password anymore)
- The authorities (roles + permissions)
- `isAuthenticated() == true`

### Step 7: SecurityContext is Updated

```java
SecurityContextHolder.getContext().setAuthentication(authentication);
```

The authenticated user is now stored in the `SecurityContextHolder`. For the rest of this request, Spring Security knows who this user is.

### Step 8: JWT is Generated

```java
String accessToken = jwtUtils.generateAccessToken(authentication);
RefreshToken refreshToken = refreshTokenService.createRefreshToken(user.getId());
```

We generate a JWT access token (containing the user's email, roles, and expiry) and a refresh token (a random UUID stored in the database). Both are returned to the client.

---

## The Complete Authentication Architecture

```
                    ┌─────────────────────────────────┐
                    │      AuthenticationManager       │
                    │  (ProviderManager implementation) │
                    └──────────────┬──────────────────┘
                                   │
                    Iterates through providers...
                                   │
                    ┌──────────────▼──────────────────┐
                    │    DaoAuthenticationProvider      │
                    │                                  │
                    │  1. Calls UserDetailsService      │
                    │  2. Loads UserDetails from DB     │
                    │  3. Compares passwords            │
                    │                                  │
                    └──┬───────────────────────────┬───┘
                       │                           │
          ┌────────────▼────────────┐  ┌──────────▼──────────┐
          │   UserDetailsService    │  │   PasswordEncoder    │
          │                         │  │                      │
          │ loadUserByUsername()     │  │ BCryptPasswordEncoder│
          │   → queries database    │  │   .matches(raw, hash)│
          │   → returns UserDetails │  │   → true/false       │
          └─────────────────────────┘  └──────────────────────┘
```

---

## Understanding the Authentication Interfaces

### Authentication (Interface)

```java
public interface Authentication extends Principal, Serializable {
    Collection<? extends GrantedAuthority> getAuthorities();  // roles/permissions
    Object getCredentials();    // password (usually null after authentication)
    Object getDetails();        // additional details (IP, session, etc.)
    Object getPrincipal();      // the UserDetails object
    boolean isAuthenticated();  // true after successful auth
}
```

Before authentication: `principal = "email"`, `credentials = "password"`, `isAuthenticated = false`
After authentication: `principal = UserDetailsImpl`, `credentials = null`, `isAuthenticated = true`

### AuthenticationManager (Interface)

```java
public interface AuthenticationManager {
    Authentication authenticate(Authentication authentication) throws AuthenticationException;
}
```

Just one method. It takes an unauthenticated `Authentication` and returns a fully authenticated one (or throws an exception).

The default implementation is `ProviderManager`, which loops through a list of `AuthenticationProvider` beans.

### AuthenticationProvider (Interface)

```java
public interface AuthenticationProvider {
    Authentication authenticate(Authentication authentication) throws AuthenticationException;
    boolean supports(Class<?> authentication);
}
```

Two methods:
- `supports()` — "Can I handle this type of authentication token?"
- `authenticate()` — "Let me verify these credentials."

`DaoAuthenticationProvider` supports `UsernamePasswordAuthenticationToken`. If you added OAuth2 or LDAP, you'd have additional providers.

### UserDetailsService (Interface)

```java
public interface UserDetailsService {
    UserDetails loadUserByUsername(String username) throws UsernameNotFoundException;
}
```

The simplest interface — just one method. Spring Security calls this to load user data. You implement it to query your database.

---

## Our UserDetailsImpl — Bridging Entities and Security

The `User` JPA entity and Spring Security's `UserDetails` are different things. We need a bridge:

```java
public class UserDetailsImpl implements UserDetails {

    private final Long id;
    private final String email;
    private final String password;
    private final boolean enabled;
    private final boolean accountNonLocked;
    private final Collection<? extends GrantedAuthority> authorities;

    public static UserDetailsImpl build(User user) {
        Set<GrantedAuthority> authorities = new HashSet<>();

        // Add roles: ROLE_ADMIN, ROLE_USER, etc.
        user.getRoles().forEach(role -> {
            authorities.add(new SimpleGrantedAuthority(role.getName().name()));

            // Add permissions: READ_USERS, DELETE_USERS, etc.
            role.getPermissions().forEach(permission ->
                authorities.add(new SimpleGrantedAuthority(permission.getName()))
            );
        });

        return new UserDetailsImpl(
            user.getId(),
            user.getEmail(),
            user.getPassword(),
            user.isEnabled(),
            user.isAccountNonLocked(),
            authorities
        );
    }
}
```

Key decisions in our implementation:

1. **We use email as the username** — `getUsername()` returns `email`. Spring Security doesn't care what you use as the identifier, it just calls `loadUserByUsername()`.

2. **Authorities include BOTH roles and permissions** — An admin user might have authorities like: `[ROLE_ADMIN, READ_USERS, CREATE_USERS, UPDATE_USERS, DELETE_USERS]`.

3. **Account status flags** — `isEnabled()` and `isAccountNonLocked()` map directly from our `User` entity. If either returns `false`, Spring Security rejects the login.

---

## Registration Flow

Registration is slightly different from login — we create the user first, then authenticate:

```java
// AuthService.java — register()
public AuthResponse register(RegisterRequest request) {
    // 1. Check if email already exists
    if (userRepository.existsByEmail(request.getEmail())) {
        throw new BadRequestException("Email is already registered");
    }

    // 2. Find the default ROLE_USER
    Role userRole = roleRepository.findByName(RoleName.ROLE_USER)
            .orElseThrow(() -> new RuntimeException("Default role not found"));

    // 3. Create the user with encoded password
    User user = User.builder()
            .firstName(request.getFirstName())
            .lastName(request.getLastName())
            .email(request.getEmail())
            .password(passwordEncoder.encode(request.getPassword()))  // BCrypt hash
            .provider(AuthProvider.LOCAL)
            .roles(Set.of(userRole))
            .build();

    user = userRepository.save(user);

    // 4. Authenticate (so we can generate a JWT)
    Authentication authentication = authenticationManager.authenticate(
            new UsernamePasswordAuthenticationToken(request.getEmail(), request.getPassword())
    );

    // 5. Generate tokens
    String accessToken = jwtUtils.generateAccessToken(authentication);
    RefreshToken refreshToken = refreshTokenService.createRefreshToken(user.getId());

    return AuthResponse.of(accessToken, refreshToken.getToken(), UserResponse.fromEntity(user));
}
```

Notice that we:
- **Encode** the password before saving (never store raw passwords!)
- **Authenticate** after saving (so the `AuthenticationManager` verifies everything works)
- **Return tokens immediately** (so the user doesn't have to log in separately after registering)

---

## What Happens When Authentication Fails?

### Wrong Password

```
authenticationManager.authenticate(...)
    └→ DaoAuthenticationProvider
        └→ passwordEncoder.matches("wrong", "$2a$10$...") → false
            └→ throws BadCredentialsException
```

Our `GlobalExceptionHandler` catches this:
```java
@ExceptionHandler(BadCredentialsException.class)
public ResponseEntity<ApiResponse<Void>> handleBadCredentials(BadCredentialsException ex) {
    return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
            .body(ApiResponse.error("Invalid email or password"));
}
```

**Security note**: We never say "password is wrong" — we say "invalid email or password." This prevents **user enumeration attacks** (where an attacker figures out which emails are registered).

### User Not Found

```
authenticationManager.authenticate(...)
    └→ DaoAuthenticationProvider
        └→ userDetailsService.loadUserByUsername("nonexistent@email.com")
            └→ throws UsernameNotFoundException
                └→ Spring converts to BadCredentialsException
```

Spring Security intentionally converts `UsernameNotFoundException` to `BadCredentialsException` so the response is the same for "wrong email" and "wrong password." This is a security feature.

### Account Disabled / Locked

If `isEnabled()` returns `false`: `DisabledException` is thrown.
If `isAccountNonLocked()` returns `false`: `LockedException` is thrown.

These happen **after** the password is verified but **before** authentication succeeds.

---

## The @AuthenticationPrincipal Annotation

Once a user is authenticated (via JWT on subsequent requests), you can access their details in controllers:

```java
@GetMapping("/me")
public ResponseEntity<ApiResponse<UserResponse>> getCurrentUser(
        @AuthenticationPrincipal UserDetailsImpl currentUser
) {
    // currentUser.getId(), currentUser.getEmail(), etc.
}
```

`@AuthenticationPrincipal` is a shortcut for:
```java
UserDetailsImpl user = (UserDetailsImpl) SecurityContextHolder
    .getContext()
    .getAuthentication()
    .getPrincipal();
```

---

## Common Interview Questions

**Q: What's the difference between AuthenticationManager and AuthenticationProvider?**
A: `AuthenticationManager` is the entry point — it receives authentication requests. `AuthenticationProvider` does the actual work. The manager delegates to one or more providers. It's the **Strategy pattern** — the manager iterates through providers until one can handle the request.

**Q: Why do we need UserDetailsService when we have a User entity?**
A: Spring Security doesn't know about your `User` entity. It works with the `UserDetails` interface. `UserDetailsService` is the bridge — it loads your entity from the database and converts it into something Spring Security understands.

**Q: What's the difference between `UsernameNotFoundException` and `BadCredentialsException`?**
A: `UsernameNotFoundException` means the user doesn't exist. `BadCredentialsException` means the password is wrong. However, Spring Security converts the former into the latter for security reasons — you don't want to reveal whether an email is registered.

**Q: How does Spring Security know which `AuthenticationProvider` to use?**
A: Each provider implements `supports(Class<?> authentication)`. The `ProviderManager` iterates through all providers and calls the one whose `supports()` returns `true` for the given authentication token type.

---

## Files in This Project Related to This Chapter

| File | Purpose |
|------|---------|
| `config/SecurityConfig.java` | Defines `AuthenticationProvider`, `AuthenticationManager`, `PasswordEncoder` beans |
| `config/CustomUserDetailsService.java` | Implements `UserDetailsService` — loads users from DB |
| `config/UserDetailsImpl.java` | Implements `UserDetails` — wraps `User` entity for Spring Security |
| `service/AuthService.java` | Login and registration business logic |
| `controller/AuthController.java` | REST endpoints for auth operations |
| `dto/request/LoginRequest.java` | Login DTO with validation |
| `dto/request/RegisterRequest.java` | Registration DTO with validation |
| `dto/response/AuthResponse.java` | JWT + user response DTO |

---

*Previous: [01 — Spring Security Overview](./01-Spring-Security-Overview.md) | Next: [03 — JWT Token Security](./03-JWT-Token-Security.md)*
