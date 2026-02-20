# User Management System

A secure RESTful backend built with Spring Boot and Spring Security covering authentication, authorization, JWT, RBAC, OAuth2, audit logging, and more.

## Tech Stack

- Java 17, Spring Boot 3.2
- Spring Security 6 (SecurityFilterChain, method-level security)
- Spring Data JPA + Hibernate + PostgreSQL
- JWT (jjwt 0.12.5) with refresh tokens
- OAuth2 (Google, GitHub)
- AOP-based audit logging
- Docker + Docker Compose

## Database Schema

```
Users ──┐
        ├── user_roles ──┐
Roles ──┘                │
  │                      │
  └── role_permissions ──┘
          │
Permissions ─┘

RefreshTokens (1:1 with User)
AuditLogs
```

## Quick Start

### 1. Start PostgreSQL (Docker)

```bash
docker compose up postgres -d
```

### 2. Run the application

```bash
./mvnw spring-boot:run
```

The app starts on `http://localhost:8080`. On first run, the database is seeded with:
- Roles: `ROLE_USER`, `ROLE_MANAGER`, `ROLE_ADMIN`
- Permissions: `READ_USERS`, `CREATE_USERS`, `UPDATE_USERS`, `DELETE_USERS`
- Admin user: `admin@example.com` / `Admin@123`

### 3. Or run everything in Docker

```bash
docker compose up --build
```

## API Endpoints

### Authentication (`/api/auth`) — Public

| Method | Endpoint              | Description            |
|--------|-----------------------|------------------------|
| POST   | `/register`           | Register a new user    |
| POST   | `/login`              | Login (returns JWT)    |
| POST   | `/refresh-token`      | Refresh access token   |
| POST   | `/forgot-password`    | Request password reset |
| POST   | `/reset-password`     | Reset with token       |
| POST   | `/change-password`    | Change password (auth) |
| POST   | `/logout`             | Revoke refresh token   |

### User (`/api/users`) — Authenticated

| Method | Endpoint         | Description                 |
|--------|------------------|-----------------------------|
| GET    | `/me`            | Get current user profile    |
| PUT    | `/me`            | Update profile              |
| GET    | `/manager-data`  | Manager+ only endpoint      |

### Admin (`/api/admin`) — ROLE_ADMIN only

| Method | Endpoint                          | Description           |
|--------|-----------------------------------|-----------------------|
| GET    | `/users`                          | List all users (paged)|
| GET    | `/users/{id}`                     | Get user by ID        |
| POST   | `/users/{id}/roles/{roleName}`   | Assign role           |
| DELETE | `/users/{id}/roles/{roleName}`   | Remove role           |
| PATCH  | `/users/{id}/toggle-enabled`     | Enable/disable user   |
| PATCH  | `/users/{id}/toggle-lock`        | Lock/unlock user      |
| DELETE | `/users/{id}`                     | Delete user           |
| GET    | `/audit-logs`                     | View audit logs       |

### OAuth2

- `GET /oauth2/authorization/google` — Login with Google
- `GET /oauth2/authorization/github` — Login with GitHub

## Testing with cURL

### Register

```bash
curl -X POST http://localhost:8080/api/auth/register \
  -H "Content-Type: application/json" \
  -d '{
    "firstName": "John",
    "lastName": "Doe",
    "email": "john@example.com",
    "password": "Test@123"
  }'
```

### Login

```bash
curl -X POST http://localhost:8080/api/auth/login \
  -H "Content-Type: application/json" \
  -d '{
    "email": "admin@example.com",
    "password": "Admin@123"
  }'
```

### Access protected endpoint

```bash
curl http://localhost:8080/api/users/me \
  -H "Authorization: Bearer <access_token>"
```

### Refresh token

```bash
curl -X POST http://localhost:8080/api/auth/refresh-token \
  -H "Content-Type: application/json" \
  -d '{"refreshToken": "<refresh_token>"}'
```

## Spring Security Concepts Covered

| Concept                    | Where                                     |
|----------------------------|-------------------------------------------|
| `SecurityFilterChain`      | `SecurityConfig.java`                     |
| `AuthenticationManager`    | `SecurityConfig.java`                     |
| `AuthenticationProvider`   | `DaoAuthenticationProvider` in config     |
| `UserDetailsService`       | `CustomUserDetailsService.java`           |
| `PasswordEncoder`          | BCrypt in `SecurityConfig.java`           |
| `OncePerRequestFilter`     | `JwtAuthenticationFilter.java`            |
| `SecurityContextHolder`    | JWT filter + AuthService                  |
| `@PreAuthorize`            | Controllers (role + permission checks)    |
| `@EnableMethodSecurity`    | `SecurityConfig.java`                     |
| `GrantedAuthority`         | `UserDetailsImpl.java`                    |
| `AuthenticationEntryPoint` | `JwtAuthenticationEntryPoint.java`        |
| `AccessDeniedHandler`      | `CustomAccessDeniedHandler.java`          |
| CORS Configuration         | `SecurityConfig.corsConfigurationSource()`|
| CSRF (disabled for JWT)    | `SecurityConfig.securityFilterChain()`    |
| OAuth2 Login               | `OAuth2AuthenticationSuccessHandler.java` |
| Stateless Sessions         | `SessionCreationPolicy.STATELESS`         |

## Configuration

Set environment variables or edit `application.yml`:

| Variable              | Description                | Default                |
|-----------------------|----------------------------|------------------------|
| `JWT_SECRET`          | Base64-encoded HMAC key    | dev key (change this!) |
| `GOOGLE_CLIENT_ID`    | Google OAuth2 client ID    | placeholder            |
| `GOOGLE_CLIENT_SECRET`| Google OAuth2 secret       | placeholder            |
| `GITHUB_CLIENT_ID`    | GitHub OAuth2 client ID    | placeholder            |
| `GITHUB_CLIENT_SECRET`| GitHub OAuth2 secret       | placeholder            |
| `MAIL_USERNAME`       | SMTP email                 | placeholder            |
| `MAIL_PASSWORD`       | SMTP app password          | placeholder            |

## Documentation

The `docs/` folder contains 11 in-depth guides covering every Spring Security concept used in this project — from authentication and JWT to RBAC, OAuth2, CORS/CSRF, and AOP-based audit logging. These docs were generated with the help of [Cursor](https://www.cursor.com).
