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
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.codelibs.fess.crawler.builder.RequestDataBuilder;
import org.codelibs.fess.crawler.client.http.config.CredentialsConfig;
import org.codelibs.fess.crawler.client.http.config.WebAuthenticationConfig;
import org.codelibs.fess.crawler.client.http.config.WebAuthenticationConfig.AuthSchemeType;
import org.codelibs.fess.crawler.entity.ResponseData;
import org.codelibs.fess.crawler.helper.MimeTypeHelper;
import org.codelibs.fess.crawler.helper.impl.MimeTypeHelperImpl;
import org.dbflute.utflute.core.PlainTestCase;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.parallel.Isolated;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;

import com.sun.net.httpserver.HttpServer;

/**
 * Tests which servers {@link PlaywrightClient} gives the credentials of a web authentication to.
 *
 * <p>Every server listens on a free port of the loopback address. "localhost" and "127.0.0.1" reach the same
 * server, but are different hosts to the browser.</p>
 *
 * <p>Isolated, because the shared worker is one per JVM: a test of another class running at the same time could build
 * it first, and a client of this class would then browse with that one's settings, without credentials.</p>
 */
@Isolated
public class PlaywrightClientHttpCredentialsTest extends PlainTestCase {

    private final List<Site> sites = new ArrayList<>();

    private PlaywrightClient client;

    @Override
    protected void tearDown(final TestInfo testInfo) throws Exception {
        if (client != null) {
            client.close();
        }
        sites.forEach(site -> site.server.stop(0));
        super.tearDown(testInfo);
    }

    /** A page of the configured site can load things from another server, which must not get the password. */
    @Test
    public void test_credentialsAreNotSentToAnotherHost() throws IOException {
        final Site other = startSite("other", "secret", "other");
        final String elsewhere = "http://127.0.0.1:" + other.port();
        final Site site = startSite("user", "password", "<html><body>Welcome<img src=\"" + elsewhere + "/image.png\"><script src=\""
                + elsewhere + "/script.js\"></script><iframe src=\"" + elsewhere + "/frame.html\"></iframe></body></html>");
        client = createClient(createAuthentication("localhost", site.port(), "user", "password"));

        assertEquals(200, fetch("http://localhost:" + site.port() + "/").getHttpStatusCode());

        assertEquals(3L, other.requests());
        assertEquals(Collections.emptyList(), other.authorizations);
    }

    /** A blank port stands for every port of the host. */
    @Test
    public void test_blankPortAppliesToEveryCrawledPort() throws IOException {
        final Site first = startSite("user", "password", "first");
        final Site second = startSite("user", "password", "second");
        client = createClient(createAuthentication("localhost", -1, "user", "password"));

        assertEquals(200, fetch("http://localhost:" + first.port() + "/").getHttpStatusCode());
        assertEquals(200, fetch("http://localhost:" + second.port() + "/").getHttpStatusCode());
    }

    /** A blank port does not stand for another host. */
    @Test
    public void test_blankPortIsStillLimitedToTheHost() throws IOException {
        final Site other = startSite("user", "password", "other");
        client = createClient(createAuthentication("localhost", -1, "user", "password"));

        assertEquals(401, fetch("http://127.0.0.1:" + other.port() + "/").getHttpStatusCode());

        assertEquals(Collections.emptyList(), other.authorizations);
    }

    /** Each authentication applies to its own site. */
    @Test
    public void test_eachAuthenticationAppliesToItsOwnSite() throws IOException {
        final Site first = startSite("alice", "apple", "first");
        final Site second = startSite("bob", "banana", "second");
        client = createClient(createAuthentication("localhost", first.port(), "alice", "apple"),
                createAuthentication("127.0.0.1", second.port(), "bob", "banana"));

        assertEquals(200, fetch("http://localhost:" + first.port() + "/").getHttpStatusCode());
        assertEquals(200, fetch("http://127.0.0.1:" + second.port() + "/").getHttpStatusCode());
    }

    /** A blank host stands for every host, as before. */
    @Test
    public void test_blankHostAppliesToEveryHost() throws IOException {
        final Site site = startSite("user", "password", "site");
        client = createClient(createAuthentication(null, -1, "user", "password"));

        assertEquals(200, fetch("http://localhost:" + site.port() + "/").getHttpStatusCode());
        assertEquals(200, fetch("http://127.0.0.1:" + site.port() + "/").getHttpStatusCode());
    }

    /** The credentials of a host come before those without a hostname, also when added for a crawled port. */
    @Test
    public void test_hostCredentialsComeBeforeThoseWithoutHostname() throws IOException {
        final Site site = startSite("user", "password", "site");
        client = createClient(createAuthentication(null, -1, "other", "other"), createAuthentication("localhost", -1, "user", "password"));

        assertEquals(200, fetch("http://localhost:" + site.port() + "/").getHttpStatusCode());
    }

    /** The credentials of a host name with a sharp s are for that host, not for the one spelled with "ss". */
    @Test
    public void test_hostWithSharpS() throws IOException {
        final Site proxy = startSite("user", "password", "site");
        client = createProxiedClient(proxy, createAuthentication("stra\u00dfe.test", -1, "user", "password"));

        assertEquals(401, fetch("http://strasse.test/").getHttpStatusCode());
        assertEquals(Collections.emptyList(), proxy.authorizations);
        assertEquals(200, fetch("http://stra\u00dfe.test/").getHttpStatusCode());
        // a port that is added when it is crawled
        assertEquals(200, fetch("http://stra\u00dfe.test:8080/").getHttpStatusCode());
    }

    /** The host of an origin is the one that the browser uses for the same host name. */
    @Test
    public void test_createHttpCredentials_hostsAsBrowserWritesThem() {
        final List<String> hosts = List.of("stra\u00dfe.example", "STRA\u1e9eE.example", "\u03b2\u03cc\u03bb\u03bf\u03c2.example",
                "fu\u00dfball.\u65e5\u672c", "\uff26\u00fc\u00df\u3002example", "\u0646\u0627\u0645\u0647\u200c\u0627\u06cc.example",
                "\u0915\u094d\u200d\u0937.example", "b\u00fccher.example", "\u65e5\u672c.example", "a\u03f2.example");
        final List<String> expected;
        try (Playwright playwright = Playwright.create(); Browser browser = playwright.chromium().launch()) {
            final Page page = browser.newPage();
            expected = hosts.stream().map(host -> (String) page.evaluate("h => new URL('http://' + h).origin", host)).toList();
        }

        for (int i = 0; i < hosts.size(); i++) {
            final WebAuthenticationConfig authentication = createAuthentication(hosts.get(i), -1, "user", "password");
            authentication.setScheme("http");
            Assertions.assertEquals(expected.get(i),
                    new PlaywrightClient().createHttpCredentials(new WebAuthenticationConfig[] { authentication }).get(0).origin,
                    hosts.get(i));
        }
    }

    /** The origins are written as a browser writes them, and the narrower authentications come first. */
    @Test
    public void test_createHttpCredentials_origins() {
        final WebAuthenticationConfig withScheme = createAuthentication("example.com", 443, "d", "d");
        withScheme.setScheme("HTTPS");
        final WebAuthenticationConfig form = createAuthentication("form.example.com", -1, "f", "f");
        form.setAuthSchemeType(AuthSchemeType.FORM);

        final List<String> origins = new PlaywrightClient()
                .createHttpCredentials(new WebAuthenticationConfig[] { createAuthentication(null, -1, "any", "any"),
                        createAuthentication("Example.COM", -1, "a", "a"), createAuthentication("::1", 8080, "b", "b"),
                        createAuthentication("\u65e5\u672c.example", 80, "c", "c"), withScheme, form })
                .stream()
                .map(c -> c.username + " " + c.origin)
                .toList();

        assertEquals(List.of("b http://[::1]:8080", "b https://[::1]:8080", "c http://xn--wgv71a.example",
                "c https://xn--wgv71a.example:80", "d https://example.com", "a http://example.com", "a https://example.com", "any null"),
                origins);
    }

    /** A client that shares a worker adds a crawled port to the credentials of the client that built it. */
    @Test
    public void test_blankPortWithSharedWorker() throws IOException {
        final Site first = startSite("user", "password", "first");
        final Site second = startSite("user", "password", "second");
        client = createClient(createAuthentication("localhost", -1, "user", "password"));
        shareWorker(client, createAuthentication("localhost", -1, "user", "password"));
        final PlaywrightClient other = createClient();
        shareWorker(other);
        try {
            assertEquals(200, fetch("http://localhost:" + first.port() + "/").getHttpStatusCode());
            assertEquals(200,
                    other.execute(RequestDataBuilder.newRequestData().get().url("http://localhost:" + second.port() + "/").build())
                            .getHttpStatusCode());
        } finally {
            other.close();
        }
    }

    private static void shareWorker(final PlaywrightClient client, final WebAuthenticationConfig... authentications) {
        final Map<String, Object> initParamMap = new HashMap<>();
        initParamMap.put(HcHttpClient.AUTHENTICATIONS_PROPERTY, authentications);
        initParamMap.put("sharedClient", Boolean.TRUE);
        client.setInitParameterMap(initParamMap);
        client.init();
    }

    /** A client that reaches every host but a loopback one through the given server. */
    private static PlaywrightClient createProxiedClient(final Site proxy, final WebAuthenticationConfig... authentications) {
        final PlaywrightClient client = createClient();
        final Map<String, Object> initParamMap = new HashMap<>();
        initParamMap.put(HcHttpClient.AUTHENTICATIONS_PROPERTY, authentications);
        initParamMap.put(HcHttpClient.PROXY_HOST_PROPERTY, "127.0.0.1");
        initParamMap.put(HcHttpClient.PROXY_PORT_PROPERTY, proxy.port());
        client.setInitParameterMap(initParamMap);
        return client;
    }

    private ResponseData fetch(final String url) {
        return client.execute(RequestDataBuilder.newRequestData().get().url(url).build());
    }

    private static PlaywrightClient createClient(final WebAuthenticationConfig... authentications) {
        final PlaywrightClient client = new PlaywrightClient() {
            @Override
            protected Optional<MimeTypeHelper> getMimeTypeHelper() {
                return Optional.of(new MimeTypeHelperImpl());
            }
        };
        final Map<String, Object> initParamMap = new HashMap<>();
        initParamMap.put(HcHttpClient.AUTHENTICATIONS_PROPERTY, authentications);
        client.setInitParameterMap(initParamMap);
        return client;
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

    /** Starts a server that answers with the body only when the Basic credentials are the given ones. */
    private Site startSite(final String username, final String password, final String body) throws IOException {
        final Site site = new Site(HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0));
        final String expected = "Basic " + Base64.getEncoder().encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
        site.server.createContext("/", exchange -> {
            final String authorization = exchange.getRequestHeaders().getFirst("Authorization");
            if (authorization != null) {
                site.authorizations.add(authorization);
            }
            final boolean authorized = expected.equals(authorization);
            if (!"/favicon.ico".equals(exchange.getRequestURI().getPath())) {
                site.paths.add(exchange.getRequestURI().getPath());
            }
            if (!authorized) {
                exchange.getResponseHeaders().add("WWW-Authenticate", "Basic realm=\"test\"");
            }
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=UTF-8");
            final byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(authorized ? 200 : 401, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        site.server.start();
        sites.add(site);
        return site;
    }

    private static final class Site {
        private final HttpServer server;

        private final List<String> authorizations = Collections.synchronizedList(new ArrayList<>());

        private final List<String> paths = Collections.synchronizedList(new ArrayList<>());

        private Site(final HttpServer server) {
            this.server = server;
        }

        private int port() {
            return server.getAddress().getPort();
        }

        private long requests() {
            return paths.stream().distinct().count();
        }
    }
}
