/*
 * Copyright 2012-2025 CodeLibs Project and the Others.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND,
 * either express or implied. See the License for the specific language
 * governing permissions and limitations under the License.
 */
package org.codelibs.fess.crawler.client.http;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

import org.codelibs.fess.crawler.CrawlerContext;
import org.codelibs.fess.crawler.builder.RequestDataBuilder;
import org.codelibs.fess.crawler.client.http.config.CredentialsConfig;
import org.codelibs.fess.crawler.client.http.config.WebAuthenticationConfig;
import org.codelibs.fess.crawler.client.http.config.WebAuthenticationConfig.AuthSchemeType;
import org.codelibs.fess.crawler.entity.ResponseData;
import org.codelibs.fess.crawler.exception.CrawlingAccessException;
import org.codelibs.fess.crawler.filter.impl.UrlFilterImpl;
import org.codelibs.fess.crawler.helper.ContentLengthHelper;
import org.codelibs.fess.crawler.helper.MimeTypeHelper;
import org.codelibs.fess.crawler.helper.RobotsTxtHelper;
import org.codelibs.fess.crawler.helper.impl.MimeTypeHelperImpl;
import org.codelibs.fess.crawler.util.CrawlingParameterUtil;
import org.dbflute.utflute.core.PlainTestCase;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.parallel.Isolated;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.PlaywrightException;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

/**
 * Tests which requests of {@link PlaywrightClient} carry the configured request headers.
 *
 * <p>Every server listens on a free port of the loopback address. "localhost" is the crawled site and "127.0.0.1"
 * another one: both reach a server here, but are different hosts to the browser.</p>
 *
 * <p>Isolated, because the shared worker is one per JVM (see PlaywrightClientHttpCredentialsTest).</p>
 */
@Isolated
public class PlaywrightClientRequestHeadersTest extends PlainTestCase {

    private final List<Site> sites = new ArrayList<>();

    private final List<PlaywrightClient> clients = new ArrayList<>();

    @Override
    protected void tearDown(final TestInfo testInfo) throws Exception {
        clients.forEach(PlaywrightClient::close);
        sites.forEach(site -> site.server.stop(0));
        super.tearDown(testInfo);
    }

    /** What a page loads from its own site has the headers, and what it loads from another one does not. */
    @Test
    public void test_headersAreNotSentToAnotherHost() throws IOException {
        final Site other = startSite();
        final Site site = startSite();
        final String elsewhere = other.url("127.0.0.1", "");
        site.page("/",
                "<html><body>Welcome<img src=\"/own.png\"><img src=\"" + elsewhere + "/image.png\"><script src=\"" + elsewhere
                        + "/script.js\"></script><iframe src=\"" + elsewhere + "/frame.html\"></iframe><iframe src=\"/own.html\"></iframe>"
                        + "<script>fetch('/own-fetch'); fetch('" + elsewhere + "/fetch', {mode: 'no-cors'});"
                        + " new Worker('/worker.js'); window.open('" + elsewhere + "/popup');</script></body></html>");
        site.script("/worker.js", "fetch('/worker-fetch'); fetch('" + elsewhere + "/worker-fetch', {mode: 'no-cors'});");
        final PlaywrightClient client = createClient(headers("X-Test", "value", "Authorization", "Bearer token"));

        assertEquals(200, fetch(client, site.url("localhost", "/")).getHttpStatusCode());

        site.assertHeader("X-Test", "value", "/", "/own.png", "/own.html", "/own-fetch", "/worker.js", "/worker-fetch");
        site.assertHeader("Authorization", "Bearer token", "/", "/own.png", "/own.html", "/own-fetch");
        other.assertRequested("/image.png", "/script.js", "/frame.html", "/fetch", "/worker-fetch");
        other.assertNoHeader("X-Test", "Authorization");
    }

    /** A redirect to another host, which the browser follows by itself, does not take the headers along. */
    @Test
    public void test_headersAreNotSentAlongRedirectToAnotherHost() throws IOException {
        final Site other = startSite();
        final Site site = startSite();
        final String elsewhere = other.url("127.0.0.1", "");
        site.redirect("/image", elsewhere + "/image.png");
        site.redirect("/data", elsewhere + "/data");
        site.redirect("/", "/start");
        site.page("/start", "<html><body><img src=\"/image\"><script>fetch('/data').catch(() => {});</script></body></html>");
        site.redirect("/away", elsewhere + "/landing");
        final PlaywrightClient client = createClient(headers("X-Test", "value", "Authorization", "Bearer token"));

        assertEquals(200, fetch(client, site.url("localhost", "/")).getHttpStatusCode());
        assertEquals(200, fetch(client, site.url("localhost", "/away")).getHttpStatusCode());

        site.assertHeader("X-Test", "value", "/", "/start", "/image", "/data", "/away");
        other.assertRequested("/image.png", "/data", "/landing");
        other.assertNoHeader("X-Test", "Authorization");
    }

    /** Every URL that is crawled gets the headers, whatever its host, and only while it is crawled. */
    @Test
    public void test_headersFollowTheCrawledUrl() throws IOException {
        final Site first = startSite();
        final Site second = startSite();
        first.page("/", "<html><body>first</body></html>");
        second.page("/", "<html><body><img src=\"" + first.url("localhost", "/from-second.png") + "\"></body></html>");
        final PlaywrightClient client = createClient(headers("X-Test", "value"));

        fetch(client, first.url("localhost", "/"));
        fetch(client, second.url("127.0.0.1", "/"));

        first.assertHeader("X-Test", "value", "/");
        second.assertHeader("X-Test", "value", "/");
        first.assertRequested("/from-second.png");
        assertNull(first.request("/from-second.png").getFirst("X-Test"));
    }

    /** Headers that only the browser may set can be configured, and the cookies of the site are still sent. */
    @Test
    public void test_restrictedHeadersAndCookies() throws IOException {
        final Site other = startSite();
        final Site site = startSite();
        site.cookie("/login", "session=abc; Path=/", "/");
        site.page("/", "<html><body><img src=\"" + other.url("127.0.0.1", "/image.png") + "\"></body></html>");
        final PlaywrightClient client =
                createClient(headers("Referer", "http://referrer.example/", "User-Agent", "header-agent", "Accept-Language", "ja"));

        fetch(client, site.url("localhost", "/login"));

        site.assertHeader("Referer", "http://referrer.example/", "/login");
        site.assertHeader("User-Agent", "header-agent", "/login", "/");
        site.assertHeader("Accept-Language", "ja", "/login", "/");
        site.assertHeader("Cookie", "session=abc", "/");
        assertFalse("header-agent".equals(other.request("/image.png").getFirst("User-Agent")));
    }

    /** A configured Cookie header reaches the crawled site only. */
    @Test
    public void test_cookieHeader() throws IOException {
        final Site other = startSite();
        final Site site = startSite();
        site.redirect("/", other.url("127.0.0.1", "/landing"));
        final PlaywrightClient client = createClient(headers("Cookie", "token=secret"));

        fetch(client, site.url("localhost", "/"));

        site.assertHeader("Cookie", "token=secret", "/");
        other.assertRequested("/landing");
        other.assertNoHeader("Cookie");
    }

    /** A download is fetched with the headers. */
    @Test
    public void test_download() throws IOException {
        final Site site = startSite();
        site.handle("/file", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/octet-stream");
            exchange.getResponseHeaders().add("Content-Disposition", "attachment; filename=\"file.bin\"");
            send(exchange, 200, "content");
        });
        final PlaywrightClient client = createClient(headers("X-Test", "value"));

        assertEquals(200, fetch(client, site.url("localhost", "/file")).getHttpStatusCode());

        site.assertHeader("X-Test", "value", "/file");
    }

    /** What a page loads while the client waits for its content is fetched during that wait. */
    @Test
    public void test_requestDuringContentWait() throws IOException {
        final Site site = startSite();
        site.page("/", "<html><body><script>setTimeout(() => fetch('/late').then(r => r.text())"
                + ".then(t => document.body.append(t)), 1000);</script></body></html>");
        site.page("/late", "arrived");
        final Map<String, Object> params = headers("X-Test", "value");
        params.put("contentWaitDuration", 3000L);
        final PlaywrightClient client = createClient(params);

        final ResponseData responseData = fetch(client, site.url("localhost", "/"));

        assertTrue(new String(responseData.getResponseBody().readAllBytes(), StandardCharsets.UTF_8).contains("arrived"));
        site.assertHeader("X-Test", "value", "/late");
    }

    /** A service worker does not take over the requests of a page, which would go out without the headers. */
    @Test
    public void test_serviceWorker() throws IOException {
        final Site site = startSite();
        site.page("/register", "<html><body><script>navigator.serviceWorker.register('/sw.js');"
                + " navigator.serviceWorker.ready.then(() => document.title = 'ready');</script></body></html>");
        site.script("/sw.js", "self.addEventListener('install', e => self.skipWaiting());"
                + " self.addEventListener('fetch', e => e.respondWith(fetch(e.request.url)));");
        site.page("/", "<html><body><img src=\"/image.png\"></body></html>");
        final Map<String, Object> params = headers("X-Test", "value");
        params.put("contentWaitDuration", 1000L);
        final PlaywrightClient client = createClient(params);

        fetch(client, site.url("localhost", "/register"));
        fetch(client, site.url("localhost", "/"));

        site.assertHeader("X-Test", "value", "/", "/image.png");
    }

    /** The headers go with the answer to an authentication challenge and with resource blocking. */
    @Test
    public void test_withAuthenticationAndResourceBlocking() throws IOException {
        final Site other = startSite();
        final Site site = startSite();
        final String expected = "Basic " + Base64.getEncoder().encodeToString("user:password".getBytes(StandardCharsets.UTF_8));
        site.handle("/", exchange -> {
            if (!expected.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                exchange.getResponseHeaders().add("WWW-Authenticate", "Basic realm=\"test\"");
                send(exchange, 401, "denied");
                return;
            }
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            send(exchange, 200, "<html><body><img src=\"/blocked.png\"><script src=\"" + other.url("127.0.0.1", "/script.js")
                    + "\"></script></body></html>");
        });
        final Map<String, Object> params = headers("X-Test", "value");
        params.put("blockedResourceTypes", "image");
        params.put(HcHttpClient.AUTHENTICATIONS_PROPERTY,
                new WebAuthenticationConfig[] { createAuthentication("localhost", site.port(), "user", "password") });
        final PlaywrightClient client = createClient(params);

        assertEquals(200, fetch(client, site.url("localhost", "/")).getHttpStatusCode());

        site.assertHeader("X-Test", "value", "/");
        assertNull(site.request("/blocked.png"));
        other.assertRequested("/script.js");
        other.assertNoHeader("X-Test", "Authorization");
    }

    /** robots.txt of the crawled URL has the headers, the one of a site that it redirects to does not. */
    @Test
    public void test_robotsTxt() throws IOException {
        final Site other = startSite();
        final Site site = startSite();
        site.page("/robots.txt", "User-agent: *\nDisallow:\n");
        other.page("/robots.txt", "User-agent: *\nDisallow:\n");
        site.redirect("/", other.url("127.0.0.1", "/landing"));
        final PlaywrightClient client = createClient(headers("X-Test", "value"));

        crawl(client, site.url("localhost", "/"));

        site.assertHeader("X-Test", "value", "/robots.txt", "/");
        other.assertRequested("/robots.txt", "/landing");
        other.assertNoHeader("X-Test");
    }

    /** With a shared worker, the headers of its owner go to the URL that each client crawls. */
    @Test
    public void test_sharedWorker() throws IOException {
        final Site other = startSite();
        final Site first = startSite();
        final Site second = startSite();
        first.page("/", "<html><body>first</body></html>");
        second.page("/", "<html><body><img src=\"" + other.url("127.0.0.1", "/image.png") + "\"></body></html>");
        final Map<String, Object> params = headers("X-Test", "value");
        params.put("sharedClient", Boolean.TRUE);
        final PlaywrightClient owner = createClient(params);
        owner.init();
        final Map<String, Object> joiningParams = new HashMap<>();
        joiningParams.put("sharedClient", Boolean.TRUE);
        final PlaywrightClient joining = createClient(joiningParams);
        joining.init();

        fetch(owner, first.url("localhost", "/"));
        fetch(joining, second.url("localhost", "/"));

        first.assertHeader("X-Test", "value", "/");
        second.assertHeader("X-Test", "value", "/");
        other.assertNoHeader("X-Test");
    }

    /** A page that replaces a broken one adds the headers as well. */
    @Test
    public void test_replacedPage() throws IOException {
        final Site site = startSite();
        final Site closed = startSite();
        closed.server.stop(0);
        final PlaywrightClient client = createClient(headers("X-Test", "value"));

        Assertions.assertThrows(CrawlingAccessException.class, () -> fetch(client, closed.url("localhost", "/")));
        fetch(client, site.url("localhost", "/"));

        site.assertHeader("X-Test", "value", "/");
    }

    /** A header that the browser refuses to send fails the URL, without waiting for a timeout. */
    @Test
    @Timeout(20)
    public void test_refusedHeader() throws IOException {
        final Site site = startSite();
        final PlaywrightClient client = createClient(headers("Host", "example.com"));

        Assertions.assertThrows(CrawlingAccessException.class, () -> fetch(client, site.url("localhost", "/")));

        assertNull(site.request("/"));
    }

    /** The headers are added to requests that go through a proxy that asks for credentials. */
    @Test
    public void test_withProxyCredentials() throws IOException {
        final Site proxy = startSite();
        proxy.handle("/", exchange -> {
            if (exchange.getRequestHeaders().getFirst("Proxy-Authorization") == null) {
                exchange.getResponseHeaders().add("Proxy-Authenticate", "Basic realm=\"proxy\"");
                send(exchange, 407, "denied");
                return;
            }
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            send(exchange, 200, "<html><body>proxied</body></html>");
        });
        final Map<String, Object> params = headers("X-Test", "value");
        params.put(HcHttpClient.PROXY_HOST_PROPERTY, "127.0.0.1");
        params.put(HcHttpClient.PROXY_PORT_PROPERTY, proxy.port());
        params.put(HcHttpClient.PROXY_CREDENTIALS_PROPERTY, createAuthentication(null, -1, "user", "password"));
        final PlaywrightClient client = createClient(params);

        assertEquals(200, fetch(client, "http://crawled.test/").getHttpStatusCode());

        proxy.assertHeader("X-Test", "value", "/");
    }

    /** The same goes for https. */
    @Test
    public void test_https() throws IOException, GeneralSecurityException {
        final Site other = startSite();
        final Site site = startHttpsSite();
        site.page("/", "<html><body><img src=\"" + other.url("127.0.0.1", "/image.png") + "\"></body></html>");
        final Map<String, Object> params = headers("X-Test", "value");
        params.put("ignoreHttpsErrors", Boolean.TRUE);
        final PlaywrightClient client = createClient(params);

        assertEquals(200, fetch(client, "https://localhost:" + site.port() + "/").getHttpStatusCode());

        site.assertHeader("X-Test", "value", "/");
        other.assertRequested("/image.png");
        other.assertNoHeader("X-Test");
    }

    /** A host name is compared as the browser writes it, which is not how Java converts this one. */
    @Test
    public void test_hostWithSharpS() throws IOException {
        assertHeaderThroughProxy("http://stra\u00dfe.test/eszett", "/eszett");
    }

    /** The long form of an IPv6 address is the same site as its short form. */
    @Test
    public void test_longFormOfIpv6Address() throws IOException {
        assertHeaderThroughProxy("http://[2001:db8:0:0:0:0:0:1]/ipv6", "/ipv6");
    }

    /** A default port written with a leading zero is the same site. */
    @Test
    public void test_portWithLeadingZero() throws IOException {
        assertHeaderThroughProxy("http://port.test:080/port", "/port");
    }

    /** A percent-encoded host name is the same site as the decoded one. */
    @Test
    public void test_percentEncodedHost() throws IOException {
        assertHeaderThroughProxy("http://pct%2dhost.test/percent", "/percent");
    }

    /** A short form of an IPv4 address is the same site as its full form. */
    @Test
    public void test_shortFormOfIpv4Address() throws IOException {
        final Site site = startSite();
        final PlaywrightClient client = createClient(headers("X-Test", "value"));

        fetch(client, site.url("127.1", "/"));

        site.assertHeader("X-Test", "value", "/");
    }

    /** The URL is read by the browser also when the pages may not run scripts. */
    @Test
    public void test_javaScriptDisabled() throws IOException {
        final Site proxy = startSite();
        final PlaywrightClient client = createClient(proxied(proxy));
        client.setNewContextOptions(new Browser.NewContextOptions().setJavaScriptEnabled(false));

        fetch(client, "http://stra\u00dfe.test/eszett");

        proxy.assertHeader("X-Test", "value", "/eszett");
    }

    /** robots.txt of a URL that the browser writes differently has the headers too. */
    @Test
    public void test_robotsTxtOfUrlInAnotherForm() throws IOException {
        final Site site = startSite();
        site.page("/robots.txt", "User-agent: *\nDisallow:\n");
        final PlaywrightClient client = createClient(headers("X-Test", "value"));

        crawl(client, site.url("127.1", "/"));

        // also the one read again for the URL as the browser writes it
        assertEquals("value", site.request("/robots.txt").getFirst("X-Test"));
        site.assertHeader("X-Test", "value", "/robots.txt", "/");
    }

    /** A configured Cookie header is sent only where the browser has no cookie of its own to send. */
    @Test
    public void test_cookiesOfSiteComeBeforeConfiguredCookie() throws IOException {
        final Site site = startSite();
        site.cookie("/app/login", "session=abc; Path=/app", "/app/home");
        site.page("/app/home", "<html><body><img src=\"/app/image.png\"><img src=\"/outside.png\">"
                + "<script>fetch('/app/omitted', {credentials: 'omit'});</script></body></html>");
        final PlaywrightClient client = createClient(headers("Cookie", "token=secret"));

        fetch(client, site.url("localhost", "/app/login"));
        fetch(client, site.url("localhost", "/app/later"));
        fetch(client, site.url("localhost", "/elsewhere"));

        // no cookie of the browser yet, none for the path, or none to be sent
        site.assertHeader("Cookie", "token=secret", "/app/login", "/outside.png", "/app/omitted", "/elsewhere");
        site.assertHeader("Cookie", "session=abc", "/app/home", "/app/image.png", "/app/later");
    }

    /** A page that cannot be set up to add the headers is not left open. */
    @Test
    public void test_pageIsClosedWhenHeadersCannotBeAdded() throws IOException {
        final AtomicBoolean failing = new AtomicBoolean();
        final PlaywrightClient client = new PlaywrightClient() {
            @Override
            protected void applyRequestHeaders(final Page page) {
                if (failing.get()) {
                    throw new PlaywrightException("failure");
                }
                super.applyRequestHeaders(page);
            }
        };
        client.setInitParameterMap(headers("X-Test", "value"));
        clients.add(client);
        client.init();
        final BrowserContext context = client.worker.getValue3();
        failing.set(true);

        Assertions.assertThrows(PlaywrightException.class, () -> client.createPage(context));

        assertEquals(1, context.pages().size());
    }

    /** The https form of an http URL is the same site, other ports, schemes and hosts are not. */
    @Test
    public void test_getRequestHeaderOrigins() {
        assertEquals(Set.of("http://example.com", "https://example.com"),
                PlaywrightClient.getRequestHeaderOrigins("HTTP://Example.COM:80/path"));
        assertEquals(Set.of("https://example.com"), PlaywrightClient.getRequestHeaderOrigins("https://example.com/"));
        assertEquals(Set.of("http://example.com:8080"), PlaywrightClient.getRequestHeaderOrigins("http://example.com:8080/"));
        // not strasse.example, which the browser takes for another host
        assertEquals(Set.of("http://stra\u00dfe.example", "https://stra\u00dfe.example"),
                PlaywrightClient.getRequestHeaderOrigins("http://stra\u00dfe.example"));
        assertEquals(Collections.emptySet(), PlaywrightClient.getRequestHeaderOrigins("data:text/html,x"));
    }

    private void assertHeaderThroughProxy(final String url, final String path) throws IOException {
        final Site proxy = startSite();
        final PlaywrightClient client = createClient(proxied(proxy));

        assertEquals(200, fetch(client, url).getHttpStatusCode());

        proxy.assertHeader("X-Test", "value", path);
    }

    /** The parameters of a client that reaches every host but a loopback one through the given server. */
    private static Map<String, Object> proxied(final Site proxy) {
        final Map<String, Object> params = headers("X-Test", "value");
        params.put(HcHttpClient.PROXY_HOST_PROPERTY, "127.0.0.1");
        params.put(HcHttpClient.PROXY_PORT_PROPERTY, proxy.port());
        return params;
    }

    /** Fetches a URL in a crawl, where robots.txt is read. */
    private static void crawl(final PlaywrightClient client, final String url) {
        final CrawlerContext crawlerContext = new CrawlerContext();
        crawlerContext.setUrlFilter(new UrlFilterImpl() {
            @Override
            public boolean match(final String target) {
                return true;
            }

            @Override
            public void addExclude(final String urlPattern) {
                // the rules of robots.txt are not needed here
            }
        });
        CrawlingParameterUtil.setCrawlerContext(crawlerContext);
        try {
            fetch(client, url);
        } finally {
            CrawlingParameterUtil.setCrawlerContext(null);
        }
    }

    private static Map<String, Object> headers(final String... namesAndValues) {
        final RequestHeader[] requestHeaders = new RequestHeader[namesAndValues.length / 2];
        for (int i = 0; i < requestHeaders.length; i++) {
            requestHeaders[i] = new RequestHeader(namesAndValues[i * 2], namesAndValues[i * 2 + 1]);
        }
        final Map<String, Object> params = new HashMap<>();
        params.put(HcHttpClient.REQUEST_HEADERS_PROPERTY, requestHeaders);
        return params;
    }

    private PlaywrightClient createClient(final Map<String, Object> params) {
        final PlaywrightClient client = new PlaywrightClient() {
            @Override
            protected Optional<MimeTypeHelper> getMimeTypeHelper() {
                return Optional.of(new MimeTypeHelperImpl());
            }

            @Override
            protected Optional<ContentLengthHelper> getContentLengthHelper() {
                return Optional.of(new ContentLengthHelper());
            }

            @Override
            protected Optional<RobotsTxtHelper> getRobotsTxtHelper() {
                return Optional.of(new RobotsTxtHelper());
            }
        };
        client.setInitParameterMap(params);
        clients.add(client);
        return client;
    }

    private static ResponseData fetch(final PlaywrightClient client, final String url) {
        return client.execute(RequestDataBuilder.newRequestData().get().url(url).build());
    }

    private static WebAuthenticationConfig createAuthentication(final String host, final int port, final String username,
            final String password) {
        final WebAuthenticationConfig config = new WebAuthenticationConfig();
        config.setAuthSchemeType(AuthSchemeType.BASIC);
        config.setHost(host);
        config.setPort(port);
        final CredentialsConfig credentials = new CredentialsConfig();
        credentials.setUsername(username);
        credentials.setPassword(password);
        config.setCredentials(credentials);
        return config;
    }

    private static void send(final HttpExchange exchange, final int status, final String body) throws IOException {
        final byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    /** Starts a server that records the headers of its requests. Paths without a handler answer with an empty page. */
    private Site startSite() throws IOException {
        final Site site = new Site(HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0));
        site.server.start();
        site.page("/", "<html><body>page</body></html>");
        sites.add(site);
        return site;
    }

    private Site startHttpsSite() throws IOException, GeneralSecurityException {
        final char[] password = "password".toCharArray();
        final KeyStore keyStore = KeyStore.getInstance("JKS");
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("sslKeystore/selfsigned_keystore.jks")) {
            keyStore.load(in, password);
        }
        final KeyManagerFactory keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagers.init(keyStore, password);
        final SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(keyManagers.getKeyManagers(), null, null);
        final HttpsServer server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(sslContext));
        final Site site = new Site(server);
        server.start();
        sites.add(site);
        return site;
    }

    private interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }

    private static final class Site {
        private final HttpServer server;

        private final Map<String, Handler> handlers = new HashMap<>();

        private final List<Map.Entry<String, Headers>> requests = Collections.synchronizedList(new ArrayList<>());

        private Site(final HttpServer server) {
            this.server = server;
            server.createContext("/", exchange -> {
                final String path = exchange.getRequestURI().getPath();
                requests.add(Map.entry(path, exchange.getRequestHeaders()));
                final Handler handler = handlers.get(path);
                if (handler != null) {
                    handler.handle(exchange);
                } else {
                    exchange.getResponseHeaders().add("Content-Type", "text/html; charset=UTF-8");
                    exchange.getResponseHeaders().add("Access-Control-Allow-Origin", "*");
                    send(exchange, 200, "<html><body></body></html>");
                }
            });
        }

        private void handle(final String path, final Handler handler) {
            handlers.put(path, handler);
        }

        private void content(final String path, final String contentType, final String body) {
            handle(path, exchange -> {
                exchange.getResponseHeaders().add("Content-Type", contentType + "; charset=UTF-8");
                send(exchange, 200, body);
            });
        }

        private void page(final String path, final String body) {
            content(path, path.endsWith(".txt") ? "text/plain" : "text/html", body);
        }

        private void script(final String path, final String body) {
            content(path, "text/javascript", body);
        }

        private void redirect(final String path, final String location) {
            handle(path, exchange -> {
                exchange.getResponseHeaders().add("Location", location);
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
            });
        }

        private void cookie(final String path, final String cookie, final String location) {
            handle(path, exchange -> {
                exchange.getResponseHeaders().add("Set-Cookie", cookie);
                exchange.getResponseHeaders().add("Location", location);
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
            });
        }

        private int port() {
            return server.getAddress().getPort();
        }

        private String url(final String host, final String path) {
            return "http://" + host + ":" + port() + path;
        }

        private Headers request(final String path) {
            synchronized (requests) {
                return requests.stream().filter(r -> r.getKey().equals(path)).map(Map.Entry::getValue).findFirst().orElse(null);
            }
        }

        private void assertRequested(final String... paths) {
            for (final String path : paths) {
                Assertions.assertNotNull(request(path), path + " was not requested");
            }
        }

        private void assertHeader(final String name, final String value, final String... paths) {
            assertRequested(paths);
            synchronized (requests) {
                for (final String path : paths) {
                    final List<String> values = requests.stream()
                            .filter(r -> r.getKey().equals(path))
                            .map(r -> String.valueOf(r.getValue().getFirst(name)))
                            .collect(Collectors.toList());
                    Assertions.assertEquals(value, values.get(values.size() - 1), name + " of " + path);
                }
            }
        }

        private void assertNoHeader(final String... names) {
            synchronized (requests) {
                for (final String name : names) {
                    Assertions.assertEquals(Collections.emptyList(),
                            requests.stream().filter(r -> r.getValue().containsKey(name)).map(Map.Entry::getKey).toList(), name);
                }
            }
        }
    }
}
