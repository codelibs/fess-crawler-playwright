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

import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.codelibs.fess.crawler.CrawlerContext;
import org.codelibs.fess.crawler.builder.RequestDataBuilder;
import org.codelibs.fess.crawler.client.http.config.CredentialsConfig;
import org.codelibs.fess.crawler.client.http.config.WebAuthenticationConfig;
import org.codelibs.fess.crawler.client.http.config.WebAuthenticationConfig.AuthSchemeType;
import org.codelibs.fess.crawler.exception.RobotsTxtDisallowedException;
import org.codelibs.fess.crawler.helper.MimeTypeHelper;
import org.codelibs.fess.crawler.helper.RobotsTxtHelper;
import org.codelibs.fess.crawler.helper.impl.MimeTypeHelperImpl;
import org.codelibs.fess.crawler.util.CrawlingParameterUtil;
import org.dbflute.utflute.core.PlainTestCase;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.io.Content;
import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.util.Callback;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.microsoft.playwright.BrowserType;

/**
 * Tests that robots.txt is read through a proxy which opens tunnels for https only, as Squid does by default.
 */
public class PlaywrightClientProxyRobotsTxtTest extends PlainTestCase {

    private static final String PROXY_AUTHORIZATION =
            "Basic " + Base64.getEncoder().encodeToString("proxyuser:proxypass".getBytes(StandardCharsets.UTF_8));

    /**
     * A proxy that answers for every site itself. It records each request as its method, URL and X-Test header.
     */
    private static Server startProxy(final int port, final List<String> requests) throws Exception {
        final Server server = new Server();
        final ServerConnector connector = new ServerConnector(server);
        connector.setPort(port);
        server.addConnector(connector);
        server.setHandler(new Handler.Abstract() {
            @Override
            public boolean handle(final Request request, final Response response, final Callback callback) throws Exception {
                if ("CONNECT".equals(request.getMethod())) {
                    requests.add("CONNECT");
                    response.setStatus(403);
                    callback.succeeded();
                    return true;
                }
                final String authorization = request.getHeaders().get(HttpHeader.PROXY_AUTHORIZATION);
                if (!PROXY_AUTHORIZATION.equals(authorization)) {
                    requests.add("407 " + authorization);
                    response.setStatus(407);
                    response.getHeaders().put(HttpHeader.PROXY_AUTHENTICATE, "Basic realm=\"proxy\"");
                    callback.succeeded();
                    return true;
                }
                final String url = request.getHttpURI().asString();
                requests.add(request.getMethod() + " " + url + " " + request.getHeaders().get("X-Test"));
                response.setStatus(200);
                final boolean robotsTxt = url.endsWith("/robots.txt");
                response.getHeaders().put(HttpHeader.CONTENT_TYPE, robotsTxt ? "text/plain" : "text/html");
                Content.Sink.write(response, true, robotsTxt ? "User-agent: *\nDisallow: /secret/\n" : "<html><body>page</body></html>",
                        callback);
                return true;
            }
        });
        server.start();
        return server;
    }

    private static int freePort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static Map<String, Object> proxyParams(final String host, final Object port) {
        final CredentialsConfig credentials = new CredentialsConfig();
        credentials.setUsername("proxyuser");
        credentials.setPassword("proxypass");
        final WebAuthenticationConfig proxyCredentials = new WebAuthenticationConfig();
        proxyCredentials.setCredentials(credentials);
        final Map<String, Object> params = new HashMap<>();
        params.put(HcHttpClient.PROXY_HOST_PROPERTY, host);
        params.put(HcHttpClient.PROXY_PORT_PROPERTY, port);
        params.put(HcHttpClient.PROXY_CREDENTIALS_PROPERTY, proxyCredentials);
        return params;
    }

    @Test
    @Timeout(60)
    public void test_execute_robotsTxtIsReadThroughProxyWithoutTunnel() throws Exception {
        final int port = freePort();
        final List<String> requests = Collections.synchronizedList(new ArrayList<>());

        final WebAuthenticationConfig form = new WebAuthenticationConfig();
        form.setAuthSchemeType(AuthSchemeType.FORM);
        final CredentialsConfig user = new CredentialsConfig();
        user.setUsername("user");
        user.setPassword("password");
        form.setCredentials(user);
        form.setFormParameters(Map.of("login_method", "POST", "login_url", "http://site.test/login", "login_parameters",
                "username=${username}&password=${password}"));
        final Map<String, Object> params = proxyParams("localhost", port);
        params.put(HcHttpClient.AUTHENTICATIONS_PROPERTY, new WebAuthenticationConfig[] { form });
        params.put(HcHttpClient.REQUEST_HEADERS_PROPERTY, new RequestHeader[] { new RequestHeader("X-Test", "value") });

        final MimeTypeHelper mimeTypeHelper = new MimeTypeHelperImpl();
        final RobotsTxtHelper robotsTxtHelper = new RobotsTxtHelper();
        final PlaywrightClient client = new PlaywrightClient() {
            @Override
            protected Optional<MimeTypeHelper> getMimeTypeHelper() {
                return Optional.of(mimeTypeHelper);
            }

            @Override
            protected Optional<RobotsTxtHelper> getRobotsTxtHelper() {
                return Optional.of(robotsTxtHelper);
            }
        };
        client.setInitParameterMap(params);
        client.setLaunchOptions(new BrowserType.LaunchOptions().setHeadless(true));
        client.setCloseTimeout(10);
        final Server proxy = startProxy(port, requests);
        try {
            client.init();
            CrawlingParameterUtil.setCrawlerContext(new CrawlerContext());
            try {
                client.execute(RequestDataBuilder.newRequestData().get().url("http://site.test/secret/page.html").build());
                fail(); // a disallowed URL must not be fetched
            } catch (final RobotsTxtDisallowedException e) {
                assertTrue(e.getMessage().endsWith("http://site.test/secret/page.html"));
            }
        } finally {
            CrawlingParameterUtil.setCrawlerContext(null);
            client.close();
            proxy.stop();
        }

        assertTrue(requests.contains("GET http://site.test/robots.txt value"));
        assertFalse(requests.contains("CONNECT"));
        // the login of the browser context only, not another one for robots.txt
        assertEquals(1L, requests.stream().filter(r -> r.startsWith("POST http://site.test/login")).count());
    }

    @Test
    @Timeout(60)
    public void test_fetchRobotsTxt_siteCredentialsAreNotOfferedToProxy() throws Exception {
        final int port = freePort();
        final List<String> requests = Collections.synchronizedList(new ArrayList<>());

        // a web authentication without a hostname, and no credentials for the proxy
        final CredentialsConfig user = new CredentialsConfig();
        user.setUsername("siteuser");
        user.setPassword("sitepass");
        final WebAuthenticationConfig authentication = new WebAuthenticationConfig();
        authentication.setAuthSchemeType(AuthSchemeType.BASIC);
        authentication.setCredentials(user);
        final Map<String, Object> params = proxyParams("localhost", port);
        params.remove(HcHttpClient.PROXY_CREDENTIALS_PROPERTY);
        params.put(HcHttpClient.AUTHENTICATIONS_PROPERTY, new WebAuthenticationConfig[] { authentication });

        final PlaywrightClient client = new PlaywrightClient();
        client.setInitParameterMap(params);
        final Server proxy = startProxy(port, requests);
        try {
            assertEquals(407, client.fetchRobotsTxt("http://site.test/robots.txt", "http://site.test/", null).statusCode());
        } finally {
            proxy.stop();
        }

        assertEquals(List.of("407 null"), requests);
    }

    @Test
    public void test_isForwardedByProxy() {
        assertTrue(isForwarded(proxyParams("proxy.test", "3128"), "http://site.test/robots.txt"));
        assertTrue(isForwarded(proxyParams("proxy.test", 3128), "HTTP://site.test:8080/robots.txt"));
        // a tunnel is how https goes through a proxy
        assertFalse(isForwarded(proxyParams("proxy.test", 3128), "https://site.test/robots.txt"));
        // the HTTP client needs both, and speaks to an HTTP proxy only
        assertFalse(isForwarded(proxyParams("proxy.test", null), "http://site.test/robots.txt"));
        assertFalse(isForwarded(proxyParams("socks5://proxy.test", 1080), "http://site.test/robots.txt"));
        assertFalse(isForwarded(new HashMap<>(), "http://site.test/robots.txt"));

        final Map<String, Object> bypass = proxyParams("proxy.test", 3128);
        bypass.put(PlaywrightClient.PROXY_BYPASS_PROPERTY, "intra.test, .example.com");
        assertFalse(isForwarded(bypass, "http://intra.test/robots.txt"));
        assertFalse(isForwarded(bypass, "http://www.intra.test:8080/robots.txt"));
        assertFalse(isForwarded(bypass, "http://WWW.Example.com/robots.txt"));
        assertTrue(isForwarded(bypass, "http://otherintra.test/robots.txt"));
    }

    private static boolean isForwarded(final Map<String, Object> params, final String url) {
        final PlaywrightClient client = new PlaywrightClient();
        client.setInitParameterMap(params);
        return client.isForwardedByProxy(url);
    }
}
