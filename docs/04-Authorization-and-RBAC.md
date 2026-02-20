# 04 — Authorization and RBAC (Role-Based Access Control)

## Authentication vs. Authorization

These two concepts are often confused, so let's be crystal clear:

| | Authentication | Authorization |
|---|---|---|
| **Question** | "Who are you?" | "What can you do?" |
| **Analogy** | Showing your ID at the door | Checking if your ticket allows backstage access |
| **When** | At login time | On every request, after authentication |
| **Failure** | 401 Unauthorized | 403 Forbidden |
| **Spring class** | `AuthenticationManager` | `AuthorizationManager` |

Authentication happens first. If you don't know **who** someone is, you can't determine **what** they're allowed to do.

---

## What is RBAC?

**Role-Based Access Control** is a security model where permissions are assigned to **roles**, and roles are assigned to **users**. Instead of directly giving User A the permission to delete records, you:

1. Create a role called `ADMIN`
2. Give the `ADMIN` role the `DELETE_USERS` permission
3. Assign the `ADMIN` role to User A

This is much more manageable because:
- When a new admin joins, you just assign the `ADMIN` role (instead of copying 50 individual permissions)
- When you need to change what admins can do, you modify the role (instead of updating every admin user)

---

## Our RBAC Database Design

We have a **5-table design** with many-to-many relationships:

```
┌─────────────┐     ┌─────────────┐     ┌─────────────┐
│    users     │     │    roles     │     │ permissions  │
├─────────────┤     ├─────────────┤     ├─────────────┤
│ id          │     │ id          │     │ id          │
│ first_name  │     │ name        │     │ name        │
│ last_name   │     │ description │     │ description │
│ email       │     └──────┬──────┘     └──────┬──────┘
│ password    │            │                   │
└──────┬──────┘            │                   │
       │            ┌──────┴──────┐     ┌──────┴──────────┐
       │            │             │     │                  │
  ┌────┴─────┐   ┌─┴───────────┐ └─────┤ role_permissions │
  │user_roles│   │ user_roles  │       ├──────────────────┤
  ├──────────┤   ├─────────────┤       │ role_id (FK)     │
  │user_id   │   │ user_id(FK) │       │ permission_id(FK)│
  │role_id   │   │ role_id(FK) │       └──────────────────┘
  └──────────┘   └─────────────┘

```

### Why Many-to-Many?

- A **user** can have **multiple roles** (e.g., both `ROLE_USER` and `ROLE_MANAGER`)
- A **role** can have **multiple permissions** (e.g., `ROLE_ADMIN` has `READ_USERS`, `CREATE_USERS`, `UPDATE_USERS`, `DELETE_USERS`)
- A **role** can be assigned to **multiple users**
- A **permission** can belong to **multiple roles**

### The JPA Entity Relationships

**User → Roles** (Many-to-Many):

```java
// User.java
@ManyToMany(fetch = FetchType.EAGER)
@JoinTable(
    name = "user_roles",
    joinColumns = @JoinColumn(name = "user_id"),
    inverseJoinColumns = @JoinColumn(name = "role_id")
)
private Set<Role> roles = new HashSet<>();
```

**Role → Permissions** (Many-to-Many):

```java
// Role.java
@ManyToMany(fetch = FetchType.EAGER)
@JoinTable(
    name = "role_permissions",
    joinColumns = @JoinColumn(name = "role_id"),
    inverseJoinColumns = @JoinColumn(name = "permission_id")
)
private Set<Permission> permissions = new HashSet<>();
```

**Why `FetchType.EAGER`?** Because when Spring Security loads a user, it needs their roles and permissions **immediately** to build the `GrantedAuthority` list. Lazy loading would cause `LazyInitializationException` outside a transaction.

---

## Our Roles and Permissions

Defined in the `DataSeeder`:

### Roles

| Role | Description | Assigned Permissions |
|------|-------------|---------------------|
| `ROLE_USER` | Standard user | `READ_USERS` |
| `ROLE_MANAGER` | Team manager | `READ_USERS`, `CREATE_USERS`, `UPDATE_USERS` |
| `ROLE_ADMIN` | Full administrator | `READ_USERS`, `CREATE_USERS`, `UPDATE_USERS`, `DELETE_USERS` |

### Permissions

| Permission | Description |
|------------|-------------|
| `READ_USERS` | Can view user data |
| `CREATE_USERS` | Can create new users |
| `UPDATE_USERS` | Can modify existing users |
| `DELETE_USERS` | Can delete users and remove roles |

### How Authorities Are Built

When `UserDetailsImpl.build(user)` is called, we flatten roles AND permissions into a single list of authorities:

```java
public static UserDetailsImpl build(User user) {
    Set<GrantedAuthority> authorities = new HashSet<>();

    user.getRoles().forEach(role -> {
        // Add the role itself: ROLE_ADMIN
        authorities.add(new SimpleGrantedAuthority(role.getName().name()));

        // Add each permission: READ_USERS, DELETE_USERS, etc.
        role.getPermissions().forEach(permission ->
            authorities.add(new SimpleGrantedAuthority(permission.getName()))
        );
    });

    return new UserDetailsImpl(..., authorities);
}
```

For an admin user, the authorities list looks like:

```
[ROLE_ADMIN, READ_USERS, CREATE_USERS, UPDATE_USERS, DELETE_USERS]
```

For a regular user:

```
[ROLE_USER, READ_USERS]
```

---

## Two Levels of Authorization

Spring Security enforces authorization at two levels:

### Level 1: URL-Based Authorization (coarse-grained)

Configured in `SecurityFilterChain`:

```java
// SecurityConfig.java
.authorizeHttpRequests(auth -> auth
    .requestMatchers("/api/auth/**").permitAll()           // anyone
    .requestMatchers("/api/public/**").permitAll()          // anyone
    .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll() // CORS preflight
    .requestMatchers("/api/admin/**").hasRole("ADMIN")      // ADMIN only
    .requestMatchers("/api/manager/**").hasAnyRole("ADMIN", "MANAGER") // ADMIN or MANAGER
    .anyRequest().authenticated()                           // everyone else: must be logged in
)
```

**How `hasRole()` works**: When you write `hasRole("ADMIN")`, Spring Security checks if the user has the authority `ROLE_ADMIN`. Note the automatic `ROLE_` prefix! This is why our role enum uses `ROLE_ADMIN`, not just `ADMIN`.

**Order matters**: Rules are evaluated **top to bottom**. The first matching rule wins. Always put more specific rules before more general ones.

### Level 2: Method-Based Authorization (fine-grained)

Enabled with `@EnableMethodSecurity` and used via annotations on methods:

```java
// AdminController.java

// Only ADMIN role can access (whole controller)
@PreAuthorize("hasRole('ADMIN')")
public class AdminController {

    // Additionally requires DELETE_USERS permission
    @PreAuthorize("hasAuthority('DELETE_USERS')")
    public ResponseEntity<?> deleteUser(@PathVariable Long userId) { ... }

    // Additionally requires CREATE_USERS permission
    @PreAuthorize("hasAuthority('CREATE_USERS')")
    public ResponseEntity<?> assignRole(...) { ... }
}
```

```java
// UserController.java

// MANAGER or ADMIN can access
@PreAuthorize("hasAnyRole('MANAGER', 'ADMIN')")
public ResponseEntity<?> getManagerData() { ... }
```

---

## `hasRole()` vs. `hasAuthority()` — The Critical Difference

This is one of the **most commonly asked interview questions** about Spring Security. Understanding this is essential.

### `hasRole("ADMIN")`

- Automatically prepends `ROLE_` to the value
- So `hasRole("ADMIN")` checks for the authority `ROLE_ADMIN`
- Used for **role-based** checks

### `hasAuthority("DELETE_USERS")`

- Checks for the **exact** string in the authorities list
- No prefix is added
- Used for **permission-based** checks

### Example:

If a user has authorities: `[ROLE_ADMIN, READ_USERS, DELETE_USERS]`

| Expression | Checks for | Result |
|------------|-----------|--------|
| `hasRole('ADMIN')` | `ROLE_ADMIN` | **true** |
| `hasRole('USER')` | `ROLE_USER` | **false** |
| `hasAuthority('ROLE_ADMIN')` | `ROLE_ADMIN` | **true** |
| `hasAuthority('ADMIN')` | `ADMIN` | **false** (no `ROLE_` prefix!) |
| `hasAuthority('DELETE_USERS')` | `DELETE_USERS` | **true** |
| `hasAuthority('READ_USERS')` | `READ_USERS` | **true** |

### Rule of thumb:

- Use `hasRole()` when checking **role membership** (ADMIN, USER, MANAGER)
- Use `hasAuthority()` when checking **specific permissions** (READ_USERS, DELETE_USERS)
- Never use `hasRole('ROLE_ADMIN')` — that would check for `ROLE_ROLE_ADMIN`

---

## @PreAuthorize — The Power Tool

`@PreAuthorize` evaluates a **SpEL (Spring Expression Language)** expression **before** the method executes. If it evaluates to `false`, the method is never called, and a `403 Forbidden` is returned.

### Common expressions:

```java
// Single role check
@PreAuthorize("hasRole('ADMIN')")

// Multiple roles (OR logic)
@PreAuthorize("hasAnyRole('ADMIN', 'MANAGER')")

// Permission check
@PreAuthorize("hasAuthority('DELETE_USERS')")

// Multiple permissions (OR logic)
@PreAuthorize("hasAnyAuthority('CREATE_USERS', 'UPDATE_USERS')")

// AND logic — must be ADMIN AND have DELETE permission
@PreAuthorize("hasRole('ADMIN') and hasAuthority('DELETE_USERS')")

// OR logic — ADMIN or has specific permission
@PreAuthorize("hasRole('ADMIN') or hasAuthority('CREATE_USERS')")

// Access the method arguments
@PreAuthorize("#userId == authentication.principal.id or hasRole('ADMIN')")
public void updateUser(Long userId) { ... }

// Access the authenticated user
@PreAuthorize("authentication.principal.email == #email")
public void getProfile(String email) { ... }
```

### @PostAuthorize

Sometimes you need to check authorization **after** the method executes (e.g., to check the returned object):

```java
@PostAuthorize("returnObject.email == authentication.principal.email or hasRole('ADMIN')")
public User getUserById(Long id) {
    return userRepository.findById(id).orElseThrow();
}
```

This allows the user to see their **own** data, or requires ADMIN role to see others.

### @Secured (older alternative)

```java
@Secured("ROLE_ADMIN")           // same as @PreAuthorize("hasRole('ADMIN')")
@Secured({"ROLE_ADMIN", "ROLE_MANAGER"})  // OR logic
```

`@Secured` is simpler but less powerful — no SpEL, no AND logic, no method parameter access. Prefer `@PreAuthorize`.

---

## Enabling Method Security

Method-level security doesn't work by default. You must enable it:

```java
@Configuration
@EnableWebSecurity
@EnableMethodSecurity   // ← THIS LINE
public class SecurityConfig {
    // ...
}
```

`@EnableMethodSecurity` enables:
- `@PreAuthorize` and `@PostAuthorize` (enabled by default)
- `@PreFilter` and `@PostFilter` (enabled by default)
- `@Secured` (disabled by default, enable with `@EnableMethodSecurity(securedEnabled = true)`)
- JSR-250 `@RolesAllowed` (disabled by default, enable with `@EnableMethodSecurity(jsr250Enabled = true)`)

Under the hood, this uses **Spring AOP** to create proxy objects around your beans. Before a secured method is called, the proxy checks the security expression.

---

## URL-Based vs. Method-Based — When to Use Which?

| Aspect | URL-Based | Method-Based |
|--------|-----------|-------------|
| **Granularity** | Coarse (entire URL patterns) | Fine (individual methods) |
| **Where** | `SecurityFilterChain` configuration | `@PreAuthorize` on methods |
| **Best for** | Broad access rules (all of `/api/admin/**`) | Specific operations (only admins with DELETE permission) |
| **Checked when** | Before the request reaches the controller | Before the method executes |
| **Applies to** | HTTP endpoints only | Any Spring bean method (services, repositories, etc.) |

**Best practice**: Use **both** together. URL-based for broad strokes, method-based for fine details:

```java
// URL-based: Only ADMIN can access /api/admin/**
.requestMatchers("/api/admin/**").hasRole("ADMIN")

// Method-based: Among admins, only those with DELETE_USERS permission can delete
@PreAuthorize("hasAuthority('DELETE_USERS')")
public void deleteUser(Long userId) { ... }
```

This is **defense in depth** — even if one layer has a bug, the other still protects.

---

## How Authorization Decisions Are Made

When a security check fails, here's what happens:

### For URL-based (HTTP 401 vs 403):

```
Request to /api/admin/users

User NOT authenticated?
    → AuthenticationEntryPoint → 401 Unauthorized
    → "You need to log in"

User authenticated but NOT ADMIN?
    → AccessDeniedHandler → 403 Forbidden
    → "You don't have permission"

User authenticated AND is ADMIN?
    → Request proceeds to controller
```

### For method-based:

```
Call to deleteUser() with @PreAuthorize("hasAuthority('DELETE_USERS')")

User doesn't have DELETE_USERS authority?
    → AccessDeniedException thrown
    → Caught by GlobalExceptionHandler
    → 403 Forbidden response

User has DELETE_USERS authority?
    → Method executes normally
```

---

## The Role Assignment API

Our `AdminController` allows admins to dynamically assign and remove roles:

```java
// Assign a role
@PostMapping("/users/{userId}/roles/{roleName}")
@PreAuthorize("hasAuthority('CREATE_USERS')")
public ResponseEntity<?> assignRole(Long userId, String roleName) {
    UserResponse user = adminService.assignRole(userId, roleName);
    return ResponseEntity.ok(ApiResponse.success("Role assigned successfully", user));
}
```

In the service layer:

```java
// AdminService.java
public UserResponse assignRole(Long userId, String roleName) {
    User user = userRepository.findById(userId)
            .orElseThrow(() -> new ResourceNotFoundException("User", "id", userId));

    // Validate the role name
    RoleName roleEnum = RoleName.valueOf(roleName);  // throws if invalid

    Role role = roleRepository.findByName(roleEnum)
            .orElseThrow(() -> new ResourceNotFoundException("Role", "name", roleName));

    user.getRoles().add(role);
    user = userRepository.save(user);

    return UserResponse.fromEntity(user);
}
```

After a role is assigned, the user's **next JWT** will contain the new authorities. The current JWT is still valid with the old authorities until it expires (15 minutes).

---

## Common Interview Questions

**Q: What's the difference between `hasRole()` and `hasAuthority()`?**
A: `hasRole("ADMIN")` checks for the authority `ROLE_ADMIN` (auto-prefixes `ROLE_`). `hasAuthority("DELETE_USERS")` checks for the exact string `DELETE_USERS`. Use `hasRole()` for role checks and `hasAuthority()` for permission checks.

**Q: What is the advantage of RBAC over direct permission assignment?**
A: Manageability. Instead of assigning 50 permissions to each of 1000 users, you create 5 roles with those permissions and assign roles to users. Changing what a role can do automatically affects all users with that role.

**Q: Where is authorization checked — before or after the controller method?**
A: URL-based authorization is checked by filters **before** the request reaches the controller. Method-level authorization (`@PreAuthorize`) is checked by AOP proxies **before** the method body executes. `@PostAuthorize` is checked **after** the method returns.

**Q: What happens if both URL-based and method-based security deny access?**
A: URL-based security is checked first (in the filter chain). If it denies access, the request never reaches the controller, so method-based security never runs. If URL-based allows but method-based denies, you get a 403.

**Q: Can you secure non-controller methods with `@PreAuthorize`?**
A: Yes. `@PreAuthorize` works on any Spring bean method — services, repositories, etc. But the bean must be managed by Spring (created via `@Service`, `@Component`, etc.) because Spring AOP creates proxies for the security checks.

---

## Files in This Project Related to This Chapter

| File | Purpose |
|------|---------|
| `entity/Role.java` | Role entity with ManyToMany to Permission |
| `entity/Permission.java` | Permission entity |
| `entity/User.java` | User entity with ManyToMany to Role |
| `enums/RoleName.java` | Enum: ROLE_USER, ROLE_MANAGER, ROLE_ADMIN |
| `config/UserDetailsImpl.java` | Builds authorities from roles + permissions |
| `config/SecurityConfig.java` | URL-based authorization rules + @EnableMethodSecurity |
| `controller/AdminController.java` | @PreAuthorize with hasRole and hasAuthority |
| `controller/UserController.java` | @PreAuthorize with hasAnyRole |
| `service/AdminService.java` | Role assignment/removal logic |
| `config/DataSeeder.java` | Seeds roles and permissions on startup |

---

*Previous: [03 — JWT Token Security](./03-JWT-Token-Security.md) | Next: [05 — Security Filter Chain](./05-Security-Filter-Chain.md)*
