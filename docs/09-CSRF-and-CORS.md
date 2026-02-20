# 09 — CSRF and CORS

These two acronyms sound similar but solve **completely different problems**. Understanding both is essential for interviews and for building secure web applications.

---

# Part 1: CSRF (Cross-Site Request Forgery)

## What is CSRF?

**CSRF** (also called XSRF or "Sea-Surf") is an attack where a malicious website tricks a user's browser into making requests to another website where the user is already authenticated.

### The Classic Attack Scenario

Let's say you're logged into your bank (bank.com) and in another tab you visit a malicious website (evil.com):

```
1. You log into bank.com
   → Browser gets a session cookie for bank.com

2. You visit evil.com (maybe someone sent you a link)
   → evil.com has hidden HTML:

   <img src="https://bank.com/transfer?to=attacker&amount=10000" />

   or worse:

   <form action="https://bank.com/transfer" method="POST" id="evilForm">
     <input type="hidden" name="to" value="attacker" />
     <input type="hidden" name="amount" value="10000" />
   </form>
   <script>document.getElementById('evilForm').submit();</script>

3. Your browser AUTOMATICALLY attaches the bank.com session cookie
   (because cookies are sent to their origin domain regardless of which page initiates the request)

4. bank.com receives a valid request with your session cookie
   → Thinks it's you → Transfers $10,000 to the attacker
```

The core vulnerability: **Browsers automatically attach cookies to requests**, even when the request originates from a different website.

### The CSRF Flow

```
┌──────────────┐         ┌──────────────┐         ┌──────────────┐
│   evil.com   │         │   Browser    │         │   bank.com   │
│  (Attacker)  │         │   (Victim)   │         │  (Your app)  │
└──────┬───────┘         └──────┬───────┘         └──────┬───────┘
       │                        │                        │
       │ Serve malicious page   │                        │
       │───────────────────────►│                        │
       │                        │                        │
       │                        │ Browser auto-sends     │
       │                        │ hidden form + cookies  │
       │                        │───────────────────────►│
       │                        │                        │
       │                        │                  Valid session!
       │                        │                  Execute action
       │                        │                        │
       │                        │     "Transfer complete"│
       │                        │◄───────────────────────│
```

---

## How CSRF Protection Works (Session-Based Apps)

The defense is a **CSRF token** — a random value that the server generates and the client must send back with every state-changing request (POST, PUT, DELETE).

```
1. Server generates a random CSRF token
2. Sends it to the client (in a hidden form field or a cookie)
3. Client includes this token in every POST/PUT/DELETE request
4. Server validates the token matches

evil.com CANNOT read the CSRF token because:
- It can't read bank.com's HTML (Same-Origin Policy)
- It can't read bank.com's cookies from JavaScript (HttpOnly)
- Without the token, the forged request is REJECTED
```

### In Spring Security (session-based apps):

```java
// CSRF is ENABLED by default
http.csrf(Customizer.withDefaults());

// Spring generates a CSRF token and includes it in:
// - Form pages: as a hidden <input> field
// - SPA apps: as a cookie named XSRF-TOKEN
// - API calls: must be sent as X-XSRF-TOKEN header
```

---

## Why We Disable CSRF (JWT-Based Apps)

In our project:

```java
// SecurityConfig.java
http.csrf(AbstractHttpConfigurer::disable);
```

### Why is this safe?

CSRF attacks exploit **cookies** — they work because browsers automatically attach cookies to requests. The attacker doesn't need to know the session ID; the browser sends it automatically.

**Our application doesn't use cookies for authentication.** We use JWT tokens in the `Authorization` header:

```
Authorization: Bearer eyJhbGciOiJIUzI1NiJ9...
```

The `Authorization` header is **NOT automatically attached** by the browser. The client's JavaScript code must explicitly set it. evil.com's JavaScript **cannot** set headers on requests to bank.com (Same-Origin Policy prevents this).

```
Session-based (vulnerable to CSRF):
  Browser auto-sends cookie → evil.com can exploit this

JWT-based (NOT vulnerable to CSRF):
  Client must manually set Authorization header → evil.com cannot do this
```

### When SHOULD you enable CSRF?

- **Form-based login** with session cookies → CSRF ON
- **Server-rendered pages** (Thymeleaf, JSP) → CSRF ON
- **Any app using cookies for authentication** → CSRF ON

### When is it safe to disable CSRF?

- **Stateless JWT authentication** → CSRF OFF (our case)
- **API-only backends** with token-based auth → CSRF OFF

---

## The Interview Answer

When asked "Why did you disable CSRF?":

> "CSRF attacks exploit the fact that browsers automatically attach cookies to requests. In our application, we use stateless JWT authentication where the token is sent in the Authorization header, which JavaScript must explicitly set. Since the browser doesn't automatically attach this header, CSRF attacks are not possible. Disabling CSRF for stateless JWT APIs is a standard security practice."

---

# Part 2: CORS (Cross-Origin Resource Sharing)

## What is CORS?

**CORS** is a browser security mechanism that controls which websites can make requests to your API. It's based on the **Same-Origin Policy** — a fundamental web security concept.

### Same-Origin Policy

Two URLs have the **same origin** if they share the same:
- **Protocol** (http vs https)
- **Host** (example.com vs api.example.com)
- **Port** (80 vs 8080)

```
Same origin:
  http://example.com/page1  ↔  http://example.com/page2     ✓

Different origin (different port):
  http://localhost:3000  →  http://localhost:8080              ✗

Different origin (different host):
  http://frontend.com  →  http://api.backend.com              ✗

Different origin (different protocol):
  http://example.com  →  https://example.com                   ✗
```

By default, browsers **block** JavaScript from making requests to a different origin. This prevents malicious websites from reading data from other sites.

### The Problem

Our setup:
- Frontend: `http://localhost:3000` (React app)
- Backend: `http://localhost:8080` (Spring Boot API)

These are **different origins** (different ports). Without CORS configuration, the browser blocks the frontend from calling the API:

```
React app (localhost:3000):
  fetch('http://localhost:8080/api/users/me')

Browser:
  "STOP! This is a cross-origin request."
  "Let me check if localhost:8080 allows requests from localhost:3000..."
  "No CORS headers found → BLOCKED"

Console error:
  Access to fetch at 'http://localhost:8080/api/users/me' from origin
  'http://localhost:3000' has been blocked by CORS policy
```

---

## How CORS Works

CORS uses **HTTP headers** to tell the browser: "Yes, I allow requests from this origin."

### Simple Requests

For simple requests (GET, POST with standard content types), the browser sends the request directly and checks the response headers:

```
Browser → Server:
  GET /api/users/me
  Origin: http://localhost:3000

Server → Browser:
  HTTP/1.1 200 OK
  Access-Control-Allow-Origin: http://localhost:3000
  Content-Type: application/json
  {"name": "John"}

Browser checks:
  "Does Access-Control-Allow-Origin include my origin?"
  "Yes → Allow the response to reach JavaScript"
```

### Preflight Requests (The OPTIONS Request)

For "non-simple" requests (PUT, DELETE, requests with custom headers like `Authorization`), the browser sends a **preflight** OPTIONS request first:

```
Step 1 — Preflight:
Browser → Server:
  OPTIONS /api/users/me
  Origin: http://localhost:3000
  Access-Control-Request-Method: GET
  Access-Control-Request-Headers: Authorization

Server → Browser:
  HTTP/1.1 200 OK
  Access-Control-Allow-Origin: http://localhost:3000
  Access-Control-Allow-Methods: GET, POST, PUT, DELETE
  Access-Control-Allow-Headers: Authorization, Content-Type
  Access-Control-Max-Age: 3600

Browser checks:
  "Origin allowed? ✓"
  "Method allowed? ✓"
  "Headers allowed? ✓"
  "OK, proceed with the actual request."

Step 2 — Actual Request:
Browser → Server:
  GET /api/users/me
  Origin: http://localhost:3000
  Authorization: Bearer eyJhbG...

Server → Browser:
  HTTP/1.1 200 OK
  Access-Control-Allow-Origin: http://localhost:3000
  {"name": "John"}
```

### Why Preflight?

Preflight exists to protect servers that don't know about CORS. Before CORS, no website could send a DELETE request to a different origin. If CORS just allowed all requests, old servers would be vulnerable. The preflight asks: "Hey server, do you understand CORS? Is this request OK?"

---

## Our CORS Configuration

```java
// SecurityConfig.java
@Bean
public CorsConfigurationSource corsConfigurationSource() {
    CorsConfiguration configuration = new CorsConfiguration();

    // Which origins can make requests
    configuration.setAllowedOrigins(List.of(
        "http://localhost:3000",    // React dev server
        "http://localhost:8080"     // Same-origin (for Swagger, etc.)
    ));

    // Which HTTP methods are allowed
    configuration.setAllowedMethods(List.of(
        "GET", "POST", "PUT", "DELETE", "PATCH", "OPTIONS"
    ));

    // Which request headers are allowed
    configuration.setAllowedHeaders(List.of("*"));  // Allow all headers

    // Which response headers the browser can access
    configuration.setExposedHeaders(List.of("Authorization"));

    // Allow cookies/credentials
    configuration.setAllowCredentials(true);

    // Cache preflight results for 1 hour
    configuration.setMaxAge(3600L);

    // Apply to all URL patterns
    UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
    source.registerCorsConfiguration("/**", configuration);
    return source;
}
```

And it's registered in the security filter chain:

```java
http.cors(cors -> cors.configurationSource(corsConfigurationSource()));
```

### Configuration Explained

| Setting | Value | Purpose |
|---------|-------|---------|
| `allowedOrigins` | `["http://localhost:3000", "http://localhost:8080"]` | Only these origins can call our API |
| `allowedMethods` | `["GET", "POST", "PUT", "DELETE", "PATCH", "OPTIONS"]` | These HTTP methods are permitted |
| `allowedHeaders` | `["*"]` | Client can send any header (including `Authorization`) |
| `exposedHeaders` | `["Authorization"]` | Client JavaScript can read this response header |
| `allowCredentials` | `true` | Allow cookies/auth headers in cross-origin requests |
| `maxAge` | `3600` | Browser caches preflight response for 1 hour |

### Why `OPTIONS` in allowedMethods?

The browser sends OPTIONS requests for preflights. If we don't allow OPTIONS, preflight requests fail, and the actual request is never sent.

We also explicitly permit OPTIONS in the security filter chain:

```java
.requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
```

This ensures Spring Security doesn't try to authenticate preflight requests (which don't carry JWT tokens).

---

## Common CORS Mistakes

### Mistake 1: Using `*` with `allowCredentials`

```java
configuration.setAllowedOrigins(List.of("*"));      // Allow any origin
configuration.setAllowCredentials(true);              // Allow credentials

// This THROWS AN ERROR because:
// If credentials are allowed, the origin must be specific, not "*"
// This prevents a security vulnerability where any website could
// make authenticated requests to your API
```

Fix: List specific origins instead of `*`.

### Mistake 2: Forgetting to expose headers

By default, only "simple" response headers are accessible to JavaScript:
- `Cache-Control`
- `Content-Language`
- `Content-Type`
- `Expires`
- `Last-Modified`
- `Pragma`

If your API returns custom headers (like `Authorization`), you must expose them:

```java
configuration.setExposedHeaders(List.of("Authorization"));
```

### Mistake 3: CORS filter order

CORS must be processed **before** Spring Security's authentication. If authentication fails before CORS headers are added, the browser sees a response without CORS headers and blocks it — even if the error was just "please authenticate."

Spring Security handles this correctly when you use `http.cors(...)`, but be aware if you add CORS filters manually.

---

## CSRF + CORS Together — The Full Picture

```
┌─────────────────────────────────────────────────────────────────┐
│                    Security Threat Matrix                        │
├───────────────┬──────────────────┬──────────────────────────────┤
│               │ CSRF             │ CORS                          │
├───────────────┼──────────────────┼──────────────────────────────┤
│ Attack type   │ Tricking browser │ Reading cross-origin data     │
│               │ into making a    │ from malicious sites          │
│               │ state-changing   │                               │
│               │ request          │                               │
├───────────────┼──────────────────┼──────────────────────────────┤
│ Protection    │ CSRF tokens      │ Allow-Origin headers          │
├───────────────┼──────────────────┼──────────────────────────────┤
│ Who enforces? │ Server validates │ Browser enforces              │
│               │ the token        │ the headers                   │
├───────────────┼──────────────────┼──────────────────────────────┤
│ Our approach  │ Disabled (JWT    │ Configured to allow           │
│               │ is not auto-sent)│ localhost:3000                │
├───────────────┼──────────────────┼──────────────────────────────┤
│ Session-based │ MUST enable      │ Configure based on            │
│ apps          │                  │ frontend origin               │
├───────────────┼──────────────────┼──────────────────────────────┤
│ JWT-based     │ Safe to disable  │ Configure based on            │
│ apps          │                  │ frontend origin               │
└───────────────┴──────────────────┴──────────────────────────────┘
```

---

## Common Interview Questions

**Q: What is CSRF and why is it disabled in your project?**
A: CSRF is an attack where a malicious site tricks the browser into making requests using the user's existing session cookies. We disable CSRF because our app uses JWT tokens in the Authorization header, which the browser doesn't automatically attach. CSRF is only a concern when authentication relies on cookies.

**Q: What is CORS and why is it needed?**
A: CORS (Cross-Origin Resource Sharing) is a browser security feature that blocks JavaScript from making requests to a different origin. We configure CORS to allow our React frontend (localhost:3000) to call our Spring Boot API (localhost:8080), which are different origins due to different ports.

**Q: What is a preflight request?**
A: A preflight is an OPTIONS request that the browser automatically sends before certain cross-origin requests (those with custom headers like Authorization, or non-simple methods like DELETE). The server responds with CORS headers indicating what's allowed. If the server doesn't approve, the browser blocks the actual request.

**Q: Can CORS be bypassed?**
A: CORS is enforced **only by browsers**. Server-to-server requests (e.g., from Postman, cURL, or backend services) are not affected by CORS at all. This is why CORS is a defense for browser-based attacks, not a general API security mechanism.

**Q: What's the difference between `allowedOrigins` and `allowedHeaders`?**
A: `allowedOrigins` specifies which websites (by URL) can make cross-origin requests to your API. `allowedHeaders` specifies which HTTP headers the client is allowed to include in those requests (e.g., Authorization, Content-Type).

---

## Files in This Project Related to This Chapter

| File | Purpose |
|------|---------|
| `config/SecurityConfig.java` | CSRF disabled, CORS configured, OPTIONS permitted |

---

*Previous: [08 — Password Security](./08-Password-Security.md) | Next: [10 — Exception Handling and Security](./10-Exception-Handling-and-Security.md)*
