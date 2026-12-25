# Fess Crawler with Playwright

[![Java CI with Maven](https://github.com/codelibs/fess-crawler-playwright/actions/workflows/maven.yml/badge.svg)](https://github.com/codelibs/fess-crawler-playwright/actions/workflows/maven.yml)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](https://opensource.org/licenses/Apache-2.0)
[![Maven Repository](https://img.shields.io/badge/Maven-maven.codelibs.org-blue)](https://maven.codelibs.org/release/org/codelibs/fess/fess-crawler-playwright/)

A Playwright-based web crawler component for [Fess](https://fess.codelibs.org/) that enables JavaScript-rendered web page crawling capabilities. This extension integrates Microsoft Playwright with the Fess crawler framework to handle modern web applications that require JavaScript execution for content rendering.

## Key Features

- **Multi-browser Support**: Compatible with Chromium, Firefox, and WebKit browsers
- **JavaScript Rendering**: Pages are rendered in a browser before indexing, so content built by JavaScript in SPAs and other sites can be crawled
- **Authentication Integration**: Works with Fess's web authentication settings
- **Proxy Configuration**: Built-in proxy support with bypass patterns
- **SSL Flexibility**: Option to ignore SSL certificate validation for testing
- **File Downloads**: Handles various content types including PDF, images, documents
- **Resource Management**: Optional browser sharing between clients, and cleanup with a timeout
- **robots.txt**: `Disallow`, `Allow`, `Sitemap`, `Crawl-delay`, `Request-rate` and `Visit-time` are honoured, the same as the HTTP clients: the rules are resolved by fess-crawler's `RobotsTxtHelper`, so a crawl behaves the same whichever client it is routed to. The browser follows a redirect by itself, so the URL it was led to is checked as well, and its page is not indexed if it is disallowed. A URL outside the `Visit-time` (UTC) is skipped without being fetched and without being recorded as a failure
- **Configurable Rendering States**: Control when to extract content (load, DOMContentLoaded, networkidle)

## Technology Stack

- **Java**: 21+
- **Maven**: 3.x
- **Microsoft Playwright**: Browser automation
- **Fess Crawler**: Core crawler framework
- **Apache Commons Pool**: Connection pooling
- **OpenSearch**: Search engine integration (provided scope)
- **JUnit + UTFlute**: Testing framework

## Installation

From 15.9 this is a Fess plugin rather than part of the distribution.

```
$ bin/fess-setup install plugin fess-crawler-playwright
$ bin/fess-setup install nodejs
```

Or download the jar from [maven.codelibs.org](https://maven.codelibs.org/org/codelibs/fess/fess-crawler-playwright/)
and put it in `app/WEB-INF/plugin`. Restart Fess afterwards: the components this plugin
contributes are read when the DI container is built.

The second command is needed because the plugin carries the Playwright API and its JS driver but
not the Node.js binary that runs the driver. `bin/fess.in.sh` finds an installed Node.js and sets
`PLAYWRIGHT_NODEJS_PATH`; point that variable at your own if you would rather not install one
here. Browsers are separate again, and Playwright downloads them on first use.

Then name the client in a crawling configuration's parameters, for example
`client.crawlerClients=playwright:http://.*`.

## Building from Source

### Prerequisites

- Java 21 or higher
- Maven 3.x
- Node.js and npm (for Playwright browser installation)
- Fess parent POM dependency

### 1. Install Fess Parent POM

First, install the required parent POM dependency:

```bash
git clone https://github.com/codelibs/fess-parent.git
cd fess-parent
mvn install -Dgpg.skip=true
```

### 2. Install Playwright Browsers

Install the required browser binaries:

```bash
npx playwright install --with-deps
```

### 3. Build the Project

Clone and build the project:

```bash
git clone https://github.com/codelibs/fess-crawler-playwright.git
cd fess-crawler-playwright
mvn clean package
```

## Quick Start

### Basic Usage

```java
import java.util.Optional;

import org.codelibs.fess.crawler.client.http.PlaywrightClient;
import org.codelibs.fess.crawler.client.http.PlaywrightClientCreator;
import org.codelibs.fess.crawler.helper.MimeTypeHelper;
import org.codelibs.fess.crawler.helper.impl.MimeTypeHelperImpl;

// Outside the crawler's DI container there is no MimeTypeHelper to look up, so supply one
MimeTypeHelper mimeTypeHelper = new MimeTypeHelperImpl();

// Create and configure the client
PlaywrightClient client = new PlaywrightClient() {
    @Override
    protected Optional<MimeTypeHelper> getMimeTypeHelper() {
        return Optional.of(mimeTypeHelper);
    }
};
client.setBrowserName("chromium"); // or "firefox", "webkit"
client.init();

// Use with Fess crawler
RequestData requestData = RequestDataBuilder.newRequestData()
    .get()
    .url("https://example.com")
    .build();

ResponseData responseData = client.execute(requestData);
```

### Maven Dependency

Releases are published to the CodeLibs Maven repository rather than Maven Central. Add to your `pom.xml`:

```xml
<repositories>
    <repository>
        <id>codelibs.org</id>
        <name>CodeLibs Repository</name>
        <url>https://maven.codelibs.org/release/</url>
    </repository>
</repositories>
```

```xml
<dependency>
    <groupId>org.codelibs.fess</groupId>
    <artifactId>fess-crawler-playwright</artifactId>
    <version>15.10.0</version>
</dependency>
```

The artifact does not bring the Node.js binary that runs the Playwright driver. Outside Fess, point the
`PLAYWRIGHT_NODEJS_PATH` environment variable at a Node.js binary, or add
`com.microsoft.playwright:driver-bundle:1.65.2` as well.

## Configuration

### Browser Configuration

```java
PlaywrightClient client = new PlaywrightClient();

// Set browser type
client.setBrowserName("chromium"); // chromium, firefox, webkit

// Configure launch options
LaunchOptions launchOptions = new LaunchOptions()
    .setHeadless(true)
    .setTimeout(30000);
client.setLaunchOptions(launchOptions);

// Set rendering state
client.setRenderedState(LoadState.NETWORKIDLE);

// Configure timeouts
client.setDownloadTimeout(15); // 15 seconds
client.setCloseTimeout(15);    // 15 seconds
```

### Character Encoding

Chromium is launched with `--blink-settings=defaultTextEncodingName=UTF-8`, so a page that declares no
charset and that the browser cannot detect one for is read as UTF-8. Legacy encodings the browser
detects, such as Shift_JIS or EUC-JP, are not affected, but a very short UTF-8 page may still be
detected as another encoding. A `--blink-settings` argument in the launch options gets this setting
added to it; to choose another fallback, name `defaultTextEncodingName` there. Firefox and WebKit are
launched as configured.

Where the browser returns its own decoding of a text resource instead of the bytes it received, the
client recovers those bytes without requesting the resource again. WebKit cannot decode a non-UTF-8
text resource without a declared charset losslessly, so such a resource stays damaged there.

### Authentication Setup

```java
// The client automatically integrates with Fess's Hc5HttpClient for authentication
// Configure authentication in your Fess crawler configuration
NewContextOptions contextOptions = new NewContextOptions()
    .setUserAgent("CustomUserAgent/1.0")
    .setExtraHTTPHeaders(Map.of("Authorization", "Bearer token"));

client.setNewContextOptions(contextOptions);
```

Headers set with `setExtraHTTPHeaders` are sent to every server that the browser requests anything from.
Use `requestHeaders` for a header that only the crawled site may receive.

The user name and password of a BASIC, DIGEST or NTLM web authentication are given only to the servers that its hostname and port name:

| Hostname | Port | Servers that get the credentials |
|---|---|---|
| set | set | That host and port, over `http` and `https` |
| set | blank | That host, on the default ports and on the port of each URL that is crawled. A redirect that the browser follows by itself to another port is not covered until a URL of that port is crawled |
| blank | any | Every server that asks for them, including one that a page only loads a script or a frame from. Set the hostname to avoid this |

The realm is not considered.

### Proxy Configuration

```java
// Proxy settings are init parameters: set them before client.init().
// The call replaces the whole map, so pass all init parameters in one map.
client.setInitParameterMap(Map.of(
    "proxyHost", "proxy.example.com",
    "proxyPort", "8080",
    "proxyBypass", "*.local,127.0.0.1"));
```

### SSL Configuration

```java
// Ignore SSL certificate errors for testing (set before client.init()).
// This is an init parameter too: put it in the same map as any proxy settings.
client.setInitParameterMap(Map.of("ignoreHttpsErrors", "true"));
```

## Common Use Cases

### Crawling Single Page Applications (SPAs)

```java
// client: created as in Basic Usage, before init()
client.setRenderedState(LoadState.NETWORKIDLE); // Wait for network to be idle
client.init();

RequestData requestData = RequestDataBuilder.newRequestData()
    .get()
    .url("https://spa-example.com")
    .build();

ResponseData responseData = client.execute(requestData);
String content = new String(responseData.getResponseBody().readAllBytes(), responseData.getCharSet());
```

### What a Dynamic Page Gives the Crawler

The crawler indexes the DOM after `renderedState` has been reached (`page.content()`), and follows the
links in that DOM. This is how common dynamic-page patterns come out:

| Pattern | Result |
|---------|--------|
| Content or links built by JavaScript | Indexed and followed |
| A page that navigates itself (`location.replace`, `<meta http-equiv="refresh">`) | The page it ends up on is indexed, under its own URL; the URL filter applies to it as to a server redirect |
| Content added by a timer after the network went idle | Not in the index; add `contentWaitDuration` (milliseconds) |
| Links such as `<a href="#/about">` that only change the fragment | Not indexed as separate documents |
| Links added by script with a relative `href` | Resolved against the URL that was crawled, not against a URL the page set with `history.pushState` |
| `<meta name="robots" content="noindex">` added by script | Honoured |
| `alert()`, `confirm()` and `prompt()` on load | Dismissed; the crawl does not wait on them |
| Cookies and `localStorage` | Available to the page's script |
| Content inside an open shadow root | Not in the index (it is not part of the serialized DOM) |
| Content of an `<iframe>` | Not in the index of the outer page; the `src` is followed as a page of its own |
| Items loaded when the page is scrolled (infinite scroll) | Only what is there before scrolling |
| Navigation that exists only in an `onclick` handler | Not followed; the target needs a link with an `href` or another route to it |
| A URL with a user name and password (`http://user:password@host/`) | Refused before a browser request, as the default HTTP client (HC5) does; a page that redirects to such a URL is recorded as a failure instead of being indexed (the browser has already followed the redirect when its target is checked). Register the credentials as a web authentication of the crawl configuration |

### Handling File Downloads

```java
// client: created as in Basic Usage, before init()
client.setDownloadTimeout(30); // 30 seconds for large files
client.init();

// The client automatically handles downloads for PDF, images, documents, etc.
RequestData requestData = RequestDataBuilder.newRequestData()
    .get()
    .url("https://example.com/document.pdf")
    .build();

ResponseData responseData = client.execute(requestData);
// File content is available in responseData.getResponseBody()
```

## Development

### Project Structure

```
src/
├── main/java/org/codelibs/fess/crawler/client/http/
│   ├── PlaywrightClient.java        # Main crawler client implementation
│   └── PlaywrightClientCreator.java # Factory for creating client instances
├── main/resources/crawler/
│   └── client++.xml                 # LastaDi component definitions
└── test/
    ├── java/org/codelibs/fess/crawler/client/http/
    │   ├── PlaywrightClientTest.java         # Basic functionality tests
    │   ├── PlaywrightAuthTest.java           # Authentication tests
    │   ├── PlaywrightClientProxyTest.java    # Proxy configuration tests
    │   └── PlaywrightClientSslIgnoreTest.java # SSL tests
    └── resources/
        ├── docroot/                  # Test web content
        └── sslKeystore/             # SSL certificates for testing
```

### Building and Testing

```bash
# Full build with tests
mvn clean package

# Run specific test
mvn -Dtest=PlaywrightClientTest test

# Skip tests
mvn clean package -DskipTests

# Format code
mvn net.revelc.code.formatter:formatter-maven-plugin:format
```

### Running Tests

The test suite covers:

- **Basic functionality**: HTML, PDF, image crawling
- **Authentication**: Integration with Fess auth system
- **Proxy configuration**: Proxy server and bypass patterns
- **SSL handling**: Certificate validation and ignoring
- **File downloads**: Various content types
- **Error handling**: Network failures and timeouts

Tests use a local Jetty server (`CrawlerWebServer`) with test content in `src/test/resources/docroot/`.

### Configuration Options Reference

| Property | Default | Description |
|----------|---------|-------------|
| `browserName` | `chromium` | Browser type: chromium, firefox, webkit |
| `sharedClient` | `false` | Enable shared Playwright worker. The first client to initialize creates it, and every client that joins later browses with **that** client's settings: `userAgent`, `requestHeaders`, proxy, TLS, authentication, `navigationTimeout`, `blockedResourceTypes` and the browser itself all come from it, and a joining client's own values are logged as not applied. Leave it off unless every crawl using it wants one shared browser configuration |
| `downloadTimeout` | `15` | Download timeout in seconds |
| `closeTimeout` | `15` | Resource cleanup timeout in seconds, for the whole teardown |
| `renderedState` | `NETWORKIDLE` | When to extract content: LOAD, DOMCONTENTLOADED, NETWORKIDLE |
| `contentWaitDuration` | `0` | Additional wait time before content extraction, in milliseconds |
| `ignoreHttpsErrors` | `false` | Skip SSL certificate validation |
| `proxyBypass` | - | Comma-separated hosts to bypass the proxy for |
| `blockedResourceTypes` | - | Comma-separated Playwright resource types the browser should not fetch, e.g. `image,media,font`. See below |
| `navigationTimeout` | `30000` (Playwright default) | How long a navigation may take, in milliseconds |
| `renderedStateTimeout` | `30000` (Playwright default) | How long to wait for `renderedState`, in milliseconds. Running out is not a failure: the content that did load is used |

#### `blockedResourceTypes`

The accepted values are the Playwright resource types, i.e. the union of what the three engines report:

`stylesheet`, `image`, `media`, `font`, `script`, `texttrack`, `xhr`, `fetch`, `eventsource`,
`websocket`, `manifest`, `other`, `ping`, `cspreport`, `beacon`

- `image`, `media`, `font`, `ping`, `beacon` and `cspreport` are the safe set. The last three are
  beacon-style tracker traffic that nothing on the page reads back.
- `script` and `xhr` are accepted but defeat the point of using a browser, unless the crawl is
  restricted to server-rendered pages.
- `document` is **ignored with a warning**: it is the crawled page itself, so blocking it would fail
  every URL with an access error that says nothing about this setting.
- A value that is not in the list above is kept but warned about; it matches no request, so it blocks
  nothing. A plural typo such as `images` is silently useless without that warning.
- The list is a union, so a known value may still never be reported by the browser in use:
  `texttrack` is Chromium-only, and WebKit reports neither `media` nor `manifest`.

Blocking applies to pages the crawled document opens with `window.open()` as well.

These crawler settings are shared with the other Fess crawler clients and are applied to the browser
as well:

| Property | Default | Description |
|----------|---------|-------------|
| `userAgent` | browser default | User agent to send. Without it the browser announces itself as HeadlessChrome |
| `requestHeaders` | - | Extra request headers, sent to the crawled site (see [Request Headers](#request-headers)). Repeated names are joined into one comma-separated value |
| `maxContentLength` | - | Maximum content length in bytes. The limits that the crawler sets for each MIME type apply as well (in Fess, `crawler.document.max.content.length` and `crawler.document.max.content.length.mimetypes`), and the smaller limit decides. A page is checked against the length the response declares before its content is read, and again once its type is known (for an HTML page, by the length of the rendered page); a download is checked after it has been saved, by the type of its content. robots.txt is checked against the limit of `text/plain` |
| `skipContentOverMaxLength` | `false` | Return a resource over the limit without its content, marked as such, instead of failing it. Fess turns it on for crawls when `crawler.ignore.max.content.length.exception` is `true` |
| `robotsTxtEnabled` | `true` | Whether the site's `robots.txt` is honoured. Fetched once per host through the browser context, so it goes out over the same proxy, credentials, TLS settings and user agent as the crawl. The rules are evaluated per URL before the page is fetched (a disallowed URL throws `RobotsTxtDisallowedException`, one outside the `Visit-time` throws `RobotsTxtVisitTimeException`), and `Sitemap` lines are handed to the crawler. The waits for `Crawl-delay` and `Request-rate` are made by the crawler's interval controller, not by this client. A site without a robots.txt (404) is crawled; a robots.txt that cannot be read (for example a 503) defers the URL for a later retry unless `robotsTxtAllowOnUnavailable` is set |

#### Request Headers

With Chromium (the default), a request has the headers of `requestHeaders` only when it is for the site
being crawled: the scheme, host and port of the crawled URL, and for an `http` URL on port 80 also
`https` on port 443 of the same host. This is decided for each request, including each step of a
redirect.

- Images, scripts, frames and `fetch`/XHR calls for another host, port or scheme do not get the headers,
  and neither does a redirect to one. That includes a subdomain: when `example.com` redirects to
  `www.example.com`, specify the `www` URL to be crawled.
- robots.txt is resolved once per origin. For a redirect target on another origin it is therefore fetched
  without the headers, and a 401 or 403 answer there allows every URL of that origin for the rest of the
  crawl.
- A configured `Cookie` header is sent with a request only while the browser has no cookie of its own to
  send with it, so the cookies that the site sets take its place. robots.txt is always fetched with the
  configured one.
- Every URL that the crawler fetches gets them, whatever its host, and so does its robots.txt.
- A window that the page opens and WebSocket connections do not get them.
- Service workers are bypassed while headers are configured.

Firefox and WebKit do not allow headers to be chosen for each request in this way, so **they send the
headers with every request**, including those to other servers than the crawled site. A warning is
logged.

`connectionTimeout` and `soTimeout` are deliberately **not** applied to the browser. Both bound a single
socket operation, whereas a Playwright timeout bounds a whole browser operation - the values commonly
recommended for them would become a hard deadline for loading an entire page. Use the two properties
above (`navigationTimeout`, `renderedStateTimeout`) instead.

## Troubleshooting

### Common Issues

**Browser installation fails**
```bash
# Ensure Node.js is installed and run:
npx playwright install --with-deps
```

**Tests fail with "Browser not found"**
- Verify Playwright browsers are installed
- Check if running in headless environment (CI/CD)

**SSL certificate errors**
```java
// For testing only - ignore SSL errors (set before client.init(); replaces other init parameters)
client.setInitParameterMap(Map.of("ignoreHttpsErrors", "true"));
```

**Memory issues with large sites**
```java
// Reduce resource usage
LaunchOptions options = new LaunchOptions()
    .setArgs(Arrays.asList("--no-sandbox", "--disable-dev-shm-usage"));
client.setLaunchOptions(options);
```

**Proxy authentication**
```java
// Configure proxy with authentication
NewContextOptions contextOptions = new NewContextOptions()
    .setProxy(new Proxy("proxy.example.com:8080")
        .setUsername("user")
        .setPassword("pass"));
client.setNewContextOptions(contextOptions);
```

## Contributing

1. Fork the repository
2. Create a feature branch: `git checkout -b feature/my-feature`
3. Make changes and add tests
4. Format code: `mvn formatter:format`
5. Run tests: `mvn test`
6. Commit changes: `git commit -am 'Add new feature'`
7. Push branch: `git push origin feature/my-feature`
8. Submit a Pull Request

### Code Standards

- Follow existing code formatting (enforced by formatter-maven-plugin)
- Add tests for new features
- Update documentation for public APIs
- Ensure all tests pass before submitting PR

## License

Licensed under the Apache License, Version 2.0. See [LICENSE](LICENSE) for details.

