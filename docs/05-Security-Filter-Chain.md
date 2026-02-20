# 05 — Security Filter Chain Deep Dive

## What is a Servlet Filter?

Before we talk about Spring Security's filter chain, let's understand what a **Servlet Filter** is.

In Java web applications, every HTTP request/response passes through a pipeline of **filters** before reaching the servlet (in Spring's case, the `DispatcherServlet`). A filter can:

- **Inspect** the request (headers, parameters, body)
- **Modify** the request or response
- **Block** the request entirely (e.g., reject unauthenticated requests)
- **Pass** the request to the next filter in the chain

Think of it like airport security:

```
Passenger (Request) enters the airport
    │
    ▼
[Ticket Check]     → "Do you have a valid ticket?" (Authentication)
    │
    ▼
[Passport Control]  → "Are you allowed to fly here?" (Authorization)
    │
    ▼
[Security Scanner]  → "Are you carrying anything dangerous?" (Input validation)
    │
    ▼
[Gate]              → Board the plane (Reach the Controller)
```

Each checkpoint can pass you through or stop you. That's exactly how filter chains work.

---

## Spring Security's Filter Architecture

Spring Security doesn't use just one filter. It uses **a chain of 15+ filters**, each handling a specific security concern. This is the **chain of responsibility pattern**.

### The Three-Layer Architecture

```
┌──────────────────────────────────────────────────────┐
│                  Servlet Container                     │
│                                                       │
│  ┌─────────────────────────────────────────────────┐  │
│  │           DelegatingFilterProxy                  │  │
│  │  (Standard Servlet Filter registered by Spring)  │  │
│  │  Delegates to a Spring-managed bean              │  │
│  └──────────────────────┬──────────────────────────┘  │
│                         │                             │
│  ┌──────────────────────▼──────────────────────────┐  │
│  │              FilterChainProxy                    │  │
│  │  (Spring Security's core — a Spring bean)        │  │
│  │                                                  │  │
│  │  Contains one or more SecurityFilterChain        │  │
│  │  Selects which chain handles each request        │  │
│  │                                                  │  │
│  │  ┌────────────────────────────────────────────┐  │  │
│  │  │         SecurityFilterChain #1             │  │  │
│  │  │  Matches: /api/**                          │  │  │
│  │  │                                            │  │  │
│  │  │  DisableEncodeUrlFilter                    │  │  │
│  │  │  WebAsyncManagerIntegrationFilter          │  │  │
│  │  │  SecurityContextHolderFilter               │  │  │
│  │  │  HeaderWriterFilter                        │  │  │
│  │  │  CorsFilter                                │  │  │
│  │  │  CsrfFilter (disabled in our case)         │  │  │
│  │  │  LogoutFilter                              │  │  │
│  │  │  JwtAuthenticationFilter ← OUR FILTER      │  │  │
│  │  │  UsernamePasswordAuthenticationFilter       │  │  │
│  │  │  RequestCacheAwareFilter                   │  │  │
│  │  │  SecurityContextHolderAwareRequestFilter   │  │  │
│  │  │  AnonymousAuthenticationFilter             │  │  │
│  │  │  SessionManagementFilter                   │  │  │
│  │  │  ExceptionTranslationFilter                │  │  │
│  │  │  AuthorizationFilter                       │  │  │
│  │  └────────────────────────────────────────────┘  │  │
│  └──────────────────────────────────────────────────┘  │
└──────────────────────────────────────────────────────┘
```

### Layer 1: DelegatingFilterProxy

This is a standard Servlet filter (registered in the servlet container). Its only job is to **delegate** to a Spring bean. It bridges the servlet world and the Spring world.

```
Servlet Container knows about: DelegatingFilterProxy (a regular filter)
Spring knows about: FilterChainProxy (a Spring bean named "springSecurityFilterChain")

DelegatingFilterProxy says: "Hey Spring, here's a request, you handle it."
```

### Layer 2: FilterChainProxy

A Spring bean that holds one or more `SecurityFilterChain` instances. It:
1. Receives the request from `DelegatingFilterProxy`
2. Iterates through its `SecurityFilterChain` list
3. Finds the first chain that matches the request (based on URL pattern)
4. Delegates to that chain's filters

You can have **multiple** filter chains for different URL patterns:

```java
// Example: Different security for API and web pages
@Bean
@Order(1)
public SecurityFilterChain apiFilterChain(HttpSecurity http) throws Exception {
    http.securityMatcher("/api/**")
        .csrf(AbstractHttpConfigurer::disable)
        // ... JWT-based config
    return http.build();
}

@Bean
@Order(2)
public SecurityFilterChain webFilterChain(HttpSecurity http) throws Exception {
    http.securityMatcher("/**")
        .csrf(Customizer.withDefaults())
        // ... session-based config with login page
    return http.build();
}
```

### Layer 3: SecurityFilterChain

The actual chain of security filters. Each filter is a Spring bean that handles one aspect of security.

---

## The Default Filter Order

Spring Security filters run in a **strict, predefined order**. Here are the most important ones:

| Order | Filter | What it does |
|-------|--------|-------------|
| 1 | `DisableEncodeUrlFilter` | Prevents session IDs from being appended to URLs |
| 2 | `WebAsyncManagerIntegrationFilter` | Integrates SecurityContext with async request processing |
| 3 | `SecurityContextHolderFilter` | Creates/restores the SecurityContext for the request |
| 4 | `HeaderWriterFilter` | Adds security headers (X-Content-Type-Options, X-Frame-Options, etc.) |
| 5 | `CorsFilter` | Handles CORS preflight requests and adds CORS headers |
| 6 | `CsrfFilter` | Validates CSRF tokens (disabled in our JWT setup) |
| 7 | `LogoutFilter` | Processes logout requests |
| 8 | **Our `JwtAuthenticationFilter`** | Validates JWT and sets Authentication in SecurityContext |
| 9 | `UsernamePasswordAuthenticationFilter` | Processes form-based login (we bypass this with JWT) |
| 10 | `RequestCacheAwareFilter` | Replays cached requests after authentication |
| 11 | `SecurityContextHolderAwareRequestFilter` | Wraps the request to provide security methods |
| 12 | `AnonymousAuthenticationFilter` | Assigns anonymous authentication if no other auth exists |
| 13 | `SessionManagementFilter` | Handles session-related security |
| 14 | `ExceptionTranslationFilter` | Catches security exceptions and delegates to entry points/handlers |
| 15 | `AuthorizationFilter` | Makes the final authorization decision |

---

## Our Custom JWT Filter — Position Matters

We register our JWT filter **before** `UsernamePasswordAuthenticationFilter`:

```java
// SecurityConfig.java
http.addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);
```

### Why before `UsernamePasswordAuthenticationFilter`?

`UsernamePasswordAuthenticationFilter` normally handles form login (username + password from a form POST). In our JWT-based setup, we don't use form login. Instead, our JWT filter runs first:

1. If the request has a valid JWT → Our filter sets the Authentication → The request proceeds as authenticated
2. If no JWT → Our filter does nothing → The request proceeds as unauthenticated (anonymous)
3. `UsernamePasswordAuthenticationFilter` effectively does nothing (no form login configured)

```
Request with JWT:                    Request without JWT:
    │                                     │
    ▼                                     ▼
[JwtAuthenticationFilter]            [JwtAuthenticationFilter]
  "Found Bearer token!"               "No token, skipping."
  "Token valid!"                          │
  "Set SecurityContext"                   ▼
    │                                [AnonymousAuthFilter]
    ▼                                  "No auth found,"
[AuthorizationFilter]                  "setting anonymous"
  "User has ROLE_ADMIN"                   │
  "Endpoint needs ADMIN"                  ▼
  "ACCESS GRANTED ✓"                 [AuthorizationFilter]
    │                                  "Anonymous user"
    ▼                                  "Endpoint needs auth"
[Controller]                           "ACCESS DENIED ✗"
                                          │
                                          ▼
                                     [ExceptionTranslation]
                                       "401 Unauthorized"
```

---

## How Our Filter Works — Line by Line

```java
@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtUtils jwtUtils;
    private final CustomUserDetailsService userDetailsService;

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {

        try {
            // Step 1: Extract "Bearer xxx" from the Authorization header
            String jwt = extractJwtFromRequest(request);

            if (jwt != null && jwtUtils.validateToken(jwt)) {
                // Step 2: Get the user's email from the token
                String email = jwtUtils.getEmailFromToken(jwt);

                // Step 3: Load full user details from the database
                // (We don't trust the token's claims alone — we verify against the DB)
                UserDetails userDetails = userDetailsService.loadUserByUsername(email);

                // Step 4: Create a fully authenticated token
                UsernamePasswordAuthenticationToken authentication =
                        new UsernamePasswordAuthenticationToken(
                                userDetails,      // principal
                                null,             // credentials (null = already authenticated)
                                userDetails.getAuthorities()  // authorities from DB
                        );

                // Step 5: Attach request details (IP address, session, etc.)
                authentication.setDetails(
                        new WebAuthenticationDetailsSource().buildDetails(request)
                );

                // Step 6: Store in SecurityContext
                // This is THE critical line — after this, the user is "logged in"
                // for the rest of this request
                SecurityContextHolder.getContext().setAuthentication(authentication);
            }
        } catch (Exception e) {
            // If anything goes wrong, we log it and continue without authentication.
            // The AuthorizationFilter will handle the 401/403 response.
            logger.error("Cannot set user authentication: {}", e.getMessage());
        }

        // Step 7: ALWAYS call the next filter — even if authentication failed.
        // This allows public endpoints (/api/auth/**) to work without a token.
        filterChain.doFilter(request, response);
    }
}
```

### Why do we always call `filterChain.doFilter()`?

If we didn't, the request would **stop** here. No public endpoints would work because they'd never reach the `AuthorizationFilter` (which knows that `/api/auth/**` is `permitAll`).

By always continuing the chain:
- **Authenticated requests** have the SecurityContext populated → `AuthorizationFilter` sees the user and their roles
- **Unauthenticated requests** have an empty SecurityContext → `AnonymousAuthenticationFilter` sets anonymous auth → `AuthorizationFilter` checks if the endpoint allows anonymous access

---

## OncePerRequestFilter Explained

Our filter extends `OncePerRequestFilter` instead of implementing `Filter` directly. Why?

In a Servlet container, a filter might be called **multiple times** for a single request due to:
- **Request dispatching** (forward, include, error dispatching)
- **Async processing**
- Internal redirects within the application

`OncePerRequestFilter` uses a request attribute flag to ensure the filter logic executes **exactly once**, regardless of how many times the filter is invoked.

```java
// Simplified internal logic of OncePerRequestFilter:
public final void doFilter(ServletRequest req, ServletResponse res, FilterChain chain) {
    String alreadyFilteredAttr = getClass().getName() + ".FILTERED";

    if (request.getAttribute(alreadyFilteredAttr) != null) {
        // Already filtered — skip
        chain.doFilter(request, response);
        return;
    }

    request.setAttribute(alreadyFilteredAttr, Boolean.TRUE);
    doFilterInternal(request, response, chain);  // Your logic runs once
}
```

---

## ExceptionTranslationFilter — The Safety Net

This filter sits near the end of the chain and catches two types of exceptions:

### 1. AuthenticationException → 401

If the `AuthorizationFilter` determines the user is **not authenticated** when they need to be:

```
AuthorizationFilter: "This endpoint requires authentication, but the user is anonymous"
    → throws AccessDeniedException (for anonymous users, this triggers AuthenticationEntryPoint)
        → ExceptionTranslationFilter catches it
            → Calls JwtAuthenticationEntryPoint.commence()
                → Returns 401 JSON response:
                   {"success": false, "message": "Unauthorized: ..."}
```

### 2. AccessDeniedException → 403

If the `AuthorizationFilter` determines the user is authenticated but **not authorized**:

```
AuthorizationFilter: "User is ROLE_USER but endpoint needs ROLE_ADMIN"
    → throws AccessDeniedException
        → ExceptionTranslationFilter catches it
            → Calls CustomAccessDeniedHandler.handle()
                → Returns 403 JSON response:
                   {"success": false, "message": "Access denied: ..."}
```

---

## Visualizing a Complete Request Lifecycle

Let's trace a request to `GET /api/admin/users` with a valid JWT for an ADMIN user:

```
1. HTTP Request: GET /api/admin/users
   Header: Authorization: Bearer eyJhbG...

2. [SecurityContextHolderFilter]
   Creates empty SecurityContext

3. [HeaderWriterFilter]
   Adds security response headers

4. [CorsFilter]
   Origin: http://localhost:3000 → Allowed ✓

5. [JwtAuthenticationFilter] ← OUR FILTER
   Extracts token: "eyJhbG..."
   Validates: signature ✓, not expired ✓
   Gets email: "admin@example.com"
   Loads UserDetails from DB
   Creates Authentication with authorities: [ROLE_ADMIN, READ_USERS, ...]
   Sets SecurityContext

6. [AnonymousAuthenticationFilter]
   SecurityContext already has authentication → SKIP

7. [ExceptionTranslationFilter]
   Wraps the remaining chain in try-catch

8. [AuthorizationFilter]
   URL: /api/admin/users
   Rule: /api/admin/** → hasRole('ADMIN')
   User has ROLE_ADMIN → ACCESS GRANTED ✓

9. [DispatcherServlet]
   Routes to AdminController.getAllUsers()

10. [@PreAuthorize check]
    Class-level: hasRole('ADMIN') → ✓
    Method-level: no additional check

11. AdminController.getAllUsers() executes
    Returns paginated user list

12. Response: 200 OK
    {"success": true, "data": {...}}
```

Now the same request, but the user only has `ROLE_USER`:

```
Steps 1-5: Same as above, but authorities are [ROLE_USER, READ_USERS]

8. [AuthorizationFilter]
   URL: /api/admin/users
   Rule: /api/admin/** → hasRole('ADMIN')
   User has ROLE_USER but NOT ROLE_ADMIN → ACCESS DENIED ✗
   Throws AccessDeniedException

7. [ExceptionTranslationFilter] ← catches the exception
   User IS authenticated → AccessDeniedHandler
   → CustomAccessDeniedHandler.handle()

Response: 403 Forbidden
{"success": false, "message": "Access denied: You don't have permission..."}
```

---

## Adding Custom Filters

Besides `addFilterBefore()`, you have other options:

```java
// Add before a specific filter
http.addFilterBefore(myFilter, UsernamePasswordAuthenticationFilter.class);

// Add after a specific filter
http.addFilterAfter(myFilter, CorsFilter.class);

// Add at a specific filter's position (replacing it)
http.addFilterAt(myFilter, UsernamePasswordAuthenticationFilter.class);
```

### Common use cases for custom filters:

- **Rate limiting filter** — Count requests per IP, block if too many
- **API key filter** — Validate API keys for service-to-service communication
- **Request logging filter** — Log every incoming request for debugging
- **Tenant filter** — Extract tenant ID in multi-tenant applications

---

## Common Interview Questions

**Q: What is the order of filters in Spring Security?**
A: There are 15+ filters in a predefined order. The key ones are: CORS → CSRF → Authentication filters (our JWT filter) → Anonymous filter → ExceptionTranslation → Authorization filter. The exact order is defined by `FilterOrderRegistration` in Spring Security.

**Q: What's the difference between `addFilterBefore()` and `addFilterAfter()`?**
A: `addFilterBefore(A, B)` places filter A immediately before filter B in the chain. `addFilterAfter(A, B)` places A immediately after B. The position matters because filters see the request in order.

**Q: Why does Spring Security use a filter chain instead of a single filter?**
A: Separation of concerns. Each filter handles one specific task (CORS, CSRF, authentication, authorization, etc.). This makes the system modular, testable, and configurable. You can disable CSRF without affecting authentication.

**Q: What happens if a filter throws an exception?**
A: If a security-related exception (AuthenticationException, AccessDeniedException) is thrown, the `ExceptionTranslationFilter` catches it and delegates to the appropriate handler. Other exceptions propagate to the servlet container's error handling.

**Q: Can you have multiple SecurityFilterChain beans?**
A: Yes. You can define multiple chains with different URL matchers and different configurations. Use `@Order` to control which chain is checked first. This is useful when APIs and web pages need different security (JWT vs. sessions).

---

## Files in This Project Related to This Chapter

| File | Purpose |
|------|---------|
| `config/SecurityConfig.java` | Defines the SecurityFilterChain, registers JWT filter position |
| `filter/JwtAuthenticationFilter.java` | Our custom OncePerRequestFilter |
| `config/JwtAuthenticationEntryPoint.java` | Handles 401 when ExceptionTranslationFilter catches auth errors |
| `config/CustomAccessDeniedHandler.java` | Handles 403 when ExceptionTranslationFilter catches access denied |

---

*Previous: [04 — Authorization and RBAC](./04-Authorization-and-RBAC.md) | Next: [06 — OAuth2 Social Login](./06-OAuth2-Social-Login.md)*
