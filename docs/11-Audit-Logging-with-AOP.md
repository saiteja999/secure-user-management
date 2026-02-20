# 11 — Audit Logging with AOP (Aspect-Oriented Programming)

## Why Audit Logging?

In enterprise applications, you need to know **who did what, when, and from where**. This is audit logging — a record of significant actions:

- Who registered a new account?
- Who logged in, and from which IP address?
- Which admin deleted a user?
- Who changed a role assignment?

Audit logs are required for:
- **Security compliance** (PCI-DSS, HIPAA, SOC 2, GDPR)
- **Incident investigation** ("Who deleted the production data at 3 AM?")
- **User activity monitoring** (detecting suspicious behavior)
- **Debugging** (understanding what happened before a bug)

---

## The Problem: Cross-Cutting Concerns

Where do you put audit logging code? Let's say you want to log every admin action:

### Approach 1: Inline Logging (The Bad Way)

```java
@PostMapping("/users/{userId}/roles/{roleName}")
public ResponseEntity<?> assignRole(Long userId, String roleName) {
    // Audit logging code 👎
    String performer = SecurityContextHolder.getContext().getAuthentication().getName();
    String ip = request.getRemoteAddr();
    AuditLog log = new AuditLog("ASSIGN_ROLE", performer, "userId=" + userId, ip);
    auditLogRepository.save(log);

    // Actual business logic
    UserResponse user = adminService.assignRole(userId, roleName);
    return ResponseEntity.ok(ApiResponse.success("Role assigned", user));
}

@DeleteMapping("/users/{userId}")
public ResponseEntity<?> deleteUser(Long userId) {
    // Same audit logging code copy-pasted 👎
    String performer = SecurityContextHolder.getContext().getAuthentication().getName();
    String ip = request.getRemoteAddr();
    AuditLog log = new AuditLog("DELETE_USER", performer, "userId=" + userId, ip);
    auditLogRepository.save(log);

    // Actual business logic
    adminService.deleteUser(userId);
    return ResponseEntity.ok(ApiResponse.success("User deleted"));
}
```

Problems:
- **Code duplication**: The same logging code appears in every method
- **Violation of SRP**: Controllers handle both business logic and audit logging
- **Hard to maintain**: Adding a new field to audit logs means changing every method
- **Easy to forget**: A new endpoint might miss the logging code

This is a classic **cross-cutting concern** — functionality that cuts across multiple modules.

---

## Approach 2: AOP (The Good Way)

**Aspect-Oriented Programming** lets you define behavior (like logging) **once** and apply it **declaratively** to multiple methods.

Instead of putting logging code in every method, you:
1. Create an **annotation** that marks methods to be audited
2. Create an **aspect** that automatically runs before/after annotated methods
3. Add the annotation to any method you want to audit

```java
// Just add @Auditable to any method — the aspect handles the rest!
@PostMapping("/users/{userId}/roles/{roleName}")
@Auditable(action = "ASSIGN_ROLE")    // ← That's ALL you add
public ResponseEntity<?> assignRole(Long userId, String roleName) {
    UserResponse user = adminService.assignRole(userId, roleName);
    return ResponseEntity.ok(ApiResponse.success("Role assigned", user));
}
```

Clean, declarative, zero duplication.

---

## How AOP Works — Concepts

### 1. Aspect

A module that encapsulates a cross-cutting concern. In our case, the `AuditAspect` class is the aspect that handles audit logging.

```java
@Aspect       // "I am an aspect"
@Component    // "I am a Spring bean"
public class AuditAspect {
    // ...
}
```

### 2. Join Point

A point during the execution of the program where an aspect can be applied. In Spring AOP, join points are always **method executions**.

Examples of join points:
- When `assignRole()` is called
- When `deleteUser()` is called
- When `register()` is called

### 3. Advice

The action taken by the aspect at a particular join point. There are several types:

| Advice Type | When it runs | Use case |
|-------------|-------------|----------|
| `@Before` | Before the method executes | Input validation, permission checks |
| `@After` | After the method (regardless of outcome) | Resource cleanup |
| `@AfterReturning` | After successful method execution | Logging success |
| `@AfterThrowing` | After method throws an exception | Error logging |
| `@Around` | Wraps the method (before AND after) | Timing, transactions, our audit logging |

### 4. Pointcut

An expression that selects which join points (methods) the advice applies to. Common pointcut types:

```java
// Match all methods in a package
@Around("execution(* com.security.usermanagement.controller.*.*(..))")

// Match methods with a specific annotation
@Around("@annotation(auditable)")

// Match all public methods
@Around("execution(public * *(..))")

// Match methods in classes with a specific annotation
@Around("@within(org.springframework.web.bind.annotation.RestController)")
```

### 5. The Proxy Pattern

Spring AOP uses the **proxy pattern**. When you mark a class as an aspect target, Spring creates a **proxy** wrapper around the actual bean:

```
Without AOP:
  Controller (real object)
  └── assignRole() executes directly

With AOP:
  Controller Proxy (generated by Spring)
  └── interceptor: AuditAspect.audit()
      └── Controller (real object)
          └── assignRole() executes
```

When someone calls `controller.assignRole()`, they're actually calling the proxy, which runs the aspect advice and then calls the real method.

---

## Our Implementation

### Step 1: The Custom Annotation

```java
@Target(ElementType.METHOD)      // Can only be placed on methods
@Retention(RetentionPolicy.RUNTIME)  // Available at runtime (for reflection)
public @interface Auditable {
    String action();  // Describes what action is being audited
}
```

`@Target(ElementType.METHOD)` means this annotation can only go on methods (not classes, fields, etc.).

`@Retention(RetentionPolicy.RUNTIME)` means the annotation data is available at runtime — the AOP framework can read it via reflection.

### Step 2: The Audit Aspect

```java
@Aspect
@Component
@RequiredArgsConstructor
public class AuditAspect {

    private final AuditLogRepository auditLogRepository;

    @Around("@annotation(auditable)")
    public Object audit(ProceedingJoinPoint joinPoint, Auditable auditable) throws Throwable {
        // 1. Execute the actual method
        Object result = joinPoint.proceed();

        // 2. Get the authenticated user's name
        String performedBy = "anonymous";
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated()) {
            performedBy = auth.getName();
        }

        // 3. Get the client's IP address
        String ipAddress = getClientIp();

        // 4. Create and save the audit log
        AuditLog log = AuditLog.builder()
                .action(auditable.action())
                .performedBy(performedBy)
                .details(joinPoint.getSignature().toShortString()
                         + " | args: " + Arrays.toString(joinPoint.getArgs()))
                .ipAddress(ipAddress)
                .build();

        auditLogRepository.save(log);

        // 5. Return the original method's result
        return result;
    }

    private String getClientIp() {
        try {
            ServletRequestAttributes attrs =
                    (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
            if (attrs != null) {
                HttpServletRequest request = attrs.getRequest();
                String xForwardedFor = request.getHeader("X-Forwarded-For");
                if (xForwardedFor != null && !xForwardedFor.isEmpty()) {
                    return xForwardedFor.split(",")[0].trim();
                }
                return request.getRemoteAddr();
            }
        } catch (Exception ignored) {
        }
        return "unknown";
    }
}
```

### Let's Break Down the Aspect

#### The `@Around` Advice

```java
@Around("@annotation(auditable)")
public Object audit(ProceedingJoinPoint joinPoint, Auditable auditable) throws Throwable {
```

- `@Around` — This advice wraps the target method. We control when the method executes by calling `joinPoint.proceed()`.
- `"@annotation(auditable)"` — The pointcut: match any method annotated with `@Auditable`. The lowercase `auditable` binds the annotation instance to the method parameter.
- `ProceedingJoinPoint` — Represents the method being called. We can:
  - Call `proceed()` to execute the method
  - Call `getArgs()` to see the method arguments
  - Call `getSignature()` to see the method name

#### Why `@Around` Instead of `@AfterReturning`?

We use `@Around` because:
1. We need access to `ProceedingJoinPoint` to get method arguments
2. We only log **after successful** execution (if the method throws, we don't call `auditLogRepository.save()`)
3. We can add pre-execution logic in the future (timing, etc.)

#### Getting the Authenticated User

```java
Authentication auth = SecurityContextHolder.getContext().getAuthentication();
if (auth != null && auth.isAuthenticated()) {
    performedBy = auth.getName();  // Returns the email
}
```

We pull the current user from the `SecurityContextHolder` — the same ThreadLocal where our JWT filter stored the authentication.

#### Getting the Client IP

```java
private String getClientIp() {
    HttpServletRequest request = ((ServletRequestAttributes)
            RequestContextHolder.getRequestAttributes()).getRequest();

    // Check for proxy headers first (if behind a load balancer/reverse proxy)
    String xForwardedFor = request.getHeader("X-Forwarded-For");
    if (xForwardedFor != null) {
        return xForwardedFor.split(",")[0].trim();  // First IP in the chain
    }
    return request.getRemoteAddr();  // Direct IP
}
```

`X-Forwarded-For` is a standard header set by proxies/load balancers. If the request goes through a proxy, `getRemoteAddr()` returns the proxy's IP, not the client's. The `X-Forwarded-For` header contains the original client IP.

### Step 3: The AuditLog Entity

```java
@Entity
@Table(name = "audit_logs")
public class AuditLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String action;         // "USER_LOGIN", "DELETE_USER", etc.

    @Column(nullable = false)
    private String performedBy;    // Email of the user who performed the action

    @Column(columnDefinition = "TEXT")
    private String details;        // Method signature + arguments

    private String ipAddress;      // Client's IP address

    @CreationTimestamp
    @Column(updatable = false)
    private LocalDateTime timestamp;  // When it happened
}
```

The `@CreationTimestamp` annotation automatically sets the `timestamp` field when the entity is first persisted.

### Step 4: Usage in Controllers

```java
// AuthController.java
@PostMapping("/register")
@Auditable(action = "USER_REGISTRATION")
public ResponseEntity<?> register(@Valid @RequestBody RegisterRequest request) { ... }

@PostMapping("/login")
@Auditable(action = "USER_LOGIN")
public ResponseEntity<?> login(@Valid @RequestBody LoginRequest request) { ... }

@PostMapping("/change-password")
@Auditable(action = "PASSWORD_CHANGE")
public ResponseEntity<?> changePassword(...) { ... }

// AdminController.java
@PostMapping("/users/{userId}/roles/{roleName}")
@Auditable(action = "ASSIGN_ROLE")
public ResponseEntity<?> assignRole(...) { ... }

@DeleteMapping("/users/{userId}/roles/{roleName}")
@Auditable(action = "REMOVE_ROLE")
public ResponseEntity<?> removeRole(...) { ... }

@DeleteMapping("/users/{userId}")
@Auditable(action = "DELETE_USER")
public ResponseEntity<?> deleteUser(...) { ... }
```

Adding audit logging to any method is now a **one-liner** — just add `@Auditable(action = "...")`.

---

## What a Sample Audit Log Looks Like

After an admin assigns a role:

```json
{
    "id": 42,
    "action": "ASSIGN_ROLE",
    "performedBy": "admin@example.com",
    "details": "AdminController.assignRole(..) | args: [5, ROLE_MANAGER]",
    "ipAddress": "192.168.1.100",
    "timestamp": "2024-03-15T14:30:45"
}
```

After a user login:

```json
{
    "id": 43,
    "action": "USER_LOGIN",
    "performedBy": "anonymous",
    "details": "AuthController.login(..) | args: [LoginRequest(email=john@example.com, password=***)]",
    "ipAddress": "10.0.0.15",
    "timestamp": "2024-03-15T14:31:00"
}
```

Note: The `performedBy` is "anonymous" for login because the user hasn't been authenticated yet when the method starts. In a more advanced implementation, you could update this after successful authentication.

---

## Viewing Audit Logs (Admin API)

Admins can query audit logs through the API:

```java
// AdminController.java
@GetMapping("/audit-logs")
@PreAuthorize("hasAuthority('READ_USERS')")
public ResponseEntity<ApiResponse<Page<AuditLog>>> getAuditLogs(
        @PageableDefault(size = 50) Pageable pageable
) {
    Page<AuditLog> logs = auditLogRepository.findAllByOrderByTimestampDesc(pageable);
    return ResponseEntity.ok(ApiResponse.success("Audit logs retrieved", logs));
}
```

The repository supports pagination and filtering:

```java
public interface AuditLogRepository extends JpaRepository<AuditLog, Long> {
    Page<AuditLog> findAllByOrderByTimestampDesc(Pageable pageable);
    Page<AuditLog> findByPerformedByOrderByTimestampDesc(String performedBy, Pageable pageable);
}
```

---

## Spring AOP vs. AspectJ

Spring uses two AOP implementations:

| Feature | Spring AOP | AspectJ |
|---------|-----------|---------|
| Mechanism | Runtime proxies (JDK or CGLIB) | Compile-time or load-time weaving |
| Join points | Method execution only | Method, constructor, field access, etc. |
| Performance | Slight overhead per call | No runtime overhead (woven at compile time) |
| Setup | Just add `spring-boot-starter-aop` | Requires AspectJ compiler |
| Limitations | Only works on Spring beans | Works on any Java class |

Our project uses **Spring AOP** (via `spring-boot-starter-aop`), which is simpler and sufficient for our needs.

### Key Spring AOP Limitation

Spring AOP uses proxies. This means:
- **Self-invocation doesn't trigger the aspect**: If `methodA()` calls `methodB()` within the same class, and `methodB()` has `@Auditable`, the aspect won't fire. This is because `methodA()` calls `this.methodB()` directly, bypassing the proxy.
- **Only public methods**: Spring AOP only intercepts calls made through the proxy (public method calls from outside the bean).

```java
@Service
public class UserService {

    @Auditable(action = "DO_SOMETHING")
    public void doSomething() { ... }

    public void doOther() {
        doSomething();  // ← @Auditable WILL NOT fire! (self-invocation)
    }
}
```

If you need to audit self-invocations, you'd need to inject the bean into itself or use AspectJ.

---

## Advanced: Other Uses of AOP in Security

AOP isn't just for audit logging. Here are other security-related uses:

### 1. Performance Monitoring

```java
@Around("@within(org.springframework.web.bind.annotation.RestController)")
public Object measureTime(ProceedingJoinPoint jp) throws Throwable {
    long start = System.currentTimeMillis();
    Object result = jp.proceed();
    long duration = System.currentTimeMillis() - start;
    logger.info("{} executed in {}ms", jp.getSignature().toShortString(), duration);
    return result;
}
```

### 2. Rate Limiting

```java
@Before("@annotation(rateLimited)")
public void checkRateLimit(JoinPoint jp, RateLimited rateLimited) {
    String clientIp = getClientIp();
    if (rateLimiter.isExceeded(clientIp, rateLimited.maxRequests())) {
        throw new TooManyRequestsException("Rate limit exceeded");
    }
}
```

### 3. Input Sanitization

```java
@Before("execution(* com.security..controller.*.*(..))")
public void sanitizeInputs(JoinPoint jp) {
    for (Object arg : jp.getArgs()) {
        if (arg instanceof String str) {
            // Check for SQL injection, XSS, etc.
        }
    }
}
```

---

## Common Interview Questions

**Q: What is AOP and why do you use it?**
A: AOP (Aspect-Oriented Programming) is a programming paradigm that modularizes cross-cutting concerns — functionality that cuts across multiple classes, like logging, security, or transaction management. We use it for audit logging so we don't have to duplicate logging code in every controller method. Instead, we define the logging logic once in an aspect and apply it declaratively with a `@Auditable` annotation.

**Q: What's the difference between `@Around`, `@Before`, and `@After`?**
A: `@Before` runs before the target method. `@After` runs after (regardless of success or failure). `@Around` wraps the method — you control when it executes by calling `proceed()`. `@Around` is the most powerful because you can do things both before and after, and you can even skip the method entirely.

**Q: What are the limitations of Spring AOP?**
A: Spring AOP uses proxy-based interception, so: (1) it only works on Spring beans, (2) it only intercepts public methods, (3) self-invocation within the same class bypasses the proxy and doesn't trigger the aspect. For these edge cases, you'd need AspectJ with compile-time weaving.

**Q: How do you get the current user in an aspect?**
A: Through `SecurityContextHolder.getContext().getAuthentication()`. Since Spring Security stores the authenticated user in a ThreadLocal via the SecurityContext, any code running on the same request thread can access it — including AOP aspects.

**Q: What is a pointcut?**
A: A pointcut is an expression that selects which methods (join points) an aspect's advice should apply to. Common pointcut expressions include `execution(...)` for matching method signatures and `@annotation(...)` for matching annotated methods.

---

## Files in This Project Related to This Chapter

| File | Purpose |
|------|---------|
| `audit/Auditable.java` | Custom annotation to mark methods for auditing |
| `audit/AuditAspect.java` | AOP aspect that intercepts `@Auditable` methods |
| `entity/AuditLog.java` | JPA entity for the `audit_logs` table |
| `repository/AuditLogRepository.java` | Database operations for audit logs |
| `controller/AuthController.java` | Uses `@Auditable` on register, login, change-password |
| `controller/AdminController.java` | Uses `@Auditable` on assign-role, remove-role, delete-user |
| `pom.xml` | Includes `spring-boot-starter-aop` dependency |

---

*Previous: [10 — Exception Handling and Security](./10-Exception-Handling-and-Security.md)*

---

## What's Next?

Congratulations! You've covered all the major Spring Security concepts in this project:

1. **Spring Security Architecture** — Filter chains, beans, configuration
2. **Authentication** — AuthenticationManager, providers, UserDetailsService
3. **JWT Security** — Token generation, validation, stateless auth
4. **Authorization & RBAC** — Roles, permissions, @PreAuthorize
5. **Security Filter Chain** — OncePerRequestFilter, filter order
6. **OAuth2 Social Login** — Google/GitHub integration
7. **Refresh Tokens** — Token rotation, revocation
8. **Password Security** — BCrypt, strength validation, reset flows
9. **CSRF & CORS** — Why CSRF is disabled, CORS configuration
10. **Exception Handling** — Entry points, access denied handlers, global handlers
11. **Audit Logging** — AOP, custom annotations, aspect-based logging

Each concept maps directly to code in this repository. Clone the project, run it, and experiment — that's the best way to learn!
