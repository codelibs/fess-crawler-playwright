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

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;

import org.codelibs.fess.crawler.builder.RequestDataBuilder;
import org.codelibs.fess.crawler.entity.ResponseData;
import org.codelibs.fess.crawler.helper.MimeTypeHelper;
import org.codelibs.fess.crawler.helper.impl.MimeTypeHelperImpl;
import org.dbflute.utflute.core.PlainTestCase;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.util.Callback;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.microsoft.playwright.BrowserType.LaunchOptions;

/**
 * Tests that a response without a usable charset declaration reaches the crawler undamaged.
 *
 * <p>For a text resource the browser does not hand over the bytes it received but its own decoding of
 * them, re-encoded as UTF-8, and it decodes an HTML page that declares nothing with a locale
 * dependent fallback. Each crawl here also counts the requests the server saw: undoing the damage
 * must not cost the crawled site a second one.</p>
 */
public class PlaywrightClientEncodingTest extends PlainTestCase {

    private static final String JAPANESE = "これは日本語の本文です。表示確認。";

    /** Latin text, whose re-decoded form and received form are both valid UTF-8. */
    private static final String LATIN = "café déjà vu";

    private static final Charset WINDOWS_31J = Charset.forName("windows-31j");

    private static class Crawled {
        ResponseData responseData;
        byte[] body;
        int requests;
    }

    private static PlaywrightClient newClient() {
        final MimeTypeHelper mimeTypeHelper = new MimeTypeHelperImpl();
        final PlaywrightClient client = new PlaywrightClient() {
            @Override
            protected Optional<MimeTypeHelper> getMimeTypeHelper() {
                return Optional.ofNullable(mimeTypeHelper);
            }
        };
        client.setLaunchOptions(new LaunchOptions().setHeadless(true));
        client.setCloseTimeout(5);
        client.setDownloadTimeout(10);
        return client;
    }

    private static Crawled crawl(final String path, final String contentType, final byte[] body, final boolean gzip) throws Exception {
        return crawl(path, contentType, body, gzip, new LaunchOptions().setHeadless(true));
    }

    private static Crawled crawl(final String path, final String contentType, final byte[] body, final boolean gzip,
            final LaunchOptions launchOptions) throws Exception {
        final AtomicInteger requests = new AtomicInteger();
        final byte[] sent = gzip ? gzip(body) : body;
        final Server server = new Server();
        final ServerConnector connector = new ServerConnector(server);
        server.addConnector(connector);
        server.setHandler(new Handler.Abstract() {
            @Override
            public boolean handle(final Request request, final Response response, final Callback callback) throws Exception {
                final String requested = request.getHttpURI().getPath();
                if ("/favicon.ico".equals(requested)) {
                    Response.writeError(request, response, callback, 404);
                    return true;
                }
                requests.incrementAndGet();
                response.setStatus(200);
                response.getHeaders().put(HttpHeader.CONTENT_TYPE, contentType);
                if (gzip) {
                    response.getHeaders().put(HttpHeader.CONTENT_ENCODING, "gzip");
                }
                response.write(true, ByteBuffer.wrap(sent), callback);
                return true;
            }
        });
        server.start();
        final PlaywrightClient client = newClient();
        client.setLaunchOptions(launchOptions);
        try {
            client.init();
            final Crawled crawled = new Crawled();
            crawled.responseData = client
                    .execute(RequestDataBuilder.newRequestData().get().url("http://localhost:" + connector.getLocalPort() + path).build());
            try (final InputStream in = crawled.responseData.getResponseBody()) {
                crawled.body = in.readAllBytes();
            }
            crawled.requests = requests.get();
            return crawled;
        } finally {
            client.close();
            server.stop();
        }
    }

    private static byte[] gzip(final byte[] bytes) throws Exception {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (final GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(bytes);
        }
        return out.toByteArray();
    }

    private void assertReceivedBytes(final String path, final String contentType, final byte[] body) throws Exception {
        assertReceivedBytes(path, contentType, body, false);
    }

    private void assertReceivedBytes(final String path, final String contentType, final byte[] body, final boolean gzip) throws Exception {
        final Crawled crawled = crawl(path, contentType, body, gzip);
        assertEquals(hex(body), hex(crawled.body));
        assertEquals(Long.valueOf(body.length), Long.valueOf(crawled.responseData.getContentLength()));
        assertEquals(1, crawled.requests);
    }

    private static String hex(final byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }

    @Test
    @Timeout(120)
    public void test_textWithoutCharset_utf8() throws Exception {
        assertReceivedBytes("/a.txt", "text/plain", JAPANESE.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @Timeout(120)
    public void test_textWithoutCharset_shiftJis() throws Exception {
        assertReceivedBytes("/a.txt", "text/plain", JAPANESE.getBytes(WINDOWS_31J));
    }

    /** Every byte value, including the five that windows-1252 leaves undefined. */
    @Test
    @Timeout(120)
    public void test_textWithoutCharset_allByteValues() throws Exception {
        final byte[] body = new byte[225];
        body[0] = 'A';
        for (int i = 1; i < body.length; i++) {
            body[i] = (byte) (i + 31);
        }
        assertReceivedBytes("/a.txt", "text/plain", body);
    }

    /** The length the server declares is the compressed one, so it cannot be what the body is checked against. */
    @Test
    @Timeout(120)
    public void test_textWithoutCharset_compressed() throws Exception {
        assertReceivedBytes("/a.txt", "text/plain", JAPANESE.repeat(50).getBytes(StandardCharsets.UTF_8), true);
    }

    @Test
    @Timeout(120)
    public void test_textWithoutCharset_redirected() throws Exception {
        final byte[] body = JAPANESE.getBytes(StandardCharsets.UTF_8);
        final Crawled crawled = crawlRedirected(body);
        assertEquals(hex(body), hex(crawled.body));
        // the redirect and its target, once each
        assertEquals(2, crawled.requests);
    }

    private static Crawled crawlRedirected(final byte[] body) throws Exception {
        final AtomicInteger requests = new AtomicInteger();
        final Server server = new Server();
        final ServerConnector connector = new ServerConnector(server);
        server.addConnector(connector);
        server.setHandler(new Handler.Abstract() {
            @Override
            public boolean handle(final Request request, final Response response, final Callback callback) throws Exception {
                final String requested = request.getHttpURI().getPath();
                if ("/favicon.ico".equals(requested)) {
                    Response.writeError(request, response, callback, 404);
                    return true;
                }
                requests.incrementAndGet();
                if ("/moved".equals(requested)) {
                    // another origin than the one that was requested
                    response.setStatus(302);
                    response.getHeaders().put(HttpHeader.LOCATION, "http://127.0.0.1:" + connector.getLocalPort() + "/a.txt");
                    callback.succeeded();
                    return true;
                }
                response.setStatus(200);
                response.getHeaders().put(HttpHeader.CONTENT_TYPE, "text/plain");
                response.write(true, ByteBuffer.wrap(body), callback);
                return true;
            }
        });
        server.start();
        final PlaywrightClient client = newClient();
        try {
            client.init();
            final Crawled crawled = new Crawled();
            crawled.responseData = client.execute(
                    RequestDataBuilder.newRequestData().get().url("http://localhost:" + connector.getLocalPort() + "/moved").build());
            try (final InputStream in = crawled.responseData.getResponseBody()) {
                crawled.body = in.readAllBytes();
            }
            crawled.requests = requests.get();
            return crawled;
        } finally {
            client.close();
            server.stop();
        }
    }

    @Test
    @Timeout(120)
    public void test_xmlDeclaringShiftJis() throws Exception {
        final String xml = "<?xml version=\"1.0\" encoding=\"Shift_JIS\"?><r><t>" + JAPANESE + "</t></r>";
        assertReceivedBytes("/a.xml", "application/xml", xml.getBytes(WINDOWS_31J));
    }

    @Test
    @Timeout(120)
    public void test_xmlDeclaringShiftJis_headerCharset() throws Exception {
        final String xml = "<?xml version=\"1.0\" encoding=\"Shift_JIS\"?><r><t>" + JAPANESE + "</t></r>";
        assertReceivedBytes("/a.xml", "text/xml; charset=Shift_JIS", xml.getBytes(WINDOWS_31J));
    }

    /** A feed type the browser decodes as plain text, so it does not even apply the declaration. */
    @Test
    @Timeout(120)
    public void test_rssDeclaringShiftJis() throws Exception {
        final String xml = "<?xml version=\"1.0\" encoding=\"Shift_JIS\"?><rss><channel><title>" + JAPANESE + "</title></channel></rss>";
        assertReceivedBytes("/a.rss", "application/rss+xml", xml.getBytes(WINDOWS_31J));
    }

    /** Handed over as received, although it could also be read as the re-decoding of shorter bytes. */
    @Test
    @Timeout(120)
    public void test_receivedBytesAreKept() throws Exception {
        assertReceivedBytes("/a.json", "application/json", ("{\"t\":\"" + LATIN + "\"}").getBytes(StandardCharsets.UTF_8));
    }

    /** The browser drops the byte order mark, which leaves a body that is not the received one nor its re-decoding. */
    @Test
    @Timeout(120)
    public void test_textWithByteOrderMarkIsNotReinterpreted() throws Exception {
        final Crawled crawled = crawl("/a.txt", "text/plain", ("﻿" + LATIN).getBytes(StandardCharsets.UTF_8), false);
        assertEquals(LATIN, new String(crawled.body, StandardCharsets.UTF_8));
    }

    @Test
    @Timeout(120)
    public void test_htmlWithoutCharset_utf8() throws Exception {
        assertHtmlText(JAPANESE, StandardCharsets.UTF_8);
        assertHtmlText("Les élèves ont été reçus à l'école", StandardCharsets.UTF_8);
    }

    /** Making UTF-8 the fallback must not take the browser's detection of legacy encodings away. */
    @Test
    @Timeout(120)
    public void test_htmlWithoutCharset_legacyIsStillDetected() throws Exception {
        assertHtmlText(JAPANESE, WINDOWS_31J);
        assertHtmlText(JAPANESE, Charset.forName("EUC-JP"));
        assertHtmlText("Über die Straße für schöne Grüße", Charset.forName("windows-1252"));
    }

    private void assertHtmlText(final String text, final Charset charset) throws Exception {
        final String html = "<html><head><title>t</title></head><body><p>" + text + "</p></body></html>";
        final Crawled crawled = crawl("/a.html", "text/html", html.getBytes(charset), false);
        final String stored = new String(crawled.body, crawled.responseData.getCharSet());
        assertEquals(text, stored.substring(stored.indexOf("<p>") + 3, stored.indexOf("</p>")));
        assertEquals(1, crawled.requests);
    }

    @Test
    public void test_getEffectiveLaunchOptions_chromium() {
        final PlaywrightClient client = new PlaywrightClient();
        final LaunchOptions configured = new LaunchOptions().setHeadless(true).setArgs(List.of("--no-sandbox"));
        client.setLaunchOptions(configured);

        final LaunchOptions effective = client.getEffectiveLaunchOptions();

        assertEquals(List.of("--no-sandbox", "--blink-settings=defaultTextEncodingName=UTF-8"), effective.args);
        assertEquals(Boolean.TRUE, effective.headless);
        // the configured object may be shared with a client of another browser
        assertEquals(List.of("--no-sandbox"), configured.args);
    }

    @Test
    public void test_getEffectiveLaunchOptions_noLaunchOptions() {
        assertEquals(List.of("--blink-settings=defaultTextEncodingName=UTF-8"), new PlaywrightClient().getEffectiveLaunchOptions().args);
    }

    /** An operator who names the fallback encoding keeps it. */
    @Test
    public void test_getEffectiveLaunchOptions_configuredDefaultEncoding() {
        final PlaywrightClient client = new PlaywrightClient();
        client.setLaunchOptions(new LaunchOptions().setArgs(List.of("--blink-settings=defaultTextEncodingName=windows-1252")));

        assertEquals(List.of("--blink-settings=defaultTextEncodingName=windows-1252"), client.getEffectiveLaunchOptions().args);
    }

    /** Chromium honours only the last such switch, so the fallback has to join the one that is configured. */
    @Test
    public void test_getEffectiveLaunchOptions_otherBlinkSettings() {
        final PlaywrightClient client = new PlaywrightClient();
        final LaunchOptions configured = new LaunchOptions().setArgs(List.of("--blink-settings=imagesEnabled=false", "--no-sandbox"));
        client.setLaunchOptions(configured);

        assertEquals(List.of("--blink-settings=imagesEnabled=false,defaultTextEncodingName=UTF-8", "--no-sandbox"),
                client.getEffectiveLaunchOptions().args);
        assertEquals(List.of("--blink-settings=imagesEnabled=false", "--no-sandbox"), configured.args);
    }

    /** The merged switch is one the browser accepts. */
    @Test
    @Timeout(120)
    public void test_htmlWithoutCharset_otherBlinkSettings() throws Exception {
        final String html = "<html><head><title>t</title></head><body><p>" + JAPANESE + "</p></body></html>";
        final Crawled crawled = crawl("/a.html", "text/html", html.getBytes(StandardCharsets.UTF_8), false,
                new LaunchOptions().setHeadless(true).setArgs(List.of("--blink-settings=imagesEnabled=false")));

        assertTrue(new String(crawled.body, crawled.responseData.getCharSet()).contains("<p>" + JAPANESE + "</p>"));
    }

    /** A type the browser never re-decodes is not even decoded here, so no page is asked about it. */
    @Test
    public void test_restoreResponseBody_binaryTypeIsLeftAlone() {
        final byte[] body = LATIN.getBytes(StandardCharsets.UTF_8);

        assertTrue(body == new PlaywrightClient().restoreResponseBody(null, "application/octet-stream", body));
    }

    @Test
    public void test_getEffectiveLaunchOptions_otherBrowser() {
        final PlaywrightClient client = new PlaywrightClient();
        client.setBrowserName("firefox");
        final LaunchOptions configured = new LaunchOptions().setHeadless(true);
        client.setLaunchOptions(configured);

        assertTrue(configured == client.getEffectiveLaunchOptions());
    }
}
