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
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;

import org.codelibs.fess.crawler.builder.RequestDataBuilder;
import org.codelibs.fess.crawler.client.AbstractCrawlerClient;
import org.codelibs.fess.crawler.container.CrawlerContainer;
import org.codelibs.fess.crawler.entity.ResponseData;
import org.codelibs.fess.crawler.exception.MaxLengthExceededException;
import org.codelibs.fess.crawler.helper.ContentLengthHelper;
import org.codelibs.fess.crawler.helper.MimeTypeHelper;
import org.codelibs.fess.crawler.helper.impl.MimeTypeHelperImpl;
import org.dbflute.utflute.core.PlainTestCase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.microsoft.playwright.BrowserType;
import com.sun.net.httpserver.HttpServer;

/**
 * The maximum content length of each MIME type, which the HTTP clients take from the ContentLengthHelper and
 * {@link PlaywrightClient} applies the same way: to the declared length before the content is read, and to the
 * length of the content once its type is known.
 */
public class PlaywrightClientContentLengthLimitTest extends PlainTestCase {

    private static final int DEFAULT_LIMIT = 2000;

    private static final int HTML_LIMIT = 300;

    private static final int PDF_LIMIT = 5000;

    private static ContentLengthHelper newContentLengthHelper() {
        final ContentLengthHelper helper = new ContentLengthHelper();
        helper.setDefaultMaxLength(DEFAULT_LIMIT);
        helper.addMaxLength("text/html", HTML_LIMIT);
        helper.addMaxLength("application/pdf", PDF_LIMIT);
        return helper;
    }

    private static PlaywrightClient newClient(final ContentLengthHelper contentLengthHelper) {
        final MimeTypeHelper mimeTypeHelper = new MimeTypeHelperImpl();
        final PlaywrightClient client = new PlaywrightClient() {
            @Override
            protected Optional<MimeTypeHelper> getMimeTypeHelper() {
                return Optional.ofNullable(mimeTypeHelper);
            }

            @Override
            protected Optional<ContentLengthHelper> getContentLengthHelper() {
                return Optional.ofNullable(contentLengthHelper);
            }
        };
        client.setLaunchOptions(new BrowserType.LaunchOptions().setHeadless(true));
        client.setCloseTimeout(5);
        return client;
    }

    private static String html(final int length) {
        final StringBuilder html = new StringBuilder("<html><body>");
        while (html.length() < length - "</body></html>".length()) {
            html.append('x');
        }
        return html.append("</body></html>").toString();
    }

    private static byte[] pdf(final int length) {
        final byte[] bytes = new byte[length];
        Arrays.fill(bytes, (byte) ' ');
        final byte[] header = "%PDF-1.4\n".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(header, 0, bytes, 0, header.length);
        return bytes;
    }

    private static HttpServer startServer() throws IOException {
        final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            final String path = exchange.getRequestURI().getPath();
            String contentType = "text/html; charset=UTF-8";
            byte[] body = html(600).getBytes(StandardCharsets.UTF_8);
            long length = body.length;
            if ("/chunked.html".equals(path)) {
                length = 0;
            } else if ("/small.html".equals(path)) {
                body = html(200).getBytes(StandardCharsets.UTF_8);
                length = body.length;
            } else if ("/text.txt".equals(path)) {
                contentType = "text/plain; charset=UTF-8";
                body = "x".repeat(600).getBytes(StandardCharsets.UTF_8);
                length = body.length;
            } else if ("/report.pdf".equals(path)) {
                // the response does not tell the type, which is that of the bytes
                contentType = "application/octet-stream";
                exchange.getResponseHeaders().add("Content-Disposition", "attachment; filename=\"report.pdf\"");
                body = pdf(3000);
                length = body.length;
            } else if ("/data.bin".equals(path)) {
                contentType = "application/octet-stream";
                exchange.getResponseHeaders().add("Content-Disposition", "attachment; filename=\"data.bin\"");
                body = new byte[3000];
                Arrays.fill(body, (byte) 1);
                length = body.length;
            }
            exchange.getResponseHeaders().add("Content-Type", contentType);
            exchange.sendResponseHeaders(200, length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        return server;
    }

    private static ResponseData execute(final PlaywrightClient client, final HttpServer server, final String path) {
        return client
                .execute(RequestDataBuilder.newRequestData().get().url("http://127.0.0.1:" + server.getAddress().getPort() + path).build());
    }

    private void assertSkipped(final PlaywrightClient client, final HttpServer server, final String path, final long minLength)
            throws Exception {
        try (ResponseData responseData = execute(client, server, path)) {
            assertEquals(path + " over=true", path + " over=" + responseData.isOverMaxContentLength());
            assertTrue(responseData.getContentLength() >= minLength);
            assertEquals(0, responseData.getResponseBody().readAllBytes().length);
        }
    }

    private void assertRead(final PlaywrightClient client, final HttpServer server, final String path) throws Exception {
        try (ResponseData responseData = execute(client, server, path)) {
            assertEquals(path + " over=false", path + " over=" + responseData.isOverMaxContentLength());
            assertTrue(responseData.getResponseBody().readAllBytes().length > 0);
        }
    }

    /** A page over the limit of its own type is returned without its content, though it is under the default. */
    @Test
    @Timeout(120)
    public void test_execute_skipPageOverLimitOfItsType() throws Exception {
        final HttpServer server = startServer();
        try (PlaywrightClient client = newClient(newContentLengthHelper())) {
            client.setInitParameterMap(Map.of(AbstractCrawlerClient.SKIP_CONTENT_OVER_MAX_LENGTH, "true"));
            // declared, and not declared
            assertSkipped(client, server, "/page.html", 600);
            assertSkipped(client, server, "/chunked.html", HTML_LIMIT + 1);
            // the same size, but of a type that has no limit of its own
            assertRead(client, server, "/text.txt");
            // under the limit of its type
            assertRead(client, server, "/small.html");
        } finally {
            server.stop(0);
        }
    }

    /** Without skipContentOverMaxLength, a page over the limit of its type is rejected. */
    @Test
    @Timeout(120)
    public void test_execute_rejectPageOverLimitOfItsType() throws Exception {
        final HttpServer server = startServer();
        try (PlaywrightClient client = newClient(newContentLengthHelper())) {
            for (final String path : new String[] { "/page.html", "/chunked.html" }) {
                try {
                    execute(client, server, path).close();
                    fail();
                } catch (final MaxLengthExceededException e) {
                    assertTrue(e.getMessage().contains(path));
                }
            }
            assertRead(client, server, "/text.txt");
        } finally {
            server.stop(0);
        }
    }

    /**
     * A download is measured against the limit of the type of its bytes: the response says
     * application/octet-stream, and the limit of that type is the default.
     */
    @Test
    @Timeout(120)
    public void test_execute_downloadOfSniffedType() throws Exception {
        final HttpServer server = startServer();
        try (PlaywrightClient client = newClient(newContentLengthHelper())) {
            client.setInitParameterMap(Map.of(AbstractCrawlerClient.SKIP_CONTENT_OVER_MAX_LENGTH, "true"));
            // 3000 bytes: over the default, under the limit of application/pdf
            try (ResponseData responseData = execute(client, server, "/report.pdf")) {
                assertEquals("application/pdf", responseData.getMimeType());
                assertFalse(responseData.isOverMaxContentLength());
                assertEquals(3000, responseData.getResponseBody().readAllBytes().length);
            }
            // 3000 bytes of no type in particular
            assertSkipped(client, server, "/data.bin", 3000);
        } finally {
            server.stop(0);
        }
    }

    /** Without skipContentOverMaxLength, a download over the limit of its type is rejected. */
    @Test
    @Timeout(120)
    public void test_execute_rejectDownloadOverLimitOfItsType() throws Exception {
        final HttpServer server = startServer();
        try (PlaywrightClient client = newClient(newContentLengthHelper())) {
            try {
                execute(client, server, "/data.bin").close();
                fail();
            } catch (final MaxLengthExceededException e) {
                assertTrue(e.getMessage().contains("/data.bin"));
            }
            assertRead(client, server, "/report.pdf");
        } finally {
            server.stop(0);
        }
    }

    /** A client without a ContentLengthHelper has no limit but maxContentLength. */
    @Test
    @Timeout(120)
    public void test_execute_withoutContentLengthHelper() throws Exception {
        final HttpServer server = startServer();
        try (PlaywrightClient client = newClient(null)) {
            assertRead(client, server, "/page.html");
            assertRead(client, server, "/data.bin");
        } finally {
            server.stop(0);
        }
    }

    /** The limit is the smaller of maxContentLength and the one of the type; a type not known yet gets the largest. */
    @Test
    public void test_getContentLengthLimit() {
        final PlaywrightClient client = newClient(newContentLengthHelper());
        assertEquals((long) HTML_LIMIT, client.getContentLengthLimit("text/html"));
        assertEquals((long) PDF_LIMIT, client.getContentLengthLimit("application/pdf"));
        assertEquals((long) DEFAULT_LIMIT, client.getContentLengthLimit("text/plain"));
        // the type that turns out to apply may be any of them
        assertEquals((long) PDF_LIMIT, client.getContentLengthLimit(null));
        assertEquals((long) PDF_LIMIT, client.getContentLengthLimit(""));

        client.setMaxContentLength(1000L);
        assertEquals((long) HTML_LIMIT, client.getContentLengthLimit("text/html"));
        assertEquals(1000L, client.getContentLengthLimit("application/pdf"));
        assertEquals(1000L, client.getContentLengthLimit(null));

        final PlaywrightClient withoutHelper = newClient(null);
        assertEquals(Long.MAX_VALUE, withoutHelper.getContentLengthLimit("text/html"));
        withoutHelper.setMaxContentLength(1000L);
        assertEquals(1000L, withoutHelper.getContentLengthLimit("text/html"));
    }

    /** The helper is the one the container has under the name the HTTP clients get theirs by. */
    @Test
    public void test_getContentLengthHelper_fromContainer() {
        final ContentLengthHelper contentLengthHelper = newContentLengthHelper();
        final PlaywrightClient client = new PlaywrightClient();
        // built directly, so there is no container to ask
        assertTrue(client.getContentLengthHelper().isEmpty());
        assertEquals(Long.MAX_VALUE, client.getContentLengthLimit("text/html"));

        client.crawlerContainer = new CrawlerContainer() {
            @SuppressWarnings("unchecked")
            @Override
            public <T> T getComponent(final String name) {
                return "contentLengthHelper".equals(name) ? (T) contentLengthHelper : null;
            }

            @Override
            public void destroy() {
            }

            @Override
            public boolean available() {
                return true;
            }
        };
        assertTrue(contentLengthHelper == client.getContentLengthHelper().get());
        assertEquals((long) HTML_LIMIT, client.getContentLengthLimit("text/html"));
    }

    /** A type that says nothing about the content, as application/octet-stream does, is not one to apply a limit by. */
    @Test
    public void test_getDeclaredMimeType() {
        final PlaywrightClient client = newClient(null);
        assertEquals("text/html", client.getDeclaredMimeType(Map.of("content-type", "text/html; charset=UTF-8")));
        assertEquals("application/pdf", client.getDeclaredMimeType(Map.of("content-type", " application/pdf ")));
        assertNull(client.getDeclaredMimeType(Map.of("content-type", "application/octet-stream")));
        assertNull(client.getDeclaredMimeType(Map.of("content-type", "Application/Octet-Stream; charset=UTF-8")));
        assertNull(client.getDeclaredMimeType(Map.of("content-type", "")));
        assertNull(client.getDeclaredMimeType(Map.of()));
    }
}
