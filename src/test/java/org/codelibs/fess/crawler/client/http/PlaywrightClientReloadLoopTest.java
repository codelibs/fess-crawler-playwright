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

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import org.codelibs.core.io.InputStreamUtil;
import org.codelibs.fess.crawler.builder.RequestDataBuilder;
import org.codelibs.fess.crawler.entity.ResponseData;
import org.codelibs.fess.crawler.exception.CrawlingAccessException;
import org.codelibs.fess.crawler.helper.MimeTypeHelper;
import org.codelibs.fess.crawler.helper.impl.MimeTypeHelperImpl;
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
import com.microsoft.playwright.PlaywrightException;

/**
 * A page that keeps loading itself must not be requested for as long as the client waits for it.
 */
public class PlaywrightClientReloadLoopTest extends PlainTestCase {

    /** Well above the limit of the client, and far below what an unchecked loop makes in a few seconds. */
    private static final int MAX_EXPECTED_REQUESTS = 200;

    @Test
    @Timeout(60)
    public void test_execute_metaRefreshToItself() throws Exception {
        final AtomicInteger requests = new AtomicInteger();
        final Server server = startServer(requests);
        final PlaywrightClient client = newClient();
        try {
            client.init();
            try (ResponseData responseData = get(client, server, "/refresh")) {
                assertEquals(url(server, "/refresh"), responseData.getUrl());
                assertContains(body(responseData), "CONTENT");
            }
            assertTrue(requests.get() < MAX_EXPECTED_REQUESTS);
        } finally {
            client.close();
            server.stop();
        }
    }

    @Test
    @Timeout(60)
    public void test_execute_reloadLoop() throws Exception {
        assertLoopIsStopped("/reload");
    }

    @Test
    @Timeout(60)
    public void test_execute_redirectLoopByScript() throws Exception {
        assertLoopIsStopped("/loop-a");
    }

    @Test
    @Timeout(60)
    public void test_execute_reloadOnceIsFollowed() throws Exception {
        final AtomicInteger requests = new AtomicInteger();
        final Server server = startServer(requests);
        final PlaywrightClient client = newClient();
        try {
            client.init();
            // the page reloads itself until the cookie it sets is there, then shows its content
            for (int i = 0; i < 2; i++) {
                try (ResponseData responseData = get(client, server, "/cookie-check")) {
                    assertContains(body(responseData), "CONTENT");
                }
            }
        } finally {
            client.close();
            server.stop();
        }
    }

    private void assertLoopIsStopped(final String path) throws Exception {
        final AtomicInteger requests = new AtomicInteger();
        final Server server = startServer(requests);
        final PlaywrightClient client = newClient();
        try {
            client.init();
            try (ResponseData responseData = get(client, server, path)) {
                log("returned: " + responseData.getUrl());
            } catch (final CrawlingAccessException | PlaywrightException e) {
                log("failed: " + e.getMessage());
            }
            // two URLs take turns in a redirect loop
            assertTrue(requests.get() < MAX_EXPECTED_REQUESTS);
        } finally {
            client.close();
            server.stop();
        }
    }

    private static ResponseData get(final PlaywrightClient client, final Server server, final String path) {
        return client.execute(RequestDataBuilder.newRequestData().get().url(url(server, path)).build());
    }

    private static String body(final ResponseData responseData) {
        return new String(InputStreamUtil.getBytes(responseData.getResponseBody()), StandardCharsets.UTF_8);
    }

    private static String url(final Server server, final String path) {
        return "http://[::1]:" + ((ServerConnector) server.getConnectors()[0]).getLocalPort() + path;
    }

    private static PlaywrightClient newClient() {
        final MimeTypeHelper mimeTypeHelper = new MimeTypeHelperImpl();
        final PlaywrightClient client = new PlaywrightClient() {
            @Override
            protected Optional<MimeTypeHelper> getMimeTypeHelper() {
                return Optional.ofNullable(mimeTypeHelper);
            }
        };
        final Map<String, Object> paramMap = new HashMap<>();
        paramMap.put("navigationTimeout", 10000L);
        paramMap.put("renderedStateTimeout", 5000L);
        client.setInitParameterMap(paramMap);
        client.setLaunchOptions(new BrowserType.LaunchOptions().setHeadless(true));
        client.setCloseTimeout(5);
        client.setDownloadTimeout(1);
        return client;
    }

    private static Server startServer(final AtomicInteger requests) throws Exception {
        final Server server = new Server();
        server.addConnector(new ServerConnector(server));
        server.setHandler(new Handler.Abstract() {
            @Override
            public boolean handle(final Request request, final Response response, final Callback callback) throws Exception {
                requests.incrementAndGet();
                final String path = request.getHttpURI().getPath();
                final String head = "/refresh".equals(path) ? "<meta http-equiv=\"refresh\" content=\"0\">" : "";
                final String script = switch (path) {
                case "/reload" -> "location.reload();";
                case "/loop-a" -> "location.replace('/loop-b');";
                case "/loop-b" -> "location.replace('/loop-a');";
                case "/cookie-check" -> "if (!document.cookie) { document.cookie = 'checked=1'; location.reload(); }";
                default -> "";
                };
                response.setStatus(200);
                response.getHeaders().put(HttpHeader.CONTENT_TYPE, "text/html;charset=UTF-8");
                Content.Sink.write(response, true,
                        "<html><head>" + head + "</head><body>CONTENT<script>" + script + "</script></body></html>", callback);
                return true;
            }
        });
        server.start();
        return server;
    }
}
