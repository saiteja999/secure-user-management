# 10 — Exception Handling and Security

## Why Security Exceptions Are Special

In a typical Spring Boot app, you handle exceptions with `@RestControllerAdvice`. That works great for business logic errors. But security errors are different — they happen **before your controller is even reached**.

Remember the filter chain architecture:

```
Request → [Filters] → [DispatcherServlet] → [Controller]
                ↑
        Security errors happen HERE
        (before reaching your controller)
```

If a request fails authentication in the `JwtAuthenticationFilter` or authorization in the `AuthorizationFilter`, the request **never reaches a controller**. So your `@RestControllerAdvice` won't catch it.

That's why Spring Security has its own exception handling mechanism:
- **`AuthenticationEntryPoint`** — handles 401 Unauthorized errors
- **`AccessDeniedHandler`** — handles 403 Forbidden errors

---

## The Three Layers of Exception Handling

Our project handles exceptions at three levels:

```
┌─────────────────────────────────────────────────────────────┐
│ Layer 1: Spring Security Filter Exception Handling           │
│                                                              │
│   ExceptionTranslationFilter catches security exceptions:    │
│   ├── AuthenticationException → AuthenticationEntryPoint     │
│   └── AccessDeniedException  → AccessDeniedHandler           │
│                                                              │
├─────────────────────────────────────────────────────────────┤
│ Layer 2: Global Controller Exception Handling                │
│                                                              │
│   @RestControllerAdvice catches exceptions in controllers:   │
│   ├── BadCredentialsException → 401                          │
│   ├── ResourceNotFoundException → 404                        │
│   ├── BadRequestException → 400                              │
│   ├── MethodArgumentNotValidException → 400 (validation)     │
│   └── Exception → 500 (catch-all)                            │
│                                                              │
├─────────────────────────────────────────────────────────────┤
│ Layer 3: Service Layer Exception Throwing                    │
│                                                              │
│   Services throw custom exceptions:                          │
│   ├── throw new ResourceNotFoundException(...)               │
│   ├── throw new BadRequestException(...)                     │
│   └── throw new TokenRefreshException(...)                   │
└─────────────────────────────────────────────────────────────┘
```

---

## Layer 1: AuthenticationEntryPoint (401 Unauthorized)

This component is called when an **unauthenticated** user tries to access a **protected** endpoint.

```java
@Component
public class JwtAuthenticationEntryPoint implements AuthenticationEntryPoint {

    private static final Logger logger = LoggerFactory.getLogger(JwtAuthenticationEntryPoint.class);
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public void commence(
            HttpServletRequest request,
            HttpServletResponse response,
            AuthenticationException authException
    ) throws IOException {
        logger.error("Unauthorized error: {}", authException.getMessage());

        // Set response type to JSON
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);  // 401

        // Write a structured JSON error response
        ApiResponse<Void> body = ApiResponse.error("Unauthorized: " + authException.getMessage());
        objectMapper.writeValue(response.getOutputStream(), body);
    }
}
```

### When is this called?

```
Scenario: GET /api/users/me WITHOUT a JWT token

1. JwtAuthenticationFilter → No token found, skip
2. AnonymousAuthenticationFilter → Sets anonymous auth
3. AuthorizationFilter → "/api/users/me requires authenticated"
4. Anonymous ≠ authenticated → AccessDeniedException
5. ExceptionTranslationFilter catches it
6. But wait — the user is "anonymous" (not authenticated)
   → Calls AuthenticationEntryPoint (not AccessDeniedHandler)
7. JwtAuthenticationEntryPoint.commence() → 401 JSON response
```

### Why does AccessDeniedException trigger AuthenticationEntryPoint?

This is a common source of confusion. The `ExceptionTranslationFilter` has special logic:

```
if (exception is AccessDeniedException) {
    if (user is anonymous or user is remember-me) {
        // The user isn't really authenticated → treat as authentication error
        → call AuthenticationEntryPoint (401)
    } else {
        // The user IS authenticated but lacks permission
        → call AccessDeniedHandler (403)
    }
}
```

This makes sense from a UX perspective:
- **Anonymous user** hits a protected endpoint → "Please log in" (401), not "You don't have permission" (403)
- **Authenticated user** hits an admin endpoint → "You don't have permission" (403)

---

## Layer 1: AccessDeniedHandler (403 Forbidden)

This component is called when an **authenticated** user tries to access something they **don't have permission** for.

```java
@Component
public class CustomAccessDeniedHandler implements AccessDeniedHandler {

    private static final Logger logger = LoggerFactory.getLogger(CustomAccessDeniedHandler.class);
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public void handle(
            HttpServletRequest request,
            HttpServletResponse response,
            AccessDeniedException accessDeniedException
    ) throws IOException {
        logger.error("Access denied error: {}", accessDeniedException.getMessage());

        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);  // 403

        ApiResponse<Void> body = ApiResponse.error(
            "Access denied: You don't have permission to access this resource"
        );
        objectMapper.writeValue(response.getOutputStream(), body);
    }
}
```

### When is this called?

```
Scenario: GET /api/admin/users with a valid JWT for ROLE_USER

1. JwtAuthenticationFilter → Valid token, sets ROLE_USER in SecurityContext
2. AuthorizationFilter → "/api/admin/** requires ROLE_ADMIN"
3. User has ROLE_USER, NOT ROLE_ADMIN → AccessDeniedException
4. ExceptionTranslationFilter catches it
5. User IS authenticated → Calls AccessDeniedHandler (not EntryPoint)
6. CustomAccessDeniedHandler.handle() → 403 JSON response
```

### Registration in SecurityConfig

```java
http.exceptionHandling(exceptions -> exceptions
    .authenticationEntryPoint(authenticationEntryPoint)   // 401 handler
    .accessDeniedHandler(accessDeniedHandler)             // 403 handler
);
```

---

## Why Not Just Use @RestControllerAdvice for Everything?

You might wonder: "Spring Security throws `AuthenticationException` and `AccessDeniedException`. Can't I just catch those in `@RestControllerAdvice`?"

For some cases, yes. But there's a critical gap:

### Security filter exceptions bypass @RestControllerAdvice

```
Request → [Security Filters] → [DispatcherServlet] → [@ControllerAdvice] → [Controller]
                ↑                                        ↑
     Exceptions thrown HERE                    Exceptions caught HERE
     never reach ControllerAdvice              only catches exceptions
                                               from controllers/services
```

When `AuthorizationFilter` throws `AccessDeniedException`, the request hasn't reached the `DispatcherServlet` yet. The `@RestControllerAdvice` only intercepts exceptions that pass through the `DispatcherServlet`.

That's why we need **both**:
1. `AuthenticationEntryPoint` + `AccessDeniedHandler` for filter-level security errors
2. `@RestControllerAdvice` for controller/service-level errors

---

## Layer 2: GlobalExceptionHandler (@RestControllerAdvice)

This handles exceptions that occur inside controllers and services:

```java
@RestControllerAdvice
public class GlobalExceptionHandler {

    // Authentication failures during login (e.g., wrong password)
    @ExceptionHandler(BadCredentialsException.class)
    public ResponseEntity<ApiResponse<Void>> handleBadCredentials(BadCredentialsException ex) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(ApiResponse.error("Invalid email or password"));
    }

    // Resource not found (e.g., user not in database)
    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleResourceNotFound(ResourceNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiResponse.error(ex.getMessage()));
    }

    // Bad request (e.g., email already registered)
    @ExceptionHandler(BadRequestException.class)
    public ResponseEntity<ApiResponse<Void>> handleBadRequest(BadRequestException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(ex.getMessage()));
    }

    // Refresh token errors
    @ExceptionHandler(TokenRefreshException.class)
    public ResponseEntity<ApiResponse<Void>> handleTokenRefresh(TokenRefreshException ex) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(ApiResponse.error(ex.getMessage()));
    }

    // Validation errors (from @Valid on request DTOs)
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Map<String, String>>> handleValidation(
            MethodArgumentNotValidException ex
    ) {
        Map<String, String> errors = new HashMap<>();
        ex.getBindingResult().getAllErrors().forEach(error -> {
            String fieldName = ((FieldError) error).getField();
            String errorMessage = error.getDefaultMessage();
            errors.put(fieldName, errorMessage);
        });
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.<Map<String, String>>builder()
                        .success(false)
                        .message("Validation failed")
                        .data(errors)
                        .build());
    }

    // Method-level @PreAuthorize failures
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiResponse<Void>> handleAccessDenied(AccessDeniedException ex) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(ApiResponse.error("You don't have permission to access this resource"));
    }

    // Catch-all for unexpected errors
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleGeneral(Exception ex) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.error("An unexpected error occurred: " + ex.getMessage()));
    }
}
```

### Note about `@PreAuthorize` exceptions

When `@PreAuthorize` fails, it throws `AccessDeniedException` from within the controller (technically, from the AOP proxy around the controller). Since this happens **inside** the `DispatcherServlet`, the `@RestControllerAdvice` **does** catch it. So we handle it in both places for complete coverage.

---

## Layer 3: Custom Exception Classes

We define custom exceptions to make our code more expressive:

### ResourceNotFoundException

```java
public class ResourceNotFoundException extends RuntimeException {

    public ResourceNotFoundException(String message) {
        super(message);
    }

    public ResourceNotFoundException(String resource, String field, Object value) {
        super(String.format("%s not found with %s: '%s'", resource, field, value));
    }
}
```

Usage:
```java
User user = userRepository.findById(id)
    .orElseThrow(() -> new ResourceNotFoundException("User", "id", id));
// Message: "User not found with id: '42'"
```

### BadRequestException

```java
public class BadRequestException extends RuntimeException {
    public BadRequestException(String message) {
        super(message);
    }
}
```

Usage:
```java
if (userRepository.existsByEmail(email)) {
    throw new BadRequestException("Email is already registered");
}
```

### TokenRefreshException

```java
public class TokenRefreshException extends RuntimeException {
    public TokenRefreshException(String token, String message) {
        super(String.format("Token [%s] failed: %s", token, message));
    }
}
```

Usage:
```java
if (token.getExpiryDate().isBefore(Instant.now())) {
    throw new TokenRefreshException(token.getToken(), "Refresh token has expired");
}
```

---

## The Unified API Response Format

Every response — success or error — follows the same structure:

```java
@Data
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ApiResponse<T> {
    private boolean success;
    private String message;
    private T data;
    private LocalDateTime timestamp;
}
```

### Success Response

```json
{
    "success": true,
    "message": "Login successful",
    "data": {
        "accessToken": "eyJhbG...",
        "refreshToken": "abc-123",
        "tokenType": "Bearer",
        "user": { ... }
    },
    "timestamp": "2024-03-15T10:30:00"
}
```

### Error Response

```json
{
    "success": false,
    "message": "Invalid email or password",
    "timestamp": "2024-03-15T10:30:00"
}
```

### Validation Error Response

```json
{
    "success": false,
    "message": "Validation failed",
    "data": {
        "email": "Invalid email format",
        "password": "Password must be at least 8 characters"
    },
    "timestamp": "2024-03-15T10:30:00"
}
```

The `@JsonInclude(JsonInclude.Include.NON_NULL)` annotation ensures `data` is omitted when it's null (for error responses).

---

## Validation Error Handling in Detail

When a request body fails `@Valid` validation:

```java
// RegisterRequest with invalid data:
// { "email": "not-an-email", "password": "weak", "firstName": "" }

// Validation annotations:
@NotBlank(message = "Email is required")
@Email(message = "Invalid email format")
private String email;

@Size(min = 8, message = "Password must be at least 8 characters")
private String password;

@NotBlank(message = "First name is required")
private String firstName;
```

Spring throws `MethodArgumentNotValidException` before the controller method is called. Our handler extracts each field error:

```java
@ExceptionHandler(MethodArgumentNotValidException.class)
public ResponseEntity<?> handleValidation(MethodArgumentNotValidException ex) {
    Map<String, String> errors = new HashMap<>();
    ex.getBindingResult().getAllErrors().forEach(error -> {
        String fieldName = ((FieldError) error).getField();
        String message = error.getDefaultMessage();
        errors.put(fieldName, message);
    });
    // Returns: {"email": "Invalid email format", "password": "Password must be...", "firstName": "First name is required"}
}
```

---

## Security Best Practices for Error Handling

### 1. Don't Leak Internal Details

Bad:
```json
{"error": "org.postgresql.util.PSQLException: ERROR: relation \"users\" does not exist"}
```

Good:
```json
{"success": false, "message": "An unexpected error occurred"}
```

Stack traces, database names, table structures — none of this should reach the client.

### 2. Don't Reveal User Existence

Bad:
```json
{"error": "Password is incorrect for user john@example.com"}
```

Good:
```json
{"success": false, "message": "Invalid email or password"}
```

The first response tells an attacker that `john@example.com` is a valid account. The second reveals nothing.

### 3. Use Consistent HTTP Status Codes

| Status | Meaning | When to use |
|--------|---------|-------------|
| 200 | OK | Successful operation |
| 201 | Created | Successful registration |
| 400 | Bad Request | Invalid input, validation errors, business rule violations |
| 401 | Unauthorized | Not authenticated (no token, expired token, bad credentials) |
| 403 | Forbidden | Authenticated but not authorized (wrong role/permission) |
| 404 | Not Found | Resource doesn't exist |
| 500 | Internal Server Error | Unexpected server errors |

### 4. Log Errors Server-Side

Even though we don't send details to the client, we log everything server-side:

```java
logger.error("Unauthorized error: {}", authException.getMessage());
logger.error("Access denied error: {}", accessDeniedException.getMessage());
```

This helps with debugging and security monitoring.

---

## Exception Flow Diagram

```
                            Request arrives
                                 │
                    ┌────────────▼───────────────┐
                    │    Security Filter Chain     │
                    │                             │
                    │  No token/invalid token?    │
                    │  ├─► AuthenticationEntryPoint│──► 401 JSON
                    │  │                          │
                    │  Wrong role?                 │
                    │  ├─► AccessDeniedHandler     │──► 403 JSON
                    │  │                          │
                    │  All good? ───────────────► │
                    └────────────┬────────────────┘
                                 │
                    ┌────────────▼───────────────┐
                    │      Controller Layer        │
                    │                             │
                    │  @Valid fails?               │
                    │  ├─► MethodArgumentNotValid  │──► 400 JSON
                    │  │                          │
                    │  @PreAuthorize fails?        │
                    │  ├─► AccessDeniedException   │──► 403 JSON
                    │  │                          │
                    │  Controller calls service ──│──►┐
                    └─────────────────────────────┘   │
                                                      │
                    ┌─────────────────────────────────▼┐
                    │       Service Layer               │
                    │                                   │
                    │  User not found?                   │
                    │  ├─► ResourceNotFoundException     │──► 404 JSON
                    │  │                                │
                    │  Invalid input?                    │
                    │  ├─► BadRequestException           │──► 400 JSON
                    │  │                                │
                    │  Token expired?                    │
                    │  ├─► TokenRefreshException         │──► 403 JSON
                    │  │                                │
                    │  Wrong password?                   │
                    │  ├─► BadCredentialsException       │──► 401 JSON
                    │  │                                │
                    │  Unexpected error?                 │
                    │  └─► Exception                     │──► 500 JSON
                    └───────────────────────────────────┘
```

---

## Common Interview Questions

**Q: How does Spring Security handle authentication failures?**
A: Spring Security uses `ExceptionTranslationFilter` to catch `AuthenticationException` and delegates to an `AuthenticationEntryPoint`. In our project, `JwtAuthenticationEntryPoint` returns a 401 JSON response. For controller-level auth errors (like wrong password during login), `@RestControllerAdvice` catches `BadCredentialsException`.

**Q: What's the difference between `AuthenticationEntryPoint` and `AccessDeniedHandler`?**
A: `AuthenticationEntryPoint` handles cases where the user is **not authenticated** (no token, expired token) → 401. `AccessDeniedHandler` handles cases where the user IS authenticated but **lacks permission** → 403.

**Q: Why do you need both filter-level and controller-level exception handling?**
A: Security filters run **before** the DispatcherServlet. Exceptions thrown in filters don't reach `@RestControllerAdvice`. We need `AuthenticationEntryPoint` and `AccessDeniedHandler` for filter-level security exceptions, and `@RestControllerAdvice` for controller/service-level exceptions.

**Q: How do you handle validation errors?**
A: We use `@Valid` on request DTOs with annotations like `@NotBlank`, `@Email`, `@Size`, and `@Pattern`. When validation fails, Spring throws `MethodArgumentNotValidException`, which our `GlobalExceptionHandler` catches and converts into a structured JSON response with field-level error messages.

---

## Files in This Project Related to This Chapter

| File | Purpose |
|------|---------|
| `config/JwtAuthenticationEntryPoint.java` | Handles 401 — unauthenticated access |
| `config/CustomAccessDeniedHandler.java` | Handles 403 — unauthorized access |
| `exception/GlobalExceptionHandler.java` | `@RestControllerAdvice` for all exceptions |
| `exception/ResourceNotFoundException.java` | Custom 404 exception |
| `exception/BadRequestException.java` | Custom 400 exception |
| `exception/TokenRefreshException.java` | Custom refresh token exception |
| `dto/response/ApiResponse.java` | Unified response wrapper |
| `config/SecurityConfig.java` | Registers entry point and access denied handler |

---

*Previous: [09 — CSRF and CORS](./09-CSRF-and-CORS.md) | Next: [11 — Audit Logging with AOP](./11-Audit-Logging-with-AOP.md)*
