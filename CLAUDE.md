# Fess Crawler Playwright

Playwright-based web crawler extension for [Fess](https://fess.codelibs.org/) that handles JavaScript-rendered pages using Chromium, Firefox, or WebKit browsers.

## Project Structure

```
fess-crawler-playwright/
├── pom.xml                                    # Maven project configuration
├── .github/workflows/maven.yml                # CI/CD pipeline
│
├── src/main/java/org/codelibs/fess/crawler/client/http/
│   ├── PlaywrightClient.java                  # Main crawler implementation (~1000 lines)
│   └── PlaywrightClientCreator.java           # Client factory for URL pattern registration
│
├── src/main/resources/crawler/
│   └── client++.xml                           # LasDi/Spring configuration
│
├── src/test/java/org/codelibs/fess/crawler/
│   ├── client/http/
│   │   ├── PlaywrightClientTest.java          # Basic GET, downloads, file types
│   │   ├── PlaywrightAuthTest.java            # Basic, Digest, Form authentication
│   │   ├── PlaywrightClientProxyTest.java     # Proxy with/without auth, bypass
│   │   ├── PlaywrightClientSslIgnoreTest.java # SSL certificate handling
│   │   ├── PlaywrightClientConfigTest.java    # Browser types, load states
│   │   ├── PlaywrightClientEdgeCaseTest.java  # URL parsing, timeouts, errors
│   │   ├── PlaywrightClientConcurrencyTest.java # Concurrent access tests
│   │   ├── PlaywrightClientDataTest.java      # Data handling tests
│   │   ├── PlaywrightClientExceptionTest.java # Exception handling tests
│   │   ├── PlaywrightClientHc5MigrationTest.java # HC5 migration tests
│   │   ├── PlaywrightClientInternalMethodTest.java # Internal method tests
│   │   ├── PlaywrightClientPropertyTest.java  # Property configuration tests
│   │   └── PlaywrightClientCreatorTest.java   # Factory registration tests
│   └── util/
│       ├── CrawlerWebServer.java              # Jetty HTTP/HTTPS test server
│       ├── CrawlerAuthenticationServer.java   # Mock auth server
│       ├── CrawlerWebProxy.java               # Mock proxy server
│       └── CrawlerWebProxyTest.java           # Proxy utility tests
│
└── src/test/resources/
    ├── docroot/                               # Test web content (HTML, PDF, images, etc.)
    └── sslKeystore/
        └── selfsigned_keystore.jks            # Self-signed cert for HTTPS tests
```

## Setup

```bash
# 1. Install parent POM (required dependency)
git clone https://github.com/codelibs/fess-parent.git
cd fess-parent && mvn install -Dgpg.skip=true && cd ..

# 2. Install Playwright browsers
npx playwright install --with-deps

# 3. Build
mvn clean package
```

## Development Commands

```bash
mvn formatter:format                           # Format code (REQUIRED before commit)
mvn license:format                             # Update license headers (REQUIRED before commit)
mvn test                                       # Run all tests
mvn -Dtest=PlaywrightClientTest test           # Run specific test class
mvn -Dtest=PlaywrightClientTest#test_doGet test  # Run specific test method
mvn clean package -DskipTests                  # Build without tests
```

## Key Classes

### PlaywrightClient.java
Main crawler implementation extending `AbstractCrawlerClient`:
- Browser management with configurable browser type (chromium/firefox/webkit)
- Request execution via `execute(RequestData)` returning `ResponseData`
- Authentication integration with Fess's `HcHttpClient`
- File downloads with progressive backoff polling
- Thread-safe resource cleanup

### PlaywrightClientCreator.java
Factory for registering PlaywrightClient with URL patterns.

## Configuration Properties

| Property | Default | Description |
|----------|---------|-------------|
| `browserName` | `chromium` | Browser: `chromium`, `firefox`, `webkit` |
| `sharedClient` | `false` | Share Playwright worker across clients |
| `renderedState` | `NETWORKIDLE` | When to extract: `LOAD`, `DOMCONTENTLOADED`, `NETWORKIDLE` |
| `downloadTimeout` | `15` | Download timeout in seconds |
| `closeTimeout` | `15` | Cleanup timeout in seconds |
| `contentWaitDuration` | `0` | Extra wait before extraction (ms) |
| `ignoreHttpsErrors` | `false` | Skip SSL certificate validation |
| `proxyBypass` | - | Comma-separated bypass patterns |
| `blockedResourceTypes` | - | Resource types not to fetch, e.g. `image,media,font` |
| `http.proxyHost` | - | Proxy hostname |
| `http.proxyPort` | - | Proxy port |
| `userAgent` | browser default | User agent to send |
| `requestHeaders` | - | Extra request headers (`RequestHeader[]`) |
| `navigationTimeout` | Playwright default (30s) | How long a navigation may take (ms) |
| `renderedStateTimeout` | Playwright default (30s) | How long to wait for `renderedState` (ms); running out is not a failure |
| `maxContentLength` | - | Maximum content length in bytes; the per-MIME-type limits of `ContentLengthHelper` apply too (see `getContentLengthLimit`) |
| `skipContentOverMaxLength` | `false` | Return a resource over the limit without its content instead of failing it |

## Testing

### Test Utilities
- **CrawlerWebServer**: Jetty-based HTTP/HTTPS server with IPv4/IPv6 dual-stack support
- **CrawlerAuthenticationServer**: Supports Basic, Digest, and Form authentication
- **CrawlerWebProxy**: Mock proxy with authentication tracking

### Test Resources
Test content in `src/test/resources/docroot/`: HTML (index, menu, form, home, content, info), PDF, DOCX, EPUB, RTF, images (GIF/JPG/PNG), ZIP, TXT, JSON, shell scripts, JS directory

## Code Standards

- **ALWAYS** run `mvn formatter:format && mvn license:format` before committing
- All source files require Apache 2.0 license headers
- Add tests for new features using existing test utilities
- Java Module Name: `org.codelibs.fess.crawler.playwright`

## Architecture Notes

### Parallel Test Execution
Tests run with JUnit 5 parallel execution: 4 threads, concurrent at class level, same-thread within each class. Configured in `pom.xml` via `maven-surefire-plugin`.

### Thread Safety
- Page access synchronized on the worker (`synchronized(currentWorker) { ... }`)
- A page that a failed request leaves behind (crash, reload or redirect loop) is replaced with a new one
- A page that keeps loading itself is stopped after 20 navigations to the same URL in one request
- Shared worker uses `volatile` and lock for initialization

### Resource Management
- Multi-stage close: Page → Context → Browser → Playwright
- Background cleanup threads prevent blocking

### Download Handling
Progressive backoff polling for non-HTML content: 100ms → 200ms → 400ms → 500ms max, until `downloadTimeout` expires.

### Authentication Flow
1. Check for `HcHttpClient` with authentication
2. Make request to establish session
3. Transfer cookies to Playwright context

## Troubleshooting

- **Browser Not Found**: Run `npx playwright install --with-deps`
- **SSL Errors**: Self-signed cert at `src/test/resources/sslKeystore/selfsigned_keystore.jks`
- **Timeout Issues**: Increase `downloadTimeout` or `closeTimeout`
