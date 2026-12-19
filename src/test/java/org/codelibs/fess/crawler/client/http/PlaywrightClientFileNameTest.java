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
import java.util.Map;
import java.util.Optional;

import org.codelibs.fess.crawler.builder.RequestDataBuilder;
import org.codelibs.fess.crawler.client.AbstractCrawlerClient;
import org.codelibs.fess.crawler.entity.ResponseData;
import org.codelibs.fess.crawler.helper.MimeTypeHelper;
import org.codelibs.fess.crawler.helper.impl.MimeTypeHelperImpl;
import org.dbflute.utflute.core.PlainTestCase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.microsoft.playwright.BrowserType;
import com.sun.net.httpserver.HttpServer;

/**
 * The file name that {@link PlaywrightClient} tells: the browser's for a download, and for a page that of
 * Content-Disposition or else of the URL.
 */
public class PlaywrightClientFileNameTest extends PlainTestCase {

    private static final String JA = "\u65e5\u672c\u8a9e";

    private static PlaywrightClient newClient() {
        final MimeTypeHelper mimeTypeHelper = new MimeTypeHelperImpl();
        final PlaywrightClient client = new PlaywrightClient() {
            @Override
            protected Optional<MimeTypeHelper> getMimeTypeHelper() {
                return Optional.ofNullable(mimeTypeHelper);
            }
        };
        client.setLaunchOptions(new BrowserType.LaunchOptions().setHeadless(true));
        client.setCloseTimeout(5);
        return client;
    }

    private static HttpServer startServer() throws IOException {
        final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            final String path = exchange.getRequestURI().getPath();
            String contentType = "text/html; charset=UTF-8";
            String body = "<html><body>page</body></html>";
            if ("/download".equals(path)) {
                contentType = "application/octet-stream";
                exchange.getResponseHeaders().add("Content-Disposition", "attachment; filename=\"report.pdf\"");
            } else if ("/x/get.php".equals(path)) {
                contentType = "application/octet-stream";
            } else if ("/named".equals(path)) {
                // the server writes one byte per character
                final String header = "inline; filename=\"" + JA + ".html\"";
                exchange.getResponseHeaders()
                        .add("Content-Disposition", new String(header.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1));
            } else if ("/start".equals(path)) {
                exchange.getResponseHeaders().add("Content-Disposition", "inline; filename=page.html");
                body = "<html><body><a id=\"l\" href=\"/x/get.php\" download=\"client.pdf\">x</a>"
                        + "<script>document.getElementById('l').click()</script></body></html>";
            }
            final byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", contentType);
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        return server;
    }

    private static String fileName(final PlaywrightClient client, final HttpServer server, final String path) throws Exception {
        try (ResponseData responseData = client.execute(
                RequestDataBuilder.newRequestData().get().url("http://127.0.0.1:" + server.getAddress().getPort() + path).build())) {
            return responseData.getFileName();
        }
    }

    @Test
    @Timeout(120)
    public void test_execute_download() throws Exception {
        final HttpServer server = startServer();
        try (PlaywrightClient client = newClient()) {
            assertEquals("report.pdf", fileName(client, server, "/download?id=1"));
            // the browser derives it from the URL when the response declares none
            assertEquals("get.php", fileName(client, server, "/x/get.php?id=1"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    @Timeout(120)
    public void test_execute_page() throws Exception {
        final HttpServer server = startServer();
        try (PlaywrightClient client = newClient()) {
            assertEquals("page.html", fileName(client, server, "/docs/page.html?x=1"));
            assertEquals(JA + ".html", fileName(client, server, "/named"));
            assertNull(fileName(client, server, "/dir/"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    @Timeout(120)
    public void test_execute_fileNameEncoding() throws Exception {
        final HttpServer server = startServer();
        try (PlaywrightClient client = newClient()) {
            client.setInitParameterMap(Map.of(AbstractCrawlerClient.FILE_NAME_ENCODING, "Shift_JIS"));
            assertEquals("\u65e5.html", fileName(client, server, "/%93%FA.html"));
        } finally {
            server.stop(0);
        }
    }

    /** A page that starts a download is still the document, so it keeps its own name. */
    @Test
    @Timeout(120)
    public void test_execute_pageThatStartsDownload() throws Exception {
        final HttpServer server = startServer();
        try (PlaywrightClient client = newClient();
                ResponseData responseData = client.execute(RequestDataBuilder.newRequestData()
                        .get()
                        .url("http://127.0.0.1:" + server.getAddress().getPort() + "/start")
                        .build())) {
            assertTrue(responseData.getUrl().endsWith("/start"));
            assertEquals("page.html", responseData.getFileName());
        } finally {
            server.stop(0);
        }
    }
}
