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

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.regex.Pattern;

import org.codelibs.core.misc.Pair;

import org.codelibs.fess.crawler.builder.RequestDataBuilder;
import org.codelibs.fess.crawler.entity.ResponseData;
import org.codelibs.fess.crawler.extractor.impl.TikaExtractor;
import org.codelibs.fess.crawler.helper.MimeTypeHelper;
import org.codelibs.fess.crawler.helper.impl.MimeTypeHelperImpl;
import org.codelibs.fess.crawler.transformer.impl.HtmlTransformer;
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

import com.microsoft.playwright.BrowserType;

/**
 * Tests that the bytes {@link PlaywrightClient} stores can be read back with the charset the
 * downstream HTML transformer will pick for them.
 *
 * <p>The client serialises the DOM and encodes it itself, and the transformer downstream then
 * re-reads a charset declaration out of those bytes and overrides the response's charset with it.
 * Nothing reconciles the two, so these tests do what the crawler does: run the real
 * {@link HtmlTransformer#updateCharset(ResponseData)} over the response this client produced, and
 * decode the stored bytes with whatever charset that left behind. Asserting on the recovered
 * Japanese text - rather than on the charset name - is what makes a disagreement visible.</p>
 */
public class PlaywrightClientCharsetTest extends PlainTestCase {

    private static final boolean HEADLESS = true;

    /** Text that is representable in every charset these tests use, and mangled by decoding with the wrong one. */
    private static final String JAPANESE = "日本語のテキストです";

    private static final String SHIFT_JIS_META = "<meta http-equiv=\"Content-Type\" content=\"text/html; charset=Shift_JIS\">";

    private static final String EUC_JP_META = "<meta http-equiv=\"Content-Type\" content=\"text/html; charset=EUC-JP\">";

    /**
     * Exposes the protected hooks of the transformer this client has to agree with, so these tests
     * pin the real downstream rule rather than a local restatement of it.
     */
    private static class DownstreamTransformer extends HtmlTransformer {
        void update(final ResponseData responseData) {
            updateCharset(responseData);
        }

        String parse(final String content) {
            return parseCharset(content);
        }
    }

    private static PlaywrightClient newClient() {
        final MimeTypeHelper mimeTypeHelper = new MimeTypeHelperImpl();
        final PlaywrightClient client = new PlaywrightClient() {
            @Override
            protected Optional<MimeTypeHelper> getMimeTypeHelper() {
                return Optional.ofNullable(mimeTypeHelper);
            }
        };
        client.setLaunchOptions(new BrowserType.LaunchOptions().setHeadless(HEADLESS));
        client.setCloseTimeout(5);
        return client;
    }

    private static Server startServer(final int port, final String contentType, final byte[] body) throws Exception {
        final Server server = new Server();
        final ServerConnector connector = new ServerConnector(server);
        connector.setPort(port);
        server.addConnector(connector);
        server.setHandler(new Handler.Abstract() {
            @Override
            public boolean handle(final Request request, final Response response, final Callback callback) throws Exception {
                response.setStatus(200);
                response.getHeaders().put(HttpHeader.CONTENT_TYPE, contentType);
                response.write(true, ByteBuffer.wrap(body), callback);
                return true;
            }
        });
        server.start();
        return server;
    }

    private static String html(final String metaTag) {
        return "<html><head>" + metaTag + "<title>" + JAPANESE + "</title></head><body><p>" + JAPANESE + "</p></body></html>";
    }

    /**
     * Pulls the paragraph text out of a decoded document, so a failure reports the mangled text next to
     * the text that was expected rather than just "false".
     *
     * @param html the decoded document
     * @return the paragraph text, or the whole document if it has no paragraph
     */
    private static String paragraphOf(final String html) {
        final int start = html.indexOf("<p>");
        final int end = html.indexOf("</p>");
        return start < 0 || end < start ? html : html.substring(start + "<p>".length(), end);
    }

    private static byte[] readBody(final ResponseData responseData) throws Exception {
        try (final InputStream in = responseData.getResponseBody()) {
            return in.readAllBytes();
        }
    }

    /**
     * Crawls a page and reads the stored bytes back exactly as the crawler would: the downstream
     * transformer decides the charset, and the bytes are decoded with it.
     *
     * @param port the port to serve on
     * @param contentType the {@code Content-Type} header to send
     * @param metaTag the charset declaration to put in the document, or an empty string for none
     * @param bodyCharset the charset the served bytes are actually encoded in
     * @return the paragraph text the crawler would go on to index
     */
    private static String crawlAndDecode(final int port, final String contentType, final String metaTag, final Charset bodyCharset)
            throws Exception {
        return crawlAndDecode(port, contentType, html(metaTag).getBytes(bodyCharset));
    }

    private static String crawlAndDecode(final int port, final String contentType, final byte[] body) throws Exception {
        final Server server = startServer(port, contentType, body);
        final PlaywrightClient client = newClient();
        try {
            client.setDownloadTimeout(10);
            client.init();

            final ResponseData responseData =
                    client.execute(RequestDataBuilder.newRequestData().get().url("http://[::1]:" + port + "/").build());
            new DownstreamTransformer().update(responseData);
            return paragraphOf(new String(readBody(responseData), Charset.forName(responseData.getCharSet())));
        } finally {
            client.close();
            server.stop();
        }
    }

    /**
     * The HTML5 short form, which the transformer downstream reads as readily as the older spelling.
     * The client has to honour it too: storing UTF-8 for a document that declares Shift_JIS this way
     * leaves the transformer decoding those bytes as Shift_JIS.
     */
    @Test
    @Timeout(120)
    public void test_metaCharsetShortForm() throws Exception {
        assertEquals(JAPANESE, crawlAndDecode(7640, "text/html", "<meta charset=\"Shift_JIS\">", Charset.forName("Shift_JIS")));
    }

    /**
     * A declaration the transformer downstream does see, with no charset in the header: the client
     * used to encode with UTF-8 while the transformer read the bytes as Shift_JIS.
     */
    @Test
    @Timeout(120)
    public void test_metaHttpEquivShiftJis_noHeaderCharset() throws Exception {
        assertEquals(JAPANESE, crawlAndDecode(7641, "text/html", SHIFT_JIS_META, Charset.forName("Shift_JIS")));
    }

    /**
     * The same disagreement, with a charset whose bytes differ from Shift_JIS - so this fails even if
     * Shift_JIS happened to survive by accident.
     */
    @Test
    @Timeout(120)
    public void test_metaHttpEquivEucJp_noHeaderCharset() throws Exception {
        assertEquals(JAPANESE, crawlAndDecode(7642, "text/html", EUC_JP_META, Charset.forName("EUC-JP")));
    }

    /**
     * A charset declared only in the header. The client encoded with it, but the transformer
     * downstream finds no declaration in the document and forces UTF-8, so the bytes were read back
     * with the wrong charset.
     */
    @Test
    @Timeout(120)
    public void test_headerCharsetOnly() throws Exception {
        assertEquals(JAPANESE, crawlAndDecode(7643, "text/html; charset=Shift_JIS", "", Charset.forName("Shift_JIS")));
    }

    /**
     * A stale declaration left in a document that is now served as UTF-8. The header wins in the
     * browser, so the text itself is correct, but the transformer downstream only ever sees the stale
     * declaration - so that is the charset the bytes have to be written in.
     */
    @Test
    @Timeout(120)
    public void test_headerCharsetOverriddenByStaleMeta() throws Exception {
        assertEquals(JAPANESE, crawlAndDecode(7644, "text/html; charset=UTF-8", SHIFT_JIS_META, StandardCharsets.UTF_8));
    }

    /**
     * Pins every property of the downstream rule this client mirrors. All of them are read from the
     * transformer itself, so a change to any of them turns this red instead of silently reintroducing
     * the disagreement these tests exist to prevent.
     */
    @Test
    public void test_downstreamContract() {
        final DownstreamTransformer transformer = new DownstreamTransformer();
        // The window PlaywrightClient scans before deciding how to encode.
        assertEquals(2048, transformer.getPreloadSizeForCharset());
        // Both spellings are read, and the value may be quoted either way or left bare.
        assertEquals("Shift_JIS", transformer.parse(SHIFT_JIS_META));
        assertEquals("Shift_JIS", transformer.parse("<meta charset=\"Shift_JIS\">"));
        assertEquals("Shift_JIS", transformer.parse("<meta charset='Shift_JIS'>"));
        assertEquals("Shift_JIS", transformer.parse("<meta charset=Shift_JIS>"));
        // The attributes of the tag may be spread over several lines.
        assertEquals("Shift_JIS", transformer.parse("<meta\n    charset=\"Shift_JIS\">"));
        // The declaration has to sit inside a meta tag, so body text does not count as one.
        assertNull(transformer.parse("<p>Content-Type: text/html; charset=Shift_JIS</p>"));
        // The name has to start an attribute, so a longer attribute name is not a declaration.
        assertNull(transformer.parse("<meta data-charset=\"Shift_JIS\">"));
        // A meta tag the scan window cut in half still declares a charset, on both sides of the rule.
        assertEquals("Shift_JIS", transformer.parse(SHIFT_JIS_META.substring(0, SHIFT_JIS_META.length() - 1)));
    }

    /**
     * A declaration past the scan window is not a declaration. The client must not encode with one the
     * transformer downstream will never reach.
     */
    @Test
    public void test_encodeContent_declarationOutsideWindow() {
        final PlaywrightClient client = new PlaywrightClient();
        final String content = "<html><body>" + "x".repeat(3000) + SHIFT_JIS_META + "<p>" + JAPANESE + "</p></body></html>";

        final Pair<byte[], String> encoded = client.encodeContent(content);

        assertEquals("UTF-8", encoded.getSecond());
        assertEquals(JAPANESE, paragraphOf(new String(encoded.getFirst(), StandardCharsets.UTF_8)));
        assertDownstreamAgrees(encoded);
    }

    /**
     * The same document with the declaration inside the window: the other half of the window
     * assertion above, which fails if the client stops honouring a declaration the transformer can see.
     */
    @Test
    public void test_encodeContent_declarationInsideWindow() {
        final PlaywrightClient client = new PlaywrightClient();
        final String content = "<html><body>" + "x".repeat(1000) + SHIFT_JIS_META + "<p>" + JAPANESE + "</p></body></html>";

        final Pair<byte[], String> encoded = client.encodeContent(content);

        assertEquals("Shift_JIS", encoded.getSecond());
        assertEquals(JAPANESE, paragraphOf(new String(encoded.getFirst(), Charset.forName("Shift_JIS"))));
        assertDownstreamAgrees(encoded);
    }

    /**
     * A declaration in body text is not a declaration. The transformer downstream reads only the ones
     * inside a meta tag, so encoding with this one would write bytes it goes on to read as UTF-8.
     */
    @Test
    public void test_encodeContent_declarationInBodyText() {
        final PlaywrightClient client = new PlaywrightClient();
        final String content = "<html><body><p>Content-Type: text/html; charset=Shift_JIS</p><p>" + JAPANESE + "</p></body></html>";

        final Pair<byte[], String> encoded = client.encodeContent(content);

        assertEquals("UTF-8", encoded.getSecond());
        assertDownstreamAgrees(encoded);
    }

    /**
     * The HTML5 short form, with the browser left out of it. The client honours the declaration
     * because the transformer downstream does, so the bytes round-trip instead of being written as
     * UTF-8 and read back as Shift_JIS.
     */
    @Test
    public void test_encodeContent_html5ShortForm() {
        final PlaywrightClient client = new PlaywrightClient();
        final String content = "<html><head><meta charset=\"Shift_JIS\"></head><body><p>" + JAPANESE + "</p></body></html>";

        final Pair<byte[], String> encoded = client.encodeContent(content);

        assertEquals("Shift_JIS", encoded.getSecond());
        assertEquals(JAPANESE, paragraphOf(new String(encoded.getFirst(), Charset.forName("Shift_JIS"))));
        assertDownstreamAgrees(encoded);
    }

    /**
     * A charset that is not a declaration: the name has to start an attribute, so the transformer
     * downstream reads nothing out of {@code data-charset} and settles on UTF-8. Honouring it here
     * would write bytes it goes on to read the other way.
     */
    @Test
    public void test_encodeContent_charsetInLongerAttributeName() {
        final PlaywrightClient client = new PlaywrightClient();
        final String content = "<html><head><meta data-charset=\"Shift_JIS\"></head><body><p>" + JAPANESE + "</p></body></html>";

        final Pair<byte[], String> encoded = client.encodeContent(content);

        assertEquals("UTF-8", encoded.getSecond());
        assertEquals(JAPANESE, paragraphOf(new String(encoded.getFirst(), StandardCharsets.UTF_8)));
        assertDownstreamAgrees(encoded);
    }

    /**
     * A meta tag whose attributes are spread over several lines. The transformer downstream still
     * finds the declaration in it, which is what the client has to agree with - the rule is matched
     * against raw bytes, not against a parsed document, so the shape of the tag matters on both sides.
     */
    @Test
    public void test_encodeContent_declarationSpanningLines() {
        final PlaywrightClient client = new PlaywrightClient();
        final String content = "<html><head><meta\n    http-equiv=\"Content-Type\"\n    content=\"text/html; charset=Shift_JIS\">"
                + "</head><body><p>" + JAPANESE + "</p></body></html>";

        final Pair<byte[], String> encoded = client.encodeContent(content);

        assertEquals("Shift_JIS", encoded.getSecond());
        assertEquals(JAPANESE, paragraphOf(new String(encoded.getFirst(), Charset.forName("Shift_JIS"))));
        assertDownstreamAgrees(encoded);
    }

    /**
     * A charset name nothing can resolve. The transformer downstream falls back to UTF-8 for it, so the
     * client has to store UTF-8 rather than fail.
     */
    @Test
    public void test_encodeContent_unresolvableCharset() {
        final PlaywrightClient client = new PlaywrightClient();
        final String content = "<html><head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=NOT-A-CHARSET\"></head><body><p>"
                + JAPANESE + "</p></body></html>";

        final Pair<byte[], String> encoded = client.encodeContent(content);

        assertEquals("UTF-8", encoded.getSecond());
        assertEquals(JAPANESE, paragraphOf(new String(encoded.getFirst(), StandardCharsets.UTF_8)));
        assertDownstreamAgrees(encoded);
    }

    /**
     * A page that declares ISO-8859-1 is decoded as windows-1252, so the characters that only the
     * latter has must be written in it.
     */
    @Test
    public void test_encodeContent_iso88591WithWindowsCharacters() {
        assertRoundTrip("ISO-8859-1", "caf\u00e9 \u201cquoted\u201d \u2013 \u20ac10 \u0153uvre");
    }

    /** Characters rendered into a page that declares US-ASCII, which has none of them. */
    @Test
    public void test_encodeContent_usAscii() {
        assertRoundTrip("US-ASCII", "caf\u00e9 \u20ac \u65e5");
    }

    /** The NEC and IBM extension characters, which windows-31j has and Shift_JIS lacks. */
    @Test
    public void test_encodeContent_shiftJisWithWindowsCharacters() {
        assertRoundTrip("Shift_JIS", "\u2460\u2461\u3231\u9ad9\ufa11\uff5e\uff0d\u2225\uffe2\u2162");
    }

    /** Characters that Shift_JIS has and windows-31j does not give back. */
    @Test
    public void test_encodeContent_shiftJisOnlyCharacters() {
        assertRoundTrip("Shift_JIS", "\u2014\u2016\u2212\u301c\u00a5\u203e");
    }

    /** A Hangul syllable of windows-949 that EUC-KR lacks. */
    @Test
    public void test_encodeContent_eucKrExtension() {
        assertRoundTrip("EUC-KR", "\ud55c\uae00 \ub620\ubc29\uac01\ud558");
    }

    /** A Han character of GB18030 that GB2312 lacks. */
    @Test
    public void test_encodeContent_gb2312Extension() {
        assertRoundTrip("GB2312", "\u4e2d\u6587 \u6731\u9555\u57fa");
    }

    /**
     * Characters no charset of the family has are written as numeric character references, one per code
     * point, so a surrogate pair stays one reference.
     */
    @Test
    public void test_encodeContent_unrepresentableCharacters() {
        final PlaywrightClient client = new PlaywrightClient();
        final String content =
                "<html><head><meta charset=\"Shift_JIS\"></head><body><p>" + JAPANESE + "\ud83d\ude00\u2713</p></body></html>";

        final Pair<byte[], String> encoded = client.encodeContent(content);

        assertEquals("Shift_JIS", encoded.getSecond());
        assertEquals(JAPANESE + "&#x1f600;&#x2713;", paragraphOf(new String(encoded.getFirst(), Charset.forName("windows-31j"))));
        assertDownstreamAgrees(encoded);
    }

    /** The bytes served in windows-1252 under an ISO-8859-1 declaration, rendered by the browser. */
    @Test
    @Timeout(120)
    public void test_metaIso88591_windowsCharacters() throws Exception {
        final String text = "caf\u00e9 \u201cquoted\u201d \u20ac10";
        final String page = "<html><head><meta charset=\"ISO-8859-1\"></head><body><p>" + text + "</p></body></html>";
        assertEquals(text, crawlAndDecode(7645, "text/html", page.getBytes(Charset.forName("windows-1252"))));
    }

    /**
     * Encodes a page that declares the charset and shows the text, and asserts the transformer
     * downstream reads the text back.
     */
    private void assertRoundTrip(final String declared, final String text) {
        final PlaywrightClient client = new PlaywrightClient();
        final Pair<byte[], String> encoded =
                client.encodeContent("<html><head><meta charset=\"" + declared + "\"></head><body><p>" + text + "</p></body></html>");

        assertEquals(declared, encoded.getSecond());
        final ResponseData responseData = new ResponseData();
        responseData.setCharSet(encoded.getSecond());
        responseData.setResponseBody(encoded.getFirst());
        new DownstreamTransformer().update(responseData);
        final String decoded = paragraphOf(new String(encoded.getFirst(), Charset.forName(responseData.getCharSet())));
        // no HTML parser runs here, so resolve the references the way one would
        assertEquals(text,
                Pattern.compile("&#x([0-9a-f]+);").matcher(decoded).replaceAll(m -> Character.toString(Integer.parseInt(m.group(1), 16))));
    }

    /**
     * Asserts the transformer downstream decodes the bytes with the charset the client labelled them with,
     * or with the charset that extends it - the invariant this mirroring exists to hold. A declared
     * Shift_JIS or EUC-JP is decoded as windows-31j or x-eucJP-Open (fess-crawler#243), which read every
     * byte sequence of the declared charset the same way, so the bytes still round-trip.
     *
     * @param encoded the bytes and the charset the client labelled them with
     */
    private void assertDownstreamAgrees(final Pair<byte[], String> encoded) {
        final ResponseData responseData = new ResponseData();
        responseData.setCharSet(encoded.getSecond());
        responseData.setResponseBody(encoded.getFirst());
        new DownstreamTransformer().update(responseData);
        assertEquals(Charset.forName(TikaExtractor.decodeAs(encoded.getSecond())), Charset.forName(responseData.getCharSet()));
    }
}
