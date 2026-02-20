# 01 — Spring Security Overview

## What is Spring Security?

Spring Security is a powerful and highly customizable **authentication and access-control framework** for Java applications built on the Spring Framework. Think of it as the **bouncer at a nightclub** — it decides who gets in (authentication), and once inside, what rooms they can access (authorization).

Every web application needs to answer two fundamental questions:

1. **"Who are you?"** — This is **Authentication**.
2. **"What are you allowed to do?"** — This is **Authorization**.

Spring Security provides a comprehensive solution for both, plus protection against common attacks like CSRF, session fixation, clickjacking, and more.

---

## Why Spring Security and Not Something Custom?

You might wonder — "Can't I just write a servlet filter that checks passwords?" Technically, yes. But here's why that's a terrible idea:

- **Password storage**: You'd need to implement secure hashing (BCrypt, Argon2). Get it wrong and passwords leak.
- **Session management**: Handling session fixation attacks, concurrent sessions, session timeouts — it's complex.
- **CSRF protection**: Cross-Site Request Forgery requires token generation and validation on every state-changing request.
- **Remember-me**: Persistent login tokens need secure generation and storage.
- **OAuth2/OpenID Connect**: Implementing the full OAuth2 spec from scratch is hundreds of hours of work.
- **Method-level security**: Securing individual methods with annotations requires deep AOP integration.

Spring Security handles **all** of this out of the box. It's battle-tested, used by millions of applications, and maintained by the Spring team.

---

## The Big Picture — How a Request Flows Through Spring Security

When an HTTP request hits your Spring Boot application, it goes through a **chain of filters** before reaching your controller. This is the core architectural concept of Spring Security.

```
Client (Browser / Postman / cURL)
        │
        ▼
┌─────────────────────────────────────────┐
│           Servlet Container (Tomcat)     │
│                                         │
│   ┌─────────────────────────────────┐   │
│   │     DelegatingFilterProxy       │   │
│   │         (Bridge to Spring)      │   │
│   └──────────────┬──────────────────┘   │
│                  │                      │
│   ┌──────────────▼──────────────────┐   │
│   │    FilterChainProxy             │   │
│   │   (Spring Security's heart)     │   │
│   │                                 │   │
│   │  ┌───────────────────────────┐  │   │
│   │  │ SecurityFilterChain       │  │   │
│   │  │                           │  │   │
│   │  │  Filter 1: CORS           │  │   │
│   │  │  Filter 2: CSRF           │  │   │
│   │  │  Filter 3: Authentication │  │   │
│   │  │  Filter 4: Authorization  │  │   │
│   │  │  Filter 5: Exception      │  │   │
│   │  │  ... (15+ filters)        │  │   │
│   │  └───────────────────────────┘  │   │
│   └──────────────┬──────────────────┘   │
│                  │                      │
│   ┌──────────────▼──────────────────┐   │
│   │       DispatcherServlet         │   │
│   │     (Routes to Controller)      │   │
│   └──────────────┬──────────────────┘   │
│                  │                      │
│   ┌──────────────▼──────────────────┐   │
│   │       Your Controller           │   │
│   │    (@RestController methods)    │   │
│   └─────────────────────────────────┘   │
└─────────────────────────────────────────┘
```

### Step-by-step breakdown:

1. **Servlet Container** receives the HTTP request.
2. **DelegatingFilterProxy** — A standard Servlet Filter registered by Spring Boot. It bridges the Servlet world and the Spring world. It delegates to a Spring bean named `springSecurityFilterChain`.
3. **FilterChainProxy** — This is the actual Spring Security bean. It holds one or more `SecurityFilterChain` instances and decides which one handles the request.
4. **SecurityFilterChain** — The chain of security filters. Each filter has a specific job (check CSRF token, authenticate the user, check authorization, etc.). Filters run in a strict order.
5. **DispatcherServlet** — If all filters pass, the request reaches Spring MVC's dispatcher, which routes it to your controller.

---

## Key Components (The Cast of Characters)

### 1. SecurityFilterChain

This is the modern way (Spring Security 6+) to configure security. Instead of extending a class, you define a `@Bean`:

```java
@Bean
public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
    http
        .csrf(AbstractHttpConfigurer::disable)
        .sessionManagement(session ->
            session.sessionCreationPolicy(SessionCreationPolicy.STATELESS)
        )
        .authorizeHttpRequests(auth -> auth
            .requestMatchers("/api/auth/**").permitAll()
            .anyRequest().authenticated()
        );
    return http.build();
}
```

**In our project**: See `SecurityConfig.java`. We configure CSRF (disabled for JWT), CORS, session management (stateless), URL-based authorization rules, OAuth2 login, and we register our custom JWT filter.

### 2. AuthenticationManager

The **central coordinator** for authentication. When a login request comes in, the `AuthenticationManager` is responsible for validating credentials.

Think of it as the **manager at a hotel front desk**. You hand over your ID (credentials), and the manager checks if you're a valid guest.

```java
@Bean
public AuthenticationManager authenticationManager(AuthenticationConfiguration config) throws Exception {
    return config.getAuthenticationManager();
}
```

### 3. AuthenticationProvider

The `AuthenticationManager` doesn't do the actual work — it **delegates** to one or more `AuthenticationProvider` instances. Each provider knows how to handle a specific type of authentication.

In our project, we use `DaoAuthenticationProvider`, which:
- Uses a `UserDetailsService` to load user data from the database
- Uses a `PasswordEncoder` to verify the password

```java
@Bean
public AuthenticationProvider authenticationProvider() {
    DaoAuthenticationProvider provider = new DaoAuthenticationProvider();
    provider.setUserDetailsService(userDetailsService);
    provider.setPasswordEncoder(passwordEncoder());
    return provider;
}
```

**Analogy**: If the `AuthenticationManager` is the hotel manager, then `AuthenticationProvider` is the specific receptionist who checks your booking in the system.

### 4. UserDetailsService

An interface with a single method: `loadUserByUsername(String username)`. It's your bridge between Spring Security and your database.

Spring Security doesn't care how you store users — MySQL, PostgreSQL, MongoDB, LDAP, a flat file. It just calls `loadUserByUsername()` and expects a `UserDetails` object back.

**In our project**: `CustomUserDetailsService` loads the user from PostgreSQL via JPA and converts it to our `UserDetailsImpl`.

### 5. UserDetails

An interface representing the authenticated user. It provides:
- `getUsername()` — the identifier (we use email)
- `getPassword()` — the hashed password
- `getAuthorities()` — roles and permissions
- `isEnabled()`, `isAccountNonLocked()`, etc. — account status flags

**In our project**: `UserDetailsImpl` implements `UserDetails` and builds authorities from both roles (`ROLE_ADMIN`) and permissions (`DELETE_USERS`).

### 6. PasswordEncoder

Responsible for **hashing** passwords (for storage) and **matching** them (for login). We use BCrypt:

```java
@Bean
public PasswordEncoder passwordEncoder() {
    return new BCryptPasswordEncoder();
}
```

BCrypt is the industry standard because it's **intentionally slow** (making brute-force attacks impractical) and includes a built-in salt (so identical passwords produce different hashes).

### 7. SecurityContextHolder

This is where Spring Security stores the currently authenticated user. After our JWT filter validates a token, it puts the `Authentication` object here:

```java
SecurityContextHolder.getContext().setAuthentication(authentication);
```

Any part of your application can then retrieve the current user:

```java
Authentication auth = SecurityContextHolder.getContext().getAuthentication();
```

By default, it uses `ThreadLocal` storage, meaning each request thread has its own security context.

### 8. GrantedAuthority

Represents a permission or role that has been granted to the user. In our project, we create these from both roles and permissions:

```java
authorities.add(new SimpleGrantedAuthority("ROLE_ADMIN"));      // Role
authorities.add(new SimpleGrantedAuthority("DELETE_USERS"));     // Permission
```

The `ROLE_` prefix is a convention. When you use `hasRole('ADMIN')` in security expressions, Spring automatically prepends `ROLE_`.

---

## The Old Way vs. The New Way

### Old Way (Deprecated since Spring Security 5.7):

```java
@Configuration
public class SecurityConfig extends WebSecurityConfigurerAdapter {

    @Override
    protected void configure(HttpSecurity http) throws Exception {
        http.csrf().disable()
            .authorizeRequests()
            .antMatchers("/api/auth/**").permitAll()
            .anyRequest().authenticated();
    }
}
```

### New Way (Spring Security 6+ / Our Project):

```java
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
            .csrf(AbstractHttpConfigurer::disable)
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/api/auth/**").permitAll()
                .anyRequest().authenticated()
            );
        return http.build();
    }
}
```

Key differences:
- No more inheritance — just `@Bean` methods
- Lambda-based DSL (`.csrf(csrf -> csrf.disable())` instead of `.csrf().disable()`)
- `requestMatchers()` instead of `antMatchers()`
- `authorizeHttpRequests()` instead of `authorizeRequests()`

**Interviews love asking about this migration.** Always use the new approach.

---

## How Our Project's Security Config Works

Here's a simplified flow of what happens in our `SecurityConfig.securityFilterChain()`:

```
Request arrives
    │
    ▼
[CSRF Filter] → Disabled (we use JWT, not sessions)
    │
    ▼
[CORS Filter] → Allows requests from localhost:3000 and :8080
    │
    ▼
[JwtAuthenticationFilter] → Our custom filter (OncePerRequestFilter)
    │   Extracts JWT from "Authorization: Bearer ..." header
    │   Validates the token signature and expiry
    │   Loads UserDetails from the database
    │   Sets Authentication in SecurityContextHolder
    │
    ▼
[AuthorizationFilter] → Checks URL-based rules:
    │   /api/auth/** → permitAll (no auth needed)
    │   /api/admin/** → hasRole('ADMIN')
    │   /api/manager/** → hasAnyRole('ADMIN', 'MANAGER')
    │   everything else → authenticated
    │
    ▼
[ExceptionTranslationFilter] → If auth fails:
    │   401 → JwtAuthenticationEntryPoint
    │   403 → CustomAccessDeniedHandler
    │
    ▼
Your Controller
```

---

## Session-Based vs. Token-Based Authentication

### Session-Based (Traditional):
1. User logs in → Server creates a session → Sends session ID cookie
2. Every request sends the cookie → Server looks up the session
3. Server stores session state in memory (or Redis)

### Token-Based / JWT (Our Project):
1. User logs in → Server creates a JWT → Sends it in response body
2. Every request sends the JWT in the `Authorization` header
3. Server **verifies the token** — no server-side state needed

```
SessionCreationPolicy.STATELESS  // We tell Spring: don't create sessions
```

We chose stateless because:
- **Scalability**: No session storage needed. Any server in a cluster can validate the JWT.
- **Mobile-friendly**: Cookies are awkward on mobile. Tokens are natural.
- **Microservices**: Each service can independently validate the JWT.

---

## What to Tell the Interviewer

When asked "Explain Spring Security architecture," walk through this:

1. **Filter Chain**: Requests pass through a chain of security filters before reaching controllers.
2. **Authentication**: `AuthenticationManager` → `AuthenticationProvider` → `UserDetailsService` → database lookup → password verification via `PasswordEncoder`.
3. **SecurityContext**: After authentication, the user's `Authentication` object is stored in `SecurityContextHolder` (ThreadLocal).
4. **Authorization**: Checked at two levels — URL-based (`requestMatchers`) and method-based (`@PreAuthorize`).
5. **Modern config**: `SecurityFilterChain` beans instead of `WebSecurityConfigurerAdapter`.

---

## Files in This Project Related to This Chapter

| File | Purpose |
|------|---------|
| `config/SecurityConfig.java` | The main security configuration — filter chain, CORS, providers |
| `config/CustomUserDetailsService.java` | Loads users from the database |
| `config/UserDetailsImpl.java` | Wraps our `User` entity into Spring Security's `UserDetails` |
| `filter/JwtAuthenticationFilter.java` | Custom filter that validates JWTs on every request |
| `config/JwtAuthenticationEntryPoint.java` | Handles 401 Unauthorized |
| `config/CustomAccessDeniedHandler.java` | Handles 403 Forbidden |

---

*Next: [02 — Authentication Deep Dive](./02-Authentication-Deep-Dive.md)*
