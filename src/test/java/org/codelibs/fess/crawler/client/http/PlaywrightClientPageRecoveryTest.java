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

import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.PlaywrightException;

/**
 * A page that a request has left unusable must not take the following requests with it.
 */
public class PlaywrightClientPageRecoveryTest extends PlainTestCase {

    private static final boolean HEADLESS = true;

    @Test
    @Timeout(60)
    public void test_execute_afterRendererCrash() throws Exception {
        final Server server = startServer();
        final PlaywrightClient client = newClient(false);
        try {
            client.init();
            try {
                client.execute(RequestDataBuilder.newRequestData().get().url("chrome://crash").build());
                fail();
            } catch (final CrawlingAccessException | PlaywrightException e) {
                // the renderer is gone
            }

            assertContent(client, server, "/page");
            assertEquals(1, client.worker.getValue3().pages().size());
        } finally {
            client.close();
            server.stop();
        }
    }

    @Test
    @Timeout(90)
    public void test_execute_afterReloadLoop() throws Exception {
        assertNextRequestSucceeds("/reload");
    }

    @Test
    @Timeout(90)
    public void test_execute_afterRedirectLoop() throws Exception {
        assertNextRequestSucceeds("/loop-a");
    }

    @Test
    @Timeout(60)
    public void test_execute_sharedWorkerKeepsSharingAfterRendererCrash() throws Exception {
        final Server server = startServer();
        final AtomicInteger secondPages = new AtomicInteger();
        final PlaywrightClient first = newClient(true);
        final PlaywrightClient second = newClient(true, secondPages);
        try {
            first.init();
            second.init();
            try {
                second.execute(RequestDataBuilder.newRequestData().get().url("chrome://crash").build());
                fail();
            } catch (final CrawlingAccessException | PlaywrightException e) {
                // the renderer is gone
            }

            assertContent(second, server, "/page");
            assertContent(first, server, "/page");
            // The page of the shared worker is set up by the client that created the worker, which is the
            // first one, or a client of a test running alongside: never the one whose request failed.
            assertEquals(0, secondPages.get());
        } finally {
            first.close();
            second.close();
            server.stop();
        }
    }

    @Test
    @Timeout(60)
    public void test_execute_downloadStartedByScript() throws Exception {
        assertDownloaded("/script-download");
    }

    @Test
    @Timeout(60)
    public void test_execute_downloadStartedByMetaRefresh() throws Exception {
        assertDownloaded("/meta-download");
    }

    private void assertDownloaded(final String pagePath) throws Exception {
        final Server server = startServer();
        final PlaywrightClient client = newClient(false);
        try {
            client.init();
            try (ResponseData responseData = client.execute(RequestDataBuilder.newRequestData().get().url(url(server, pagePath)).build())) {
                assertEquals(url(server, "/file"), responseData.getUrl());
                assertEquals("FILE CONTENT", new String(InputStreamUtil.getBytes(responseData.getResponseBody()), StandardCharsets.UTF_8));
            }
            assertContent(client, server, "/page");
        } finally {
            client.close();
            server.stop();
        }
    }

    private void assertNextRequestSucceeds(final String loopPath) throws Exception {
        final Server server = startServer();
        final PlaywrightClient client = newClient(false);
        try {
            client.init();
            try (ResponseData responseData = client.execute(RequestDataBuilder.newRequestData().get().url(url(server, loopPath)).build())) {
                log("The looping page was returned: " + responseData.getUrl());
            } catch (final CrawlingAccessException | PlaywrightException e) {
                log("The looping page failed: " + e.getMessage());
            }

            for (int i = 0; i < 3; i++) {
                assertContent(client, server, "/page");
            }
        } finally {
            client.close();
            server.stop();
        }
    }

    private void assertContent(final PlaywrightClient client, final Server server, final String path) throws Exception {
        try (ResponseData responseData = client.execute(RequestDataBuilder.newRequestData().get().url(url(server, path)).build())) {
            assertEquals(url(server, path), responseData.getUrl());
            assertContains(new String(InputStreamUtil.getBytes(responseData.getResponseBody()), StandardCharsets.UTF_8), "CONTENT");
        }
    }

    private static String url(final Server server, final String path) {
        return "http://[::1]:" + ((ServerConnector) server.getConnectors()[0]).getLocalPort() + path;
    }

    private static PlaywrightClient newClient(final boolean shared) {
        return newClient(shared, new AtomicInteger());
    }

    private static PlaywrightClient newClient(final boolean shared, final AtomicInteger createdPages) {
        final MimeTypeHelper mimeTypeHelper = new MimeTypeHelperImpl();
        final PlaywrightClient client = new PlaywrightClient() {
            @Override
            protected Page createPage(final BrowserContext browserContext) {
                createdPages.incrementAndGet();
                return super.createPage(browserContext);
            }

            @Override
            protected Optional<MimeTypeHelper> getMimeTypeHelper() {
                return Optional.ofNullable(mimeTypeHelper);
            }
        };
        final Map<String, Object> paramMap = new HashMap<>();
        paramMap.put("sharedClient", shared);
        paramMap.put("navigationTimeout", 10000L);
        paramMap.put("renderedStateTimeout", 2000L);
        client.setInitParameterMap(paramMap);
        client.setLaunchOptions(new BrowserType.LaunchOptions().setHeadless(HEADLESS));
        client.setCloseTimeout(5);
        client.setDownloadTimeout(1);
        return client;
    }

    private static Server startServer() throws Exception {
        final Server server = new Server();
        server.addConnector(new ServerConnector(server));
        server.setHandler(new Handler.Abstract() {
            @Override
            public boolean handle(final Request request, final Response response, final Callback callback) throws Exception {
                if ("/file".equals(request.getHttpURI().getPath())) {
                    response.setStatus(200);
                    response.getHeaders().put(HttpHeader.CONTENT_TYPE, "text/plain");
                    response.getHeaders().put(HttpHeader.CONTENT_DISPOSITION, "attachment; filename=\"file.txt\"");
                    Content.Sink.write(response, true, "FILE CONTENT", callback);
                    return true;
                }
                final String script = switch (request.getHttpURI().getPath()) {
                // after the load event, but before the network has been idle for long enough
                case "/script-download" -> "setTimeout(function() { location.href = '/file'; }, 100);";
                case "/meta-download" -> "var m = document.createElement('meta'); m.httpEquiv = 'refresh';"
                        + " m.content = '0;url=/file'; document.head.appendChild(m);";
                case "/reload" -> "location.reload();";
                case "/loop-a" -> "location.replace('/loop-b');";
                case "/loop-b" -> "location.replace('/loop-a');";
                default -> "";
                };
                response.setStatus(200);
                response.getHeaders().put(HttpHeader.CONTENT_TYPE, "text/html;charset=UTF-8");
                Content.Sink.write(response, true, "<html><body>CONTENT<script>" + script + "</script></body></html>", callback);
                return true;
            }
        });
        server.start();
        return server;
    }
}
