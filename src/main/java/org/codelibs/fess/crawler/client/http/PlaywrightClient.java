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

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.IDN;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.apache.commons.lang3.StringUtils;
import java.time.Instant;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.codelibs.core.io.CloseableUtil;
import org.codelibs.core.lang.StringUtil;
import org.codelibs.core.misc.Pair;
import org.codelibs.core.misc.Tuple4;
import org.codelibs.core.stream.StreamUtil;
import org.codelibs.fess.crawler.Constants;
import org.codelibs.fess.crawler.CrawlerContext;
import org.codelibs.fess.crawler.client.AbstractCrawlerClient;
import org.codelibs.fess.crawler.client.http.config.CredentialsConfig;
import org.codelibs.fess.crawler.client.http.config.WebAuthenticationConfig;
import org.codelibs.fess.crawler.client.http.config.WebAuthenticationConfig.AuthSchemeType;
import org.codelibs.fess.crawler.container.CrawlerContainer;
import org.codelibs.fess.crawler.entity.RequestData;
import org.codelibs.fess.crawler.entity.RequestData.Method;
import org.codelibs.fess.crawler.entity.ResponseData;
import org.codelibs.fess.crawler.exception.ChildUrlsException;
import org.codelibs.fess.crawler.exception.CrawlerSystemException;
import org.codelibs.fess.crawler.exception.CrawlingAccessException;
import org.codelibs.fess.crawler.exception.MaxLengthExceededException;
import org.codelibs.fess.crawler.exception.RobotsTxtDisallowedException;
import org.codelibs.fess.crawler.exception.RobotsTxtUnavailableException;
import org.codelibs.fess.crawler.exception.RobotsTxtVisitTimeException;
import org.codelibs.fess.crawler.extractor.impl.TikaExtractor;
import org.codelibs.fess.crawler.filter.UrlFilter;
import org.codelibs.fess.crawler.helper.ContentLengthHelper;
import org.codelibs.fess.crawler.helper.MimeTypeHelper;
import org.codelibs.fess.crawler.helper.RobotsTxtFetcher;
import org.codelibs.fess.crawler.helper.RobotsTxtHelper;
import org.codelibs.fess.crawler.helper.RobotsTxtPolicy;
import org.codelibs.fess.crawler.helper.RobotsTxtResponse;
import org.codelibs.fess.crawler.util.CrawlingParameterUtil;
import org.codelibs.fess.crawler.util.UserInfoUtil;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import com.microsoft.playwright.APIResponse;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.Browser.NewContextOptions;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.BrowserType.LaunchOptions;
import com.microsoft.playwright.CDPSession;
import com.microsoft.playwright.Download;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Request;
import com.microsoft.playwright.PlaywrightException;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.TimeoutError;
import com.microsoft.playwright.options.Cookie;
import com.microsoft.playwright.options.HttpCredentials;
import com.microsoft.playwright.options.HttpHeader;
import com.microsoft.playwright.options.LoadState;
import com.microsoft.playwright.options.Proxy;
import com.microsoft.playwright.options.RequestOptions;

import jakarta.annotation.Resource;

/**
 * PlaywrightClient is an implementation of AbstractCrawlerClient that uses Playwright to interact with web pages.
 * It supports various configurations for browser types, context options, and timeouts.
 *
 * <p>This client can be configured to use a shared Playwright worker or create a new one for each instance.
 * It also supports SSL certificate ignoring, proxy settings, and authentication through Fess's built-in Hc5HttpClient.</p>
 *
 * <p>Key features include:</p>
 * <ul>
 *   <li>Initialization and configuration of Playwright browser and context</li>
 *   <li>Execution of HTTP requests and handling of responses</li>
 *   <li>Support for downloading files and handling different content types</li>
 *   <li>Graceful closing of Playwright resources</li>
 * </ul>
 *
 * <p>Example usage:</p>
 * <pre>
 * {@code
 * PlaywrightClient client = new PlaywrightClient();
 * client.setBrowserName("chromium");
 * client.setDownloadTimeout(30);
 * client.init();
 * ResponseData response = client.execute(requestData);
 * client.close();
 * }
 * </pre>
 *
 * <p>Note: This class is designed to be used within the Fess framework and relies on its components and configurations.</p>
 *
 */
public class PlaywrightClient extends AbstractCrawlerClient {

    private static final Logger logger = LogManager.getLogger(PlaywrightClient.class);

    /**
     * Guards {@link #init()} (JVM-wide, across every instance) and, nested inside a worker
     * monitor, the shared-worker reference-count decrement in {@link #close()}.
     *
     * <p><b>Lock-ordering invariant: a worker monitor (see {@link #close()}/{@link #execute(RequestData)})
     * is always acquired before this lock, never after.</b> {@link #init()} holds only this lock for
     * its entire body and never synchronizes on a worker; keep it that way - acquiring this lock
     * first and then a worker monitor anywhere would create the reverse ordering and a real
     * deadlock risk with {@link #close()}.</p>
     *
     * <p>The monitor of a worker is the tuple that holds it, not its {@code Page}, because a page that a
     * request has left unusable is replaced while the monitor is held.</p>
     */
    private static final Object INITIALIZATION_LOCK = new Object();

    /**
     * A shared worker instance for Playwright.
     */
    protected static volatile Tuple4<Playwright, Browser, BrowserContext, Page> SHARED_WORKER = null;

    /**
     * Reference count for SHARED_WORKER. Tracks how many clients are using the shared worker.
     */
    private static final AtomicInteger SHARED_WORKER_REF_COUNT = new AtomicInteger(0);

    /**
     * How many times one request may navigate the page to the same URL: as many as a browser follows redirects.
     */
    private static final int MAX_NAVIGATIONS_PER_URL = 20;

    /**
     * How long a page that was stopped from loading itself again is given to finish the load it had started.
     */
    private static final int RELOAD_SETTLE_MILLIS = 500;

    /**
     * The client that created SHARED_WORKER, whose settings a page of that worker is set up with.
     */
    private static volatile PlaywrightClient SHARED_WORKER_OWNER = null;

    /**
     * The key to specify a shared client.
     *
     * <p><b>The shared worker is created once, by whichever client initializes first, and every client
     * that enables this afterwards is handed that same browser, context and page.</b> So every setting
     * that is read while the worker is being created is taken from that first client, and the same
     * setting on a client that joins later is not applied - {@link #init()} names them in a warning
     * (see {@link #warnSharedWorkerSettingsIgnored(List)}) rather than leaving it invisible.</p>
     *
     * <p>Taken from the client that created the worker, and therefore in force for every client sharing
     * it:</p>
     * <ul>
     *   <li>{@link #setBrowserName(String)}, {@link #setLaunchOptions(LaunchOptions)} and
     *       {@link #setNewContextOptions(NewContextOptions)}</li>
     *   <li>{@code userAgent} and {@code requestHeaders}, applied by
     *       {@link #initNewContextOptions()} - so a joining client's crawl requests carry the first
     *       client's user agent</li>
     *   <li>{@link #IGNORE_HTTPS_ERRORS_PROPERTY} and {@code ignoreSslCertificate}</li>
     *   <li>{@code proxyHost}, {@code proxyPort}, {@code proxyCredentials} and
     *       {@link #PROXY_BYPASS_PROPERTY}</li>
     *   <li>{@code webAuthentications}, applied by
     *       {@link #createAuthenticatedContext(Browser, NewContextOptions)}</li>
     *   <li>{@link #NAVIGATION_TIMEOUT_PROPERTY}, applied by {@link #applyTimeouts(Page)}</li>
     *   <li>{@link #BLOCKED_RESOURCE_TYPES_PROPERTY}, applied by {@link #applyResourceBlocking(Page)}</li>
     * </ul>
     *
     * <p>Still honoured per client, because {@link #execute(RequestData)} reads them on every request
     * rather than when the worker is built: {@link #RENDERED_STATE},
     * {@link #RENDERED_STATE_TIMEOUT_PROPERTY}, {@link #CONTENT_WAIT_DURATION},
     * {@link #setDownloadTimeout(int)} and {@link #setCloseTimeout(int)}.</p>
     *
     * <p>Sharing is therefore only for clients that all want the same browser configuration. A client
     * that needs its own must leave this off, which is the default.</p>
     */
    protected static final String SHARED_CLIENT = "sharedClient";

    /**
     * The key to specify a rendered state.
     */
    protected static final String RENDERED_STATE = "renderedState";

    /**
     * The key to specify a content wait duration.
     */
    protected static final String CONTENT_WAIT_DURATION = "contentWaitDuration";

    /**
     * The key to specify how long a navigation may take, in milliseconds.
     *
     * <p>Playwright-specific on purpose. The crawler's {@code connectionTimeout} is not used for this:
     * there it bounds establishing the connection, whereas here it would bound the entire navigation up
     * to the load event, and the documented values for it (5-10 seconds) are generous for a connection
     * but short for loading a script-heavy page - which is the kind of page this client exists for.</p>
     */
    protected static final String NAVIGATION_TIMEOUT_PROPERTY = "navigationTimeout";

    /**
     * The key to specify how long to wait for {@link #renderedState}, in milliseconds.
     *
     * <p>Applied only to that wait, rather than through {@link Page#setDefaultTimeout(double)} which
     * would also cap navigation (verified against Playwright 1.60: a page with only
     * {@code setDefaultTimeout(2000)} fails navigation after 2004ms). Running out here is not a failure
     * - the page did load, it just never went quiet - so the content that did load is still used.</p>
     */
    protected static final String RENDERED_STATE_TIMEOUT_PROPERTY = "renderedStateTimeout";

    /**
     * The key to specify whether to ignore HTTPS errors.
     */
    protected static final String IGNORE_HTTPS_ERRORS_PROPERTY = "ignoreHttpsErrors";

    /**
     * The key to specify the resource types the browser should not fetch, as a comma-separated list of
     * the Playwright resource types listed in {@link #KNOWN_RESOURCE_TYPES}.
     *
     * <p>Empty by default, so nothing is intercepted unless it is configured: interception itself costs
     * a round trip per request, and which resources a crawl can do without depends on the site.</p>
     *
     * <p>Parsed leniently - unknown values are warned about rather than rejected - except for
     * {@code document}, which is dropped because it would fail every URL. See
     * {@link #getBlockedResourceTypes()}.</p>
     */
    protected static final String BLOCKED_RESOURCE_TYPES_PROPERTY = "blockedResourceTypes";

    /**
     * The resource type of the page being crawled, as opposed to the resources it references.
     */
    protected static final String DOCUMENT_RESOURCE_TYPE = "document";

    /**
     * Every resource type a browser engine can report for an intercepted request.
     *
     * <p>The union across the three engines, read out of the Playwright 1.60 driver bundle rather than
     * copied from the public type definitions, which list only 13 of these: Chromium additionally
     * reports {@code ping} and {@code cspreport}, Firefox {@code cspreport} and {@code beacon}, and
     * WebKit {@code ping} and {@code beacon}. Those three are exactly the beacon-style requests that
     * blocking is most often configured to suppress, so leaving them out would warn about a value that
     * works.</p>
     *
     * <p>Being a union, it is wider than what any single engine reports: {@code texttrack} comes from
     * Chromium only, and WebKit reports neither {@code media} nor {@code manifest}. A value here is
     * therefore known, but not necessarily reachable with the configured browser.</p>
     */
    protected static final Set<String> KNOWN_RESOURCE_TYPES = Set.of(DOCUMENT_RESOURCE_TYPE, "stylesheet", "image", "media", "font",
            "script", "texttrack", "xhr", "fetch", "eventsource", "websocket", "manifest", "other", "ping", "cspreport", "beacon");

    /**
     * The key to specify a proxy bypass.
     */
    protected static final String PROXY_BYPASS_PROPERTY = "proxyBypass";

    /** Milliseconds to wait for robots.txt from a proxy, unless the crawl sets its own timeouts. */
    private static final Integer ROBOTS_TXT_PROXY_TIMEOUT = 30000;

    /**
     * The date format for the last modified header.
     */
    protected static final String LAST_MODIFIED_FORMAT = "EEE, dd MMM yyyy HH:mm:ss z";

    /**
     * How long {@link #execute(RequestData)} keeps polling for a download after a LoadState wait
     * times out with no download detected yet, in milliseconds.
     *
     * <p>Deliberately much shorter than {@link #downloadTimeout} (the wait used once a download is
     * already known to be in progress): a LoadState timeout with no download detected is usually a
     * genuinely-loaded-but-chatty page, so this short grace poll only needs to catch a download that
     * fires within a moment of the timeout. Kept as a simple internal constant rather than a
     * configurable knob, since the timeouts in this class are wired via setters (not init parameters)
     * and this value is an implementation detail, not something operators need to tune.</p>
     */
    protected static final long LOAD_STATE_TIMEOUT_GRACE_PERIOD_MILLIS = 1500L;

    /**
     * The marker Playwright puts in a navigation error when the navigation was aborted because the
     * target turned out to be a download rather than a document.
     *
     * <p>Verified against Playwright 1.60 / Chromium: navigating to a URL that responds with
     * {@code Content-Disposition: attachment} fails with {@code "Download is starting"}, whereas a
     * genuinely unreachable target fails with a {@code net::ERR_*} message and an unresponsive one
     * with a {@link TimeoutError}. That difference is what lets {@link #execute(RequestData)} avoid
     * waiting {@link #downloadTimeout} for a download that can never arrive.</p>
     */
    protected static final String DOWNLOAD_STARTING_MARKER = "Download is starting";

    /**
     * The Chromium network error for an aborted navigation, which is how a navigation that turns into
     * a download is reported by browser/Playwright combinations that do not use
     * {@link #DOWNLOAD_STARTING_MARKER}. Matched in addition to that marker so the download fallback
     * is not tied to one browser's exact wording.
     */
    protected static final String NAVIGATION_ABORTED_MARKER = "net::ERR_ABORTED";

    /**
     * The maximum number of {@code getCause()} hops {@link #isDownloadNavigationFailure(Throwable)}
     * follows, so a self-referential or cyclic cause chain cannot spin forever.
     */
    private static final int MAX_CAUSE_DEPTH = 16;

    /**
     * The browser used unless another one is selected through {@link #setBrowserName(String)}.
     */
    protected static final String DEFAULT_BROWSER_NAME = "chromium";

    /** The Chromium switch that carries Blink settings. Chromium honours only one of them. */
    private static final String BLINK_SETTINGS_ARG = "--blink-settings=";

    /** The Blink setting that names the encoding of a page that declares none and that none is detected for. */
    private static final String DEFAULT_TEXT_ENCODING_SETTING = "defaultTextEncodingName=";

    /** An XML declaration that names an encoding, at the start of a document. */
    private static final Pattern XML_ENCODING_PATTERN =
            Pattern.compile("^<\\?xml\\s[^>]*?\\sencoding\\s*=\\s*[\"']([A-Za-z0-9._\\-]+)[\"']");

    /** The character the browser's windows-1252 has for each byte, at the index of that byte. */
    private static final String WINDOWS_1252_CHARS = createWindows1252Chars();

    /**
     * A map of options for Playwright.
     */
    protected Map<String, String> options = new HashMap<>();

    /**
     * The name of the browser to use (e.g., "chromium", "firefox", "webkit").
     */
    protected String browserName = DEFAULT_BROWSER_NAME;

    /**
     * The launch options for the browser.
     */
    protected LaunchOptions launchOptions;

    /**
     * The options for a new browser context.
     */
    protected NewContextOptions newContextOptions;

    /** The scheme, host and port of an http(s) URL. */
    private static final Pattern URL_ORIGIN_PATTERN =
            Pattern.compile("^(https?)://(?:[^/?#]*@)?(\\[[^\\]]*\\]|[^:/?#]*)(?::(\\d+))?", Pattern.CASE_INSENSITIVE);

    /** The characters that separate the labels of a host name. */
    private static final Pattern LABEL_SEPARATOR_PATTERN = Pattern.compile("[.\\u3002\\uFF0E\\uFF61]");

    /** The characters that IDNA2003 replaces or removes, and UTS #46 keeps: sharp s, final sigma and the joiners. */
    private static final String DEVIATION_CHARACTERS = "\u00df\u03c2\u200c\u200d";

    /** The HTTP credentials set on the browser context that this client built, null if none were set. */
    private volatile List<HttpCredentials> httpCredentials;

    /** The origins that the pages of this client's worker send the request headers to, empty between requests. */
    private volatile Set<String> requestHeaderOrigins = Collections.emptySet();

    /**
     * The timeout for downloading a file, in seconds. Zero or less does not wait at all, so only a
     * download that has already been observed is used.
     */
    protected int downloadTimeout = 15; // 15s

    /**
     * The timeout for closing the client, in seconds.
     *
     * <p>This is the budget for the whole teardown - page, context, browser and driver are closed in
     * sequence on one background thread, and this bounds the wait for all four together.</p>
     */
    protected int closeTimeout = 15; // 15s

    /**
     * The rendered state to wait for.
     */
    protected LoadState renderedState = LoadState.NETWORKIDLE;

    /**
     * The duration to wait for the content to be rendered, in milliseconds.
     */
    protected long contentWaitDuration = 0;

    /**
     * How long to wait for {@link #renderedState}, in milliseconds. Zero leaves Playwright's own
     * default in force.
     */
    protected long renderedStateTimeout = 0;

    /**
     * The worker instance for Playwright.
     *
     * <p>Volatile (like {@link #usingSharedWorker} and {@link #closed}) so that
     * {@link #execute(RequestData)} can capture it into a local with a single reliable read and a
     * concurrent {@link #close()} nulling the field cannot cause a torn/inconsistent read.</p>
     */
    protected volatile Tuple4<Playwright, Browser, BrowserContext, Page> worker;

    /**
     * Flag indicating whether this instance is using the shared worker.
     * Used to prevent duplicate increment/decrement of reference count.
     */
    private volatile boolean usingSharedWorker = false;

    /**
     * Flag indicating whether this instance has been closed.
     * Checked as the first statement inside execute()'s {@code synchronized (currentWorker)} block so that
     * a thread already in-flight inside execute() (or one that is about to enter its monitor) can
     * never observe a page/context/browser that close() has torn down out from under it.
     */
    private volatile boolean closed = false;

    /**
     * Idempotency latch for {@link #close()}: atomically flipped from {@code false} to {@code true} by
     * the first thread that enters {@code close()}, as that method's very first action - before it
     * touches {@link #worker}, any worker monitor, or {@link #INITIALIZATION_LOCK}.
     *
     * <p>Guards against a concurrent {@code close()}-vs-{@code close()} race on a single instance: if
     * two threads call {@code close()} simultaneously, both could otherwise pass the plain
     * {@code worker == null} check before either nulled the field and each decrement
     * {@link #SHARED_WORKER_REF_COUNT}, driving a still-in-use shared worker's refcount to zero
     * prematurely (and/or NPE-ing on the second thread's now-nulled {@code worker}). The loser of the
     * {@code compareAndSet(false, true)} returns immediately as a no-op - it must NOT block on the
     * winner (which already tears down exactly once, single-threaded, and correctly waits for in-flight
     * {@code execute()} calls) nor touch any resource. Reset to {@code false} by {@link #init()}
     * alongside {@link #closed}, so a re-init()'d instance can be closed again (the normal
     * single-owner-thread lifecycle). This is a defense-in-depth guard for API misuse; the supported
     * pattern is one owner thread per instance.
     */
    private final AtomicBoolean closeInvoked = new AtomicBoolean(false);

    /**
     * The crawler container instance.
     */
    @Resource
    protected CrawlerContainer crawlerContainer;

    /**
     * Default constructor for {@code PlaywrightClient}.
     * Initializes a new instance of the PlaywrightClient class.
     */
    public PlaywrightClient() {
        // Default constructor
    }

    @Override
    public void init() {
        // Holds only INITIALIZATION_LOCK for this entire method - never nest a `synchronized(worker)`
        // (or any worker monitor) inside it. See the lock-ordering invariant documented on
        // INITIALIZATION_LOCK's declaration.
        synchronized (INITIALIZATION_LOCK) {
            if (worker != null) {
                if (logger.isDebugEnabled()) {
                    logger.debug("Worker already initialized, skipping init()");
                }
                return;
            }

            if (logger.isDebugEnabled()) {
                logger.debug("Initializing Playwright...");
            }
            super.init();

            final String renderedStateParam = getInitParameter(RENDERED_STATE, renderedState.name(), String.class);
            if (renderedStateParam != null) {
                renderedState = LoadState.valueOf(renderedStateParam);
            }

            contentWaitDuration = getInitParameter(CONTENT_WAIT_DURATION, 0L, Long.class);
            renderedStateTimeout = getInitParameter(RENDERED_STATE_TIMEOUT_PROPERTY, 0L, Long.class);

            if (logger.isDebugEnabled()) {
                logger.debug("Configured renderedState: {}, contentWaitDuration: {}ms, renderedStateTimeout: {}ms", renderedState,
                        contentWaitDuration, renderedStateTimeout);
            }

            final Boolean shared = getInitParameter(SHARED_CLIENT, Boolean.FALSE, Boolean.class);
            if (logger.isDebugEnabled()) {
                logger.debug("Shared client configuration: {}", shared);
            }

            if (shared) {
                if (SHARED_WORKER == null) {
                    if (logger.isDebugEnabled()) {
                        logger.debug("Creating a shared Playwright worker...");
                    }
                    SHARED_WORKER = createPlaywrightWorker();
                    SHARED_WORKER_OWNER = this;
                } else {
                    // This client is not the one that built the worker, so nothing it configured for the
                    // browser was read. Name those settings, or the crawl silently runs under the
                    // settings of whichever client got here first.
                    final List<String> ignoredSettings = getSharedWorkerIgnoredSettings();
                    if (!ignoredSettings.isEmpty()) {
                        warnSharedWorkerSettingsIgnored(ignoredSettings);
                    }
                }
                final int refCount = SHARED_WORKER_REF_COUNT.incrementAndGet();
                if (logger.isDebugEnabled()) {
                    logger.debug("Shared worker reference count incremented to: {}", refCount);
                }
                usingSharedWorker = true;
                logger.info("Use a shared Playwright worker. (refCount={})", refCount);
                worker = SHARED_WORKER;
            } else {
                worker = createPlaywrightWorker();
                usingSharedWorker = false;
            }

            // This instance now holds a live (not-yet-closed) worker/page: a prior close() (if any)
            // no longer applies. Once a thread has captured a page reference and entered execute()'s
            // synchronized(currentWorker) block, the volatile `closed` check there is reliable against a
            // concurrent close() (see close()'s synchronized(workerRef)). execute() additionally captures
            // the volatile `worker` field into a single local before dereferencing it, so a close()
            // that nulls the field in the window after execute()'s initial `worker == null` check
            // surfaces as this class's own "already closed" CrawlerSystemException rather than a raw
            // NullPointerException.
            closed = false;
            // Re-arm the close() idempotency latch so this freshly (re-)initialized instance can be
            // closed again. Symmetric with `closed` above; without it a close()-then-init() cycle would
            // leave the latch set and the next close() would silently no-op (leaking the shared worker).
            closeInvoked.set(false);

            if (logger.isDebugEnabled()) {
                logger.debug("Playwright initialization completed successfully");
            }
        }
    }

    /**
     * Collects the settings this client configured that a worker built by another client cannot honour.
     *
     * <p>The settings {@link #createPlaywrightWorker()} and the methods it calls read, which is what
     * makes them belong to whichever client built the worker (see {@link #SHARED_CLIENT}). Settings left
     * at their default are not reported: a client that configured none of them gets the browser it asked
     * for, so telling it about the sharing would be noise on every shared crawl.</p>
     *
     * <p>Only settings a crawl configuration can supply, which means only what arrives through
     * {@link #getInitParameter(String, Object, Class)}. {@code browserName}, {@code launchOptions} and
     * {@code newContextOptions} reach a client through its setters, so every client in a container gets
     * the same values from the same component definition - sharing a worker takes none of them away, and
     * a crawl configuration could not have asked for anything else. Reporting them named a setting the
     * operator never chose, and, because the shipped definition always sets {@code launchOptions}, it put
     * that false entry at the head of the report of every joining client there is.</p>
     *
     * @return The names of those settings, in configuration order, empty if this client configured none.
     */
    protected List<String> getSharedWorkerIgnoredSettings() {
        final List<String> ignoredSettings = new ArrayList<>();
        if (StringUtil.isNotBlank(getInitParameter(HcHttpClient.USER_AGENT_PROPERTY, null, String.class))) {
            ignoredSettings.add(HcHttpClient.USER_AGENT_PROPERTY);
        }
        if (getInitParameter(HcHttpClient.REQUEST_HEADERS_PROPERTY, new RequestHeader[0], RequestHeader[].class).length > 0) {
            ignoredSettings.add(HcHttpClient.REQUEST_HEADERS_PROPERTY);
        }
        if (getInitParameter(IGNORE_HTTPS_ERRORS_PROPERTY, false, Boolean.class)) {
            ignoredSettings.add(IGNORE_HTTPS_ERRORS_PROPERTY);
        }
        if (getInitParameter(HcHttpClient.IGNORE_SSL_CERTIFICATE_PROPERTY, false, Boolean.class)) {
            ignoredSettings.add(HcHttpClient.IGNORE_SSL_CERTIFICATE_PROPERTY);
        }
        // The port, the credentials and the bypass list are only ever read together with the host, so
        // the host alone stands for the whole proxy configuration here.
        if (StringUtil.isNotBlank(getInitParameter(HcHttpClient.PROXY_HOST_PROPERTY, null, String.class))) {
            ignoredSettings.add(HcHttpClient.PROXY_HOST_PROPERTY);
        }
        // Read through resolveAuthentications(), the same way createAuthenticatedContext() does. A crawl
        // configuration always supplies this as WebAuthenticationConfig[] - even an empty one when no
        // authentication is configured at all - so reading it as Hc5Authentication[] is an array cast
        // that cannot succeed, and it throws before any client can join a worker.
        if (resolveAuthentications().length > 0) {
            ignoredSettings.add(HcHttpClient.AUTHENTICATIONS_PROPERTY);
        }
        // Same condition as applyTimeouts(Page): a value it would not have applied anyway is not
        // something the sharing took away.
        final Integer navigationTimeout = getInitParameter(NAVIGATION_TIMEOUT_PROPERTY, null, Integer.class);
        if (navigationTimeout != null && navigationTimeout > 0) {
            ignoredSettings.add(NAVIGATION_TIMEOUT_PROPERTY);
        }
        if (StringUtil.isNotBlank(getInitParameter(BLOCKED_RESOURCE_TYPES_PROPERTY, null, String.class))) {
            ignoredSettings.add(BLOCKED_RESOURCE_TYPES_PROPERTY);
        }
        return ignoredSettings;
    }

    /**
     * Reports the settings this client configured that the shared worker it joined cannot honour.
     *
     * <p>A warning rather than a failure: sharing a worker is opt-in and the crawl does run, it just
     * runs under someone else's browser settings. Kept in its own method so that it can be observed
     * without capturing log output.</p>
     *
     * @param ignoredSettings The names of those settings, never empty.
     */
    protected void warnSharedWorkerSettingsIgnored(final List<String> ignoredSettings) {
        logger.warn(
                "{} made this client reuse the Playwright worker that another client created first, so these settings are not applied: {}. "
                        + "They are only read while a worker is being created, which means this crawl runs with the settings of the client "
                        + "that created it - including its {}, so pages are requested under that client's user agent. Turn {} off for this "
                        + "crawl if it has to use its own settings.",
                SHARED_CLIENT, ignoredSettings, HcHttpClient.USER_AGENT_PROPERTY, SHARED_CLIENT);
    }

    /**
     * Returns the options to launch the browser with.
     *
     * <p>Chromium decodes a page that declares no charset with a fallback taken from its locale, usually
     * windows-1252, and does not detect UTF-8 for a page served over HTTP, so such a page is rendered as
     * mojibake. Its fallback is therefore made UTF-8, which is also what the crawler assumes for a page
     * without a declaration; legacy encodings that the browser detects are not affected. Chromium honours
     * only the last {@code --blink-settings} argument, so the setting is added to a configured one, unless
     * that one names the fallback encoding itself.</p>
     *
     * @return The configured options if there is nothing to add to them, otherwise a copy of them with the setting added.
     */
    protected LaunchOptions getEffectiveLaunchOptions() {
        if (!DEFAULT_BROWSER_NAME.equals(browserName)) {
            return launchOptions;
        }
        final List<String> args = new ArrayList<>();
        if (launchOptions != null && launchOptions.args != null) {
            args.addAll(launchOptions.args);
        }
        int index = args.size() - 1;
        while (index >= 0 && !args.get(index).startsWith(BLINK_SETTINGS_ARG)) {
            index--;
        }
        final String setting = DEFAULT_TEXT_ENCODING_SETTING + Constants.UTF_8;
        if (index < 0) {
            args.add(BLINK_SETTINGS_ARG + setting);
        } else if (args.get(index).contains(DEFAULT_TEXT_ENCODING_SETTING)) {
            return launchOptions;
        } else {
            args.set(index, args.get(index) + "," + setting);
        }
        // a copy, since the configured object may be shared with a client of another browser
        final LaunchOptions effective = copyLaunchOptions(launchOptions);
        effective.args = args;
        return effective;
    }

    private static LaunchOptions copyLaunchOptions(final LaunchOptions source) {
        final LaunchOptions copy = new LaunchOptions();
        if (source != null) {
            // every option is a public field, and copying them all keeps up with the ones Playwright adds
            for (final Field field : LaunchOptions.class.getFields()) {
                if (Modifier.isStatic(field.getModifiers()) || Modifier.isFinal(field.getModifiers())) {
                    continue;
                }
                try {
                    field.set(copy, field.get(source));
                } catch (final IllegalAccessException e) {
                    throw new CrawlerSystemException("Could not copy the launch option: " + field.getName(), e);
                }
            }
        }
        return copy;
    }

    /**
     * Creates a Playwright worker.
     *
     * @return A tuple containing the Playwright instance, browser, browser context, and page.
     */
    protected Tuple4<Playwright, Browser, BrowserContext, Page> createPlaywrightWorker() {
        if (logger.isDebugEnabled()) {
            logger.debug("Creating Playwright worker with browser: {}", browserName);
        }

        // initialize Playwright's browser context
        final NewContextOptions newContextOptions = initNewContextOptions();

        Playwright playwright = null;
        Browser browser = null;
        BrowserContext browserContext = null;
        Page page = null;
        try {
            if (logger.isDebugEnabled()) {
                logger.debug("Creating Playwright instance with environment options");
            }
            playwright = Playwright.create(new Playwright.CreateOptions().setEnv(options));

            if (logger.isDebugEnabled()) {
                logger.debug("Playwright instance created successfully");
            }

            browser = getBrowserType(playwright).launch(getEffectiveLaunchOptions());
            if (logger.isDebugEnabled()) {
                logger.debug("Browser '{}' launched successfully", browserName);
            }

            if (logger.isDebugEnabled()) {
                logger.debug("Creating authenticated browser context");
            }
            browserContext = createAuthenticatedContext(browser, newContextOptions);

            if (logger.isDebugEnabled()) {
                logger.debug("Creating new page in browser context");
            }
            page = createPage(browserContext);

            if (logger.isDebugEnabled()) {
                logger.debug("Playwright worker created successfully");
            }
        } catch (final Exception e) {
            close(playwright, browser, browserContext, page);
            final String failureStage = playwright == null ? "Playwright initialization"
                    : browser == null ? "Browser launch (" + browserName + ")"
                            : browserContext == null ? "BrowserContext creation" : "Page creation";
            throw new CrawlerSystemException("Failed to create Playwright worker at stage: " + failureStage + ". Browser: " + browserName
                    + ", LaunchOptions: " + (launchOptions != null) + (playwright == null ? nodeJsHint(e) : ""), e);
        }

        return new Tuple4<>(playwright, browser, browserContext, page);
    }

    /**
     * Opens the page that requests are made with, and sets it up with the timeouts and the resource
     * blocking of this client. A page left unusable is replaced by another one opened here, so this is
     * where a subclass sets up the page.
     *
     * @param browserContext The browser context.
     * @return The page.
     */
    protected Page createPage(final BrowserContext browserContext) {
        final Page page = browserContext.newPage();
        // A renderer crash leaves the page permanently unusable. Log it where it happens; the request
        // that was running fails, and execute() then replaces the page.
        page.onCrash(crashedPage -> logger.warn("The Playwright page crashed while loading {}.",
                UserInfoUtil.removeUserInfo(crashedPage.url())));
        applyTimeouts(page);
        applyResourceBlocking(page);
        try {
            applyRequestHeaders(page);
        } catch (final RuntimeException e) {
            // nothing else would close it
            closeQuietly("Page", page, Page::close);
            throw e;
        }
        return page;
    }

    /**
     * Replaces the page of a worker with a new one of the same browser context, so that cookies and
     * authentication are kept.
     *
     * <p>A page whose renderer crashed, or which keeps navigating itself (a reload or redirect loop),
     * cannot be reset: every later navigation on it fails. The caller holds the monitor of the worker.</p>
     *
     * @param currentWorker The worker.
     */
    protected void replacePage(final Tuple4<Playwright, Browser, BrowserContext, Page> currentWorker) {
        final Page brokenPage = currentWorker.getValue4();
        final PlaywrightClient owner = usingSharedWorker ? SHARED_WORKER_OWNER : this;
        try {
            currentWorker.setValue4(owner.createPage(currentWorker.getValue3()));
        } catch (final Exception e) {
            logger.warn("Could not replace a page.", e);
            return;
        }
        closeQuietly("Page", brokenPage, Page::close);
    }

    /**
     * Stops a page that keeps loading itself, such as by {@code <meta http-equiv="refresh" content="0">} or by a
     * script, which would otherwise be requested over and over for as long as the request lasts. Once a URL has
     * been navigated to {@link #MAX_NAVIGATIONS_PER_URL} times, further navigations to it are aborted, so the
     * document that is there stays. One instance watches the page for one request.
     */
    protected static class ReloadLoopBreaker implements Consumer<Request> {

        private final Page page;

        private final Map<String, Integer> navigationCounts = new HashMap<>();

        private final Set<String> abortedUrls = new HashSet<>();

        private final Predicate<String> isAborted = abortedUrls::contains;

        private boolean isRouted;

        /**
         * Constructs an instance for a page.
         *
         * @param page The page.
         */
        public ReloadLoopBreaker(final Page page) {
            this.page = page;
        }

        @Override
        public void accept(final Request request) {
            // the steps of an HTTP redirect are limited by the browser itself
            if (!request.isNavigationRequest() || request.redirectedFrom() != null || request.frame() != page.mainFrame()) {
                return;
            }
            final String url = request.url();
            if (navigationCounts.merge(url, 1, Integer::sum) == MAX_NAVIGATIONS_PER_URL) {
                logger.warn("{} keeps being loaded again. It is not loaded any more.", UserInfoUtil.removeUserInfo(url));
                abort(url);
            }
        }

        /**
         * Called before the content of the page is read. A page that has loaded itself again may do so while it is
         * being read, which takes the content away, so it is stopped from doing it once more, and a load that was
         * already on its way is given the time to arrive.
         */
        public void hold() {
            navigationCounts.forEach((url, count) -> {
                if (count > 1) {
                    abort(url);
                }
            });
            if (!abortedUrls.isEmpty()) {
                page.waitForTimeout(RELOAD_SETTLE_MILLIS);
            }
        }

        private void abort(final String url) {
            abortedUrls.add(url);
            // only now: intercepting requests has a cost that a page which behaves should not pay
            intercept();
        }

        /**
         * Intercepts the requests of the page from now on, instead of only once a URL has to be aborted.
         */
        public void intercept() {
            if (!isRouted) {
                isRouted = true;
                page.route(isAborted, route -> route.abort("aborted"));
            }
        }

        /**
         * Returns whether the page has been stopped from loading a URL again.
         *
         * @return {@code true} if a URL is aborted.
         */
        public boolean isStopping() {
            return !abortedUrls.isEmpty();
        }

        /**
         * Removes the interception, if there is any.
         */
        public void remove() {
            if (!isRouted) {
                return;
            }
            try {
                page.unroute(isAborted);
            } catch (final PlaywrightException e) {
                logger.debug("Could not remove a route from a page.", e);
            }
        }
    }

    /**
     * The content of a page that had to be stopped from loading itself could not be read.
     */
    private static class UnreportedDocumentException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        UnreportedDocumentException(final PlaywrightException cause) {
            super(cause);
        }
    }

    /**
     * Rejects a URL that carries a user name and password in front of the host ({@code http://user:password@host/}).
     *
     * <p>The default HTTP client (HC5) refuses such a URL before sending a request; the HC4 client
     * ({@code -Dfess.crawler.http.client=hc4}) sends the userinfo as credentials. The browser accepts it, so without this check
     * the page would be fetched and indexed under a URL that quotes the password, which then appears in the search
     * results. The credentials of a site belong in the web authentication of the crawl configuration. The message
     * does not quote the userinfo.</p>
     *
     * @param url The URL to be fetched.
     * @throws CrawlingAccessException If the URL has a userinfo.
     */
    protected static void rejectUserInfo(final String url) {
        final String withoutUserInfo = UserInfoUtil.removeUserInfo(url);
        if (withoutUserInfo != null && !withoutUserInfo.equals(url)) {
            throw new CrawlingAccessException("Failed to access the URL. A user name and password in the URL are not supported;"
                    + " register them as a web authentication of the crawl configuration instead. URL: " + withoutUserInfo);
        }
    }

    /**
     * Tells how to install Node.js when Playwright could not start because it has none, or because
     * {@code PLAYWRIGHT_NODEJS_PATH} points at a file that does not exist.
     *
     * <p>Playwright's own message suggests adding the {@code driver-bundle} dependency, which a Fess user
     * cannot act on: this client is a plugin and Node.js is installed with {@code bin/fess-setup}.</p>
     *
     * @param e The failure of {@link Playwright#create}.
     * @return The hint to append to the failure message, or an empty string if Node.js is not the cause.
     */
    protected static String nodeJsHint(final Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            final String message = t.getMessage();
            if (message == null) {
                continue;
            }
            if (message.contains("bundled Node.js")) {
                return " Node.js was not found. Install it with bin/fess-setup install nodejs and restart Fess,"
                        + " or set the PLAYWRIGHT_NODEJS_PATH environment variable to a Node.js binary.";
            }
            if (message.contains("Invalid Node.js path")) {
                return " Check that the PLAYWRIGHT_NODEJS_PATH environment variable points to an existing Node.js binary,"
                        + " or unset it and install Node.js with bin/fess-setup install nodejs and restart Fess.";
            }
        }
        return "";
    }

    /**
     * Makes the browser refuse to fetch the configured resource types.
     *
     * <p>A crawl reads the document, but the browser fetches everything the page references - images,
     * video, fonts, trackers - for every page, and then the configured {@link #renderedState} waits for
     * all of it. Declining the resource types a crawl does not read saves that bandwidth and time.
     * Aborted requests still settle, so {@code NETWORKIDLE} is reached sooner rather than later.</p>
     *
     * <p>{@code image}, {@code media} and {@code font} are the safe set, and {@code ping},
     * {@code beacon} and {@code cspreport} are safe too - nothing on the page reads them, and they are
     * exactly the tracker traffic this is usually turned on for. Blocking {@code script} or
     * {@code xhr} defeats the point of using a browser at all, since it is what renders the content
     * this client exists to reach - but it is allowed here, because a crawl restricted to server-
     * rendered pages can legitimately want it. {@code document} is not blockable at all and is dropped
     * by {@link #getBlockedResourceTypes()}.</p>
     *
     * <p>Configuring a type the browser in use never reports simply blocks nothing: {@code texttrack}
     * is reported by Chromium only, and WebKit reports neither {@code media} nor {@code manifest}.</p>
     *
     * <p>The route is registered on the {@link BrowserContext}, not on the page: a document that calls
     * {@code window.open()} gets a second page, and a page-scoped route would not apply to it, so it
     * would fetch every blocked resource at full price before {@link #closeExtraPages(Page)} closes it.
     * This costs nothing here, because the context has exactly one page of its own.</p>
     *
     * @param page The page whose context the route is registered on.
     */
    protected void applyResourceBlocking(final Page page) {
        final Set<String> blockedResourceTypes = getBlockedResourceTypes();
        if (blockedResourceTypes.isEmpty()) {
            // Register no route at all: an interception handler is consulted for every single request,
            // so an "allow everything" handler would be pure overhead.
            return;
        }

        logger.info("Blocking these resource types: {}", blockedResourceTypes);
        page.context().route("**/*", route -> {
            try {
                if (blockedResourceTypes.contains(route.request().resourceType())) {
                    route.abort();
                } else {
                    route.resume();
                }
            } catch (final Exception e) {
                // The page can be torn down with requests still in flight, and a handler that throws
                // would leave the request hanging until it times out instead of failing with the page.
                if (logger.isDebugEnabled()) {
                    logger.debug("Could not handle the intercepted request {}", UserInfoUtil.removeUserInfo(route.request().url()), e);
                }
            }
        });
    }

    /**
     * Has Chromium add the configured request headers to the requests for the site being crawled.
     *
     * <p>Headers set on a browser context go to every server that a page loads anything from, and headers set by a
     * route go along when the browser follows a redirect. The DevTools protocol reports every request, the steps of a
     * redirect included, so the headers are added there, one request at a time. Firefox and WebKit have no such
     * means, so their headers are set on the context (see {@link #initNewContextOptions()}).</p>
     *
     * <p>Requests that are not made by the page, such as those of a window that it opens, do not get the headers.</p>
     *
     * @param page The page.
     */
    protected void applyRequestHeaders(final Page page) {
        final Map<String, String> requestHeaders = getExtraHttpHeaders();
        if (requestHeaders.isEmpty()) {
            return;
        }
        if (!DEFAULT_BROWSER_NAME.equals(browserName)) {
            logger.warn(
                    "With {}, the configured request headers are sent with every request of the browser, including those to other "
                            + "servers than the crawled site. Use {} to send them to the crawled site only.",
                    browserName, DEFAULT_BROWSER_NAME);
            return;
        }
        final CDPSession session = page.context().newCDPSession(page);
        session.on("Fetch.requestPaused", event -> continueRequest(session, event, requestHeaders));
        // A service worker would make the requests of the page itself, without the headers. Bypassing it takes the
        // Network domain to be enabled.
        final JsonObject bypass = new JsonObject();
        bypass.addProperty("bypass", true);
        session.send("Network.enable");
        session.send("Network.setBypassServiceWorker", bypass);
        session.send("Fetch.enable");
    }

    private void continueRequest(final CDPSession session, final JsonObject event, final Map<String, String> requestHeaders) {
        final JsonObject params = new JsonObject();
        params.add("requestId", event.get("requestId"));
        final JsonObject request = event.getAsJsonObject("request");
        final String url = request.get("url").getAsString();
        final String origin = toOrigin(url);
        if (origin != null && requestHeaderOrigins.contains(origin)) {
            // The list replaces the headers of the request, so it has those of the browser as well
            final Set<String> configured = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            configured.addAll(requestHeaders.keySet());
            final JsonObject browserHeaders = request.getAsJsonObject("headers");
            // The browser lists a Cookie header when it has cookies of its own to send, which a configured one does not
            // replace, or the session that the site started would be lost
            if (browserHeaders.keySet().stream().anyMatch("Cookie"::equalsIgnoreCase)) {
                configured.remove("Cookie");
            }
            final JsonArray headers = new JsonArray();
            browserHeaders.entrySet()
                    .stream()
                    .filter(e -> !configured.contains(e.getKey()))
                    .forEach(e -> headers.add(toHeaderEntry(e.getKey(), e.getValue().getAsString())));
            requestHeaders.entrySet()
                    .stream()
                    .filter(e -> configured.contains(e.getKey()))
                    .forEach(e -> headers.add(toHeaderEntry(e.getKey(), e.getValue())));
            params.add("headers", headers);
        }
        try {
            session.send("Fetch.continueRequest", params);
        } catch (final PlaywrightException e) {
            // The browser refuses some header names, such as Host, and the page can be torn down with requests in flight
            logger.warn("Could not send the request to {} with the configured request headers.", UserInfoUtil.removeUserInfo(url), e);
            failRequest(session, event.get("requestId"), url);
        }
    }

    // A request that is neither continued nor failed stays pending until its navigation times out
    private static void failRequest(final CDPSession session, final JsonElement requestId, final String url) {
        final JsonObject params = new JsonObject();
        params.add("requestId", requestId);
        params.addProperty("errorReason", "Failed");
        try {
            session.send("Fetch.failRequest", params);
        } catch (final PlaywrightException e) {
            logger.debug("Could not fail the request {}", UserInfoUtil.removeUserInfo(url), e);
        }
    }

    private static JsonObject toHeaderEntry(final String name, final String value) {
        final JsonObject header = new JsonObject();
        header.addProperty("name", name);
        header.addProperty("value", value);
        return header;
    }

    /**
     * Returns the origins that the request headers are sent to while a URL is crawled: its own, and for an http URL
     * on the default port also the https one of the same host, to which sites commonly redirect.
     *
     * @param url The URL to be crawled.
     * @return The origins, empty if the URL is not an http or https one.
     */
    protected static Set<String> getRequestHeaderOrigins(final String url) {
        final Matcher matcher = URL_ORIGIN_PATTERN.matcher(url);
        if (!matcher.find()) {
            return Collections.emptySet();
        }
        final String scheme = matcher.group(1);
        final String host = matcher.group(2).toLowerCase(Locale.ROOT);
        final String port = matcher.group(3);
        final String origin = joinOrigin(scheme, host, port);
        if ("http".equalsIgnoreCase(scheme) && (port == null || "80".equals(port))) {
            return Set.of(origin, joinOrigin("https", host, null));
        }
        return Set.of(origin);
    }

    // A request is compared with the origin as the browser writes it, which Java does not do for every URL, such as for
    // one with the host straße.test, 127.1 or a long IPv6 address. So the browser reads the URL to be crawled.
    private Set<String> resolveRequestHeaderOrigins(final Page page, final String url) {
        if (!DEFAULT_BROWSER_NAME.equals(browserName) || getExtraHttpHeaders().isEmpty()) {
            return Collections.emptySet();
        }
        try {
            if (page.evaluate("u => { try { return new URL(u).origin; } catch (e) { return null; } }",
                    url) instanceof final String origin) {
                return getRequestHeaderOrigins(origin);
            }
        } catch (final PlaywrightException e) {
            // A page that cannot be used is reported by the navigation
            logger.debug("The browser could not read {}", UserInfoUtil.removeUserInfo(url), e);
        }
        return getRequestHeaderOrigins(url);
    }

    // The host is not converted: the browser writes the URLs of its requests in ASCII already, and IDN of Java would
    // take straße.test for strasse.test, which is another host to the browser
    private static String toOrigin(final String url) {
        final Matcher matcher = URL_ORIGIN_PATTERN.matcher(url);
        return matcher.find() ? joinOrigin(matcher.group(1), matcher.group(2).toLowerCase(Locale.ROOT), matcher.group(3)) : null;
    }

    /**
     * Gets the configured resource types that the browser should not fetch.
     *
     * <p>Whitespace and case are tolerated, an unrecognized value is kept but warned about, and
     * {@code document} is dropped with a warning. Nothing here throws: a bad value in this setting is
     * not worth failing a crawl over, but it must not pass unnoticed either - see
     * {@link #warnUnknownResourceType(String)} and {@link #warnDocumentResourceTypeIgnored()}.</p>
     *
     * @return The resource types to block, lower-cased, or an empty set if none are configured.
     */
    protected Set<String> getBlockedResourceTypes() {
        final String blockedResourceTypes = getInitParameter(BLOCKED_RESOURCE_TYPES_PROPERTY, null, String.class);
        if (StringUtil.isBlank(blockedResourceTypes)) {
            return Collections.emptySet();
        }
        final Set<String> resourceTypes = StreamUtil.split(blockedResourceTypes, ",")
                .get(stream -> stream.map(value -> value.trim().toLowerCase(Locale.ROOT))
                        .filter(StringUtil::isNotBlank)
                        .collect(Collectors.toCollection(LinkedHashSet::new)));
        // Fully consumed before the removal below, so the set is never modified while it is streamed.
        resourceTypes.stream().filter(resourceType -> !KNOWN_RESOURCE_TYPES.contains(resourceType)).forEach(this::warnUnknownResourceType);
        if (resourceTypes.remove(DOCUMENT_RESOURCE_TYPE)) {
            warnDocumentResourceTypeIgnored();
        }
        return resourceTypes;
    }

    /**
     * Reports a configured resource type that no browser engine reports, so it can never match.
     *
     * <p>Left in the returned set on purpose: this class parses its init parameters leniently, and the
     * value is inert anyway. The warning exists because the failure is otherwise completely silent - a
     * plural typo such as {@code images} blocks nothing, and the only other trace is the one-off
     * "Blocking these resource types" line, which a shared worker logs once for every client that goes
     * on to use it.</p>
     *
     * <p>A method of its own so it can be observed without capturing the log.</p>
     *
     * @param resourceType The unrecognized resource type.
     */
    protected void warnUnknownResourceType(final String resourceType) {
        logger.warn("Unknown resource type '{}' in {}: it matches no request, so it blocks nothing. Known resource types: {}", resourceType,
                BLOCKED_RESOURCE_TYPES_PROPERTY, KNOWN_RESOURCE_TYPES);
    }

    /**
     * Reports that {@code document} was dropped from the configured resource types.
     *
     * <p>Dropped rather than honoured because it is the page being crawled, not a resource on it:
     * blocking it aborts the navigation itself, so every single URL fails - as {@code net::ERR_FAILED}
     * on Chromium, {@code NS_ERROR_FAILURE} on Firefox and {@code Blocked by Web Inspector} on WebKit -
     * with nothing in the resulting access error pointing back at this setting. There is no crawl for
     * which honouring it would do something useful.</p>
     *
     * <p>A method of its own so it can be observed without capturing the log.</p>
     */
    protected void warnDocumentResourceTypeIgnored() {
        logger.warn("Ignoring the '{}' resource type in {}: it is the crawled page itself, so blocking it would fail every URL.",
                DOCUMENT_RESOURCE_TYPE, BLOCKED_RESOURCE_TYPES_PROPERTY);
    }

    /**
     * Applies the configured crawler timeouts to the page.
     *
     * <p>Only {@link #NAVIGATION_TIMEOUT_PROPERTY} is honoured here, and only for navigation. The
     * crawler's {@code connectionTimeout} and {@code soTimeout} are deliberately not mapped onto
     * Playwright's timeouts: both describe how long a single socket operation may take, while
     * Playwright's bound a whole browser operation, so reusing them would silently give a documented
     * setting a much stricter meaning than the one it was chosen for.</p>
     *
     * @param page The page.
     */
    protected void applyTimeouts(final Page page) {
        final Integer navigationTimeout = getInitParameter(NAVIGATION_TIMEOUT_PROPERTY, null, Integer.class);
        if (navigationTimeout != null && navigationTimeout > 0) {
            if (logger.isDebugEnabled()) {
                logger.debug("Setting the navigation timeout to {}ms", navigationTimeout);
            }
            page.setDefaultNavigationTimeout(navigationTimeout);
        }
    }

    /**
     * Closes the Playwright worker held by this instance (or decrements the shared-worker
     * reference count and closes the shared worker once no client references remain).
     *
     * <p>This method synchronizes on the same worker monitor as {@link #execute(RequestData)},
     * so it blocks until any in-flight {@code execute()} on this instance's page has finished before
     * tearing resources down. That wait has no timeout of its own; it is bounded only by whatever
     * navigation, load-state, content-wait and download timeouts are effectively in force for the
     * in-flight request (Playwright's own defaults, or the values set via {@link #downloadTimeout},
     * {@link #contentWaitDuration} and the related setters), so configuring those to very long or
     * effectively unlimited values lets a single slow request delay {@code close()} for just as long.</p>
     */
    @Override
    public void close() {
        // Idempotency guard - the very first action, before touching worker, any worker monitor, or
        // INITIALIZATION_LOCK. If another thread already began closing this instance, return
        // immediately as a no-op: that thread tears down exactly once (single-threaded from here) and
        // already waits for any in-flight execute(); a second concurrent close() has no useful work to
        // do, and duplicating the shared-refcount decrement is the bug this guard prevents. Do NOT
        // block waiting for the winner. Reset by init() so a re-init()'d instance can be closed again.
        if (!closeInvoked.compareAndSet(false, true)) {
            if (logger.isDebugEnabled()) {
                logger.debug("close() already invoked on this instance, skipping");
            }
            return;
        }

        if (worker == null) {
            if (logger.isDebugEnabled()) {
                logger.debug("Worker already null, nothing to close");
            }
            return;
        }

        final boolean isSharedWorker = usingSharedWorker;
        // Capture the same worker instance that execute() synchronizes on, before any teardown,
        // so close() contends on that exact monitor instead of racing an in-flight execute().
        final Tuple4<Playwright, Browser, BrowserContext, Page> workerRef = worker;

        if (logger.isDebugEnabled()) {
            logger.debug("Initiating Playwright worker cleanup (shared: {})", isSharedWorker);
        }

        try {
            synchronized (workerRef) {
                // Mark this instance closed before/alongside teardown so that any thread that is
                // currently inside, or next enters, execute()'s synchronized(currentWorker) block on this
                // same monitor observes it immediately.
                closed = true;

                if (isSharedWorker) {
                    // Worker monitor (workerRef, held above) THEN INITIALIZATION_LOCK - never the reverse
                    // order. See the lock-ordering invariant documented on INITIALIZATION_LOCK's
                    // declaration; do not hoist this out to acquire INITIALIZATION_LOCK first.
                    synchronized (INITIALIZATION_LOCK) {
                        final int refCount = SHARED_WORKER_REF_COUNT.decrementAndGet();
                        if (logger.isDebugEnabled()) {
                            logger.debug("Shared worker reference count decremented to: {}", refCount);
                        }

                        if (refCount <= 0) {
                            if (logger.isInfoEnabled()) {
                                logger.info("No more references to shared worker, closing resources");
                            }
                            close(worker.getValue1(), worker.getValue2(), worker.getValue3(), worker.getValue4());
                            SHARED_WORKER = null;
                            SHARED_WORKER_OWNER = null;
                            SHARED_WORKER_REF_COUNT.set(0);
                        } else {
                            if (logger.isDebugEnabled()) {
                                logger.debug("Shared worker still in use by {} other client(s), not closing", refCount);
                            }
                        }
                    }
                } else {
                    close(worker.getValue1(), worker.getValue2(), worker.getValue3(), worker.getValue4());
                }
            }
        } finally {
            worker = null;
            usingSharedWorker = false;
        }

        if (logger.isDebugEnabled()) {
            logger.debug("Playwright worker cleanup completed");
        }
    }

    /**
     * Runs the teardown on a background thread and waits up to {@link #closeTimeout} for it.
     *
     * <p>Note: if {@code closer} hangs past {@link #closeTimeout}, this method gives up waiting and
     * returns, but the abandoned daemon thread may still be running afterward. That is why there must
     * be only one such thread per Playwright instance - see {@link #close(Playwright, Browser,
     * BrowserContext, Page)} - since a second one would then be calling into the same, non-thread-safe
     * connection concurrently.</p>
     *
     * @param closer The runnable to close the worker.
     */
    protected void closeInBackground(final Runnable closer) {
        final CountDownLatch latch = new CountDownLatch(1);
        try {
            if (logger.isDebugEnabled()) {
                logger.debug("Starting background closer thread");
            }

            final Thread thread = new Thread(() -> {
                try {
                    closer.run();
                } catch (final Exception e) {
                    logger.warn("Failed to close Playwright component in background thread", e);
                }
                latch.countDown();
            }, "Playwright-Closer");
            thread.setDaemon(true);
            thread.start();
            if (!latch.await(closeTimeout, TimeUnit.SECONDS)) {
                logger.warn("The close process timed out after {}s", closeTimeout);
            }
        } catch (final InterruptedException e) {
            logger.warn("Interrupted while waiting for the close process to complete", e);
        } catch (final Exception e) {
            logger.warn("Unexpected error during Playwright component closure", e);
        }
    }

    /**
     * Closes the Playwright worker.
     *
     * @param playwright The Playwright instance.
     * @param browser The browser instance.
     * @param context The browser context.
     * @param page The page.
     */
    protected void close(final Playwright playwright, final Browser browser, final BrowserContext context, final Page page) {
        // Close all four components on ONE background thread, in order.
        //
        // Playwright's Java client is not thread-safe: a single Connection object holds the pending
        // request callbacks and the remote-object registry in plain HashMaps and hands them out with no
        // synchronization, so two threads must never call into the same Playwright instance at once.
        // Giving each component its own closer thread broke exactly that - every closer waited only
        // closeTimeout before giving up and returning, so a page.close() that hung past the timeout was
        // left running while the next closer began calling context.close() over the same connection.
        //
        // Closing them in sequence is also sufficient rather than merely safe: closing the context
        // closes its pages, and closing the browser closes its contexts, so a component that hangs is
        // still torn down by the one after it.
        closeInBackground(() -> {
            closeQuietly("Page", page, Page::close);
            closeQuietly("BrowserContext", context, BrowserContext::close);
            closeQuietly("Browser", browser, Browser::close);
            closeQuietly("Playwright", playwright, Playwright::close);
        });
    }

    /**
     * Closes one Playwright component, reporting - but not propagating - a failure.
     *
     * <p>The components are closed in sequence on a single thread, so a failure must not strand the
     * ones after it: the browser and driver processes are what actually leak when a step is skipped.</p>
     *
     * @param <T> The component type.
     * @param name The component name, for logging.
     * @param target The component, which may be {@code null}.
     * @param closer The close operation for the component.
     */
    protected <T> void closeQuietly(final String name, final T target, final Consumer<T> closer) {
        if (target == null) {
            return;
        }
        try {
            if (logger.isDebugEnabled()) {
                logger.debug("Closing {}...", name);
            }
            closer.accept(target);
        } catch (final Exception e) {
            logger.warn("Failed to close {}.", name, e);
        }
    }

    /**
     * Gets the browser type.
     *
     * @param playwright The Playwright instance.
     * @return The browser type.
     */
    protected BrowserType getBrowserType(final Playwright playwright) {
        if (logger.isDebugEnabled()) {
            logger.debug("Getting browser type for: {}", browserName);
        }
        final BrowserType browserType = switch (browserName) {
        case "firefox":
            yield playwright.firefox();
        case "webkit":
            yield playwright.webkit();
        case "chromium":
            yield playwright.chromium();
        default:
            throw new CrawlerSystemException("Unsupported browser: '" + browserName
                    + "'. Supported values are: 'chromium', 'firefox', or 'webkit'. Please check your browser configuration.");
        };
        if (logger.isDebugEnabled()) {
            logger.debug("Successfully obtained {} browser type", browserName);
        }
        return browserType;
    }

    /**
     * Adds an option.
     *
     * @param key The key.
     * @param value The value.
     */
    public void addOption(final String key, final String value) {
        options.put(key, value);
    }

    @Override
    public ResponseData execute(final RequestData request) {
        try {
            return execute(request, false);
        } catch (final UnreportedDocumentException e) {
            logger.debug("Loading the page again, with its requests intercepted from the start: {}",
                    UserInfoUtil.removeUserInfo(request.getUrl()), e);
            return execute(request, true);
        }
    }

    /**
     * Loads the URL of a request in the page of the worker.
     *
     * @param request The request data.
     * @param interceptFromStart Whether the requests of the page are intercepted before it is loaded.
     * @return The response data.
     */
    private ResponseData execute(final RequestData request, final boolean interceptFromStart) {
        rejectUserInfo(request.getUrl());
        if (worker == null) {
            if (closed) {
                // This instance was already closed and never re-init()'d since: reject immediately
                // instead of silently resurrecting it via auto-init. (Calling init() explicitly again
                // after close() is still supported and clears this flag - see init().)
                throw new CrawlerSystemException("PlaywrightClient has already been closed. URL: " + request.getUrl());
            }
            if (logger.isDebugEnabled()) {
                logger.debug("Worker not initialized, triggering init()");
            }
            init();
        }

        final String url = request.getUrl();
        if (logger.isDebugEnabled()) {
            logger.debug("Executing request - URL: {}, Method: {}", url, request.getMethod());
        }

        // Capture the volatile worker into a single local and use only that local below. A concurrent
        // close() may null the field at any moment; reading it once here means a race can only ever
        // produce a clean "already closed" error (when the capture reads null) instead of a raw NPE
        // from re-reading a field that close() nulled between the check above and the dereference.
        final Tuple4<Playwright, Browser, BrowserContext, Page> currentWorker = worker;
        if (currentWorker == null) {
            throw new CrawlerSystemException("PlaywrightClient has already been closed. URL: " + url);
        }

        addHttpCredentials(url, currentWorker);

        final AtomicReference<Response> responseRef = new AtomicReference<>();
        final AtomicReference<Download> downloadRef = new AtomicReference<>();

        // Create handler references for proper cleanup.
        //
        // Keep the LATEST main-frame navigation response rather than the first one. A server-side
        // redirect emits one response event per hop, so a first-wins handler captures the 3xx - which
        // carries neither content-type nor last-modified - and every field derived from it would then
        // describe the redirect instead of the resource the browser actually fetched. Restricting the
        // handler to navigation requests on the main frame keeps subresources (images, scripts, XHR)
        // from clobbering it in return.
        final Consumer<Download> downloadHandler = download -> downloadRef.compareAndSet(null, download);

        synchronized (currentWorker) {
            // Read under the monitor: the previous request may have replaced the page.
            final Page page = currentWorker.getValue4();
            final Consumer<Response> responseHandler = response -> {
                if (response.request().isNavigationRequest() && response.frame() == page.mainFrame()) {
                    responseRef.set(response);
                }
            };
            if (closed) {
                throw new CrawlerSystemException("PlaywrightClient has already been closed. URL: " + url);
            }

            // A crashed renderer or a disconnected browser cannot be navigated, and every operation
            // below would fail with an opaque Playwright error instead of saying what is wrong. Neither
            // is recoverable without recreating the worker, so report it plainly.
            if (page.isClosed() || !currentWorker.getValue2().isConnected()) {
                throw new CrawlerSystemException("The Playwright browser is no longer usable (it was closed or crashed). "
                        + "Restart the crawler so the browser is recreated. URL: " + url);
            }

            if (logger.isDebugEnabled()) {
                logger.debug("Acquired worker lock for URL: {}", url);
            }

            // Before the page is fetched, the same point in the request where the HTTP clients read it. It is
            // fetched with the browser context, so it takes the lock too: Playwright's objects must not be
            // used by two threads at a time.
            processRobotsTxt(url, currentWorker.getValue3());

            // The pages of a shared worker are set up with the headers of the client that built it
            final PlaywrightClient owner = usingSharedWorker ? SHARED_WORKER_OWNER : this;
            final ReloadLoopBreaker reloadLoopBreaker = new ReloadLoopBreaker(page);
            boolean failed = false;
            try {
                page.onRequest(reloadLoopBreaker);
                page.onResponse(responseHandler);
                page.onDownload(downloadHandler);
                owner.requestHeaderOrigins = owner.resolveRequestHeaderOrigins(page, url);
                if (interceptFromStart) {
                    reloadLoopBreaker.intercept();
                }

                if (logger.isDebugEnabled()) {
                    logger.debug("Download handler registered for potential file downloads");
                }

                final Response response;
                try {
                    if (logger.isDebugEnabled()) {
                        logger.debug("Accessing {}", url);
                    }
                    response = navigate(page, url);
                } catch (final Exception e) {
                    if (downloadRef.get() == null && !isDownloadNavigationFailure(e)) {
                        // A hard navigation failure - DNS/connection/TLS error, or a navigation timeout -
                        // can never turn into a download, so fail immediately. Waiting the full
                        // downloadTimeout here (the previous behaviour, which treated every navigation
                        // exception as a possible download) cost that timeout for every dead link, and a
                        // single PlaywrightClient instance serves every crawler thread, so the wait was
                        // paid serially across the whole crawl.
                        if (logger.isDebugEnabled()) {
                            logger.debug("Page navigation failed and is not a download: {}", e.getMessage());
                        }
                        throw new CrawlingAccessException("Failed to access the URL. URL: " + url, e);
                    }
                    if (logger.isDebugEnabled()) {
                        logger.debug("Page navigation was aborted for a download, waiting for it to start: {}", e.getMessage());
                    }
                    return waitForDownloadOrFail(page, request, responseRef, downloadRef, e);
                }

                // Playwright's navigate() legitimately returns null for some same-document navigations
                // (e.g. a hash-fragment-only change). Everything downstream (the debug log below and
                // createResponseData) dereferences this response, so surface a clean, catchable failure
                // here instead of letting it propagate as a raw NullPointerException. Must stay OUTSIDE
                // the catch above: CrawlingAccessException is a RuntimeException, so throwing it inside
                // that try would be swallowed and misrouted to the download fallback.
                if (response == null) {
                    throw new CrawlingAccessException("Failed to access the URL. Navigation returned no response. URL: " + url);
                }

                try {
                    if (logger.isDebugEnabled()) {
                        logger.debug("Waiting for LoadState: {}", renderedState);
                    }
                    waitForLoadState(page, renderedState);

                    if (logger.isDebugEnabled()) {
                        logger.debug("Page reached LoadState: {}", renderedState);
                    }
                } catch (final TimeoutError e) {
                    // Only a genuine LoadState timeout is handled here. Other PlaywrightExceptions (e.g.
                    // the page/browser having crashed or been closed) are deliberately NOT caught: the
                    // page is no longer in a state we can trust, so they should propagate as real
                    // failures instead of being treated as "content is fine, just slow to settle".
                    if (downloadRef.get() != null) {
                        // A download may have started as a side effect even though the load-state wait
                        // itself timed out (e.g. a JS-triggered download on a page that is also chatty).
                        if (logger.isDebugEnabled()) {
                            logger.debug("waitForLoadState failed but a download was already detected, "
                                    + "attempting to handle as file download: {}", e.getMessage());
                        }
                        return waitForDownloadOrFail(page, request, responseRef, downloadRef, e);
                    }
                    // No download has been detected YET at the instant of the timeout, but one may fire
                    // a moment later (e.g. a JS-triggered download that races the load-state timeout).
                    // Poll briefly - far shorter than downloadTimeout - before giving up. Tradeoff: this
                    // adds a small, bounded latency (at most LOAD_STATE_TIMEOUT_GRACE_PERIOD_MILLIS) to
                    // every load-state-timeout fallback, in exchange for catching downloads that surface
                    // just after the timeout is detected. Unlike waitForDownloadOrFail, a grace period
                    // that elapses with nothing detected must NOT fail: the page is still successfully
                    // loaded, so we fall through to returning that content.
                    final ResponseData gracePeriodDownload =
                            pollForDownload(page, request, responseRef, downloadRef, LOAD_STATE_TIMEOUT_GRACE_PERIOD_MILLIS);
                    if (gracePeriodDownload != null) {
                        if (logger.isDebugEnabled()) {
                            logger.debug("A download surfaced within the grace period after the LoadState timeout for URL: {}", url);
                        }
                        return gracePeriodDownload;
                    }
                    // No download fired: the page still navigated and rendered successfully, it just
                    // never reached the configured LoadState (e.g. NETWORKIDLE never fires for pages
                    // with persistent connections). Don't discard the successfully-loaded content.
                    logger.warn(
                            "Timed out waiting for LoadState '{}' on URL: {}. Falling back to the content " + "that was already loaded.",
                            renderedState, url, e);
                }

                if (contentWaitDuration > 0L) {
                    if (logger.isDebugEnabled()) {
                        logger.debug("Waiting {} ms before downloading the content.", contentWaitDuration);
                    }
                    // Not a sleep: a request that is intercepted is continued only while Playwright is waiting
                    page.waitForTimeout(contentWaitDuration);
                }

                if (logger.isDebugEnabled()) {
                    logger.debug("Loaded: Base URL: {}, Response URL: {}", url, UserInfoUtil.removeUserInfo(response.url()));
                }
                reloadLoopBreaker.hold();

                // navigate() returns the response of the document it started with. When that document
                // navigates itself away (location.replace, <meta http-equiv="refresh">) the body of that
                // response can no longer be read, and the page the browser ended up on is the one to
                // index. responseRef holds the latest main-frame navigation, so a later one replaces it.
                final Response loaded = responseRef.get() != null ? responseRef.get() : response;
                if (loaded != response && logger.isDebugEnabled()) {
                    logger.debug("The page navigated itself from {} to {}", UserInfoUtil.removeUserInfo(response.url()),
                            UserInfoUtil.removeUserInfo(loaded.url()));
                }
                // Such a navigation may turn out to be a download. Its response has no body to read, and
                // the file is where the page sent the browser, so index that.
                final Download download = downloadRef.get();
                if (loaded != response && download != null && download.url().equals(loaded.url())) {
                    return createResponseData(page, request, loaded, download);
                }
                try {
                    return createResponseData(page, request, loaded, null);
                } catch (final PlaywrightException e) {
                    // Interception that begins while the page is loading itself misses the requests already
                    // made. Playwright reports neither them nor their responses, so if the page ended up on
                    // one of those documents, the response held here is of one that is gone.
                    if (!interceptFromStart && reloadLoopBreaker.isStopping()) {
                        throw new UnreportedDocumentException(e);
                    }
                    throw e;
                }
            } catch (final ChildUrlsException | MaxLengthExceededException e) {
                // the page was loaded and then refused, so there is nothing wrong with it
                throw e;
            } catch (final RuntimeException | Error e) {
                // A failed request can leave the page in any state, such as with a reload or redirect loop
                // that still has a navigation to come, so it is not used again.
                failed = true;
                throw e;
            } finally {
                // Clean up event handlers to prevent memory leaks
                page.offRequest(reloadLoopBreaker);
                reloadLoopBreaker.remove();
                page.offResponse(responseHandler);
                page.offDownload(downloadHandler);

                if (logger.isDebugEnabled()) {
                    logger.debug("Resetting page to about:blank");
                }
                if (failed || !resetPage(page)) {
                    replacePage(currentWorker);
                }
                closeExtraPages(currentWorker.getValue4());
                owner.requestHeaderOrigins = Collections.emptySet();
            }
        }
    }

    /**
     * Navigates the page to the given URL and returns the main-resource response.
     *
     * <p>Extracted as its own protected method (rather than calling {@link Page#navigate(String)}
     * directly from {@link #execute(RequestData)}) purely as a test seam, so tests can simulate a
     * {@code null} response - which Playwright's API permits for some same-document navigations - without
     * needing a real page that performs such a navigation.</p>
     *
     * @param page The page.
     * @param url The URL to navigate to.
     * @return The main-resource response, or {@code null} for a same-document navigation.
     */
    protected Response navigate(final Page page, final String url) {
        return page.navigate(url);
    }

    /**
     * Waits for the page to reach the given load state.
     *
     * <p>Applies {@link #RENDERED_STATE_TIMEOUT_PROPERTY} when it is configured, so this wait can be
     * bounded without capping navigation as {@link Page#setDefaultTimeout(double)} would.</p>
     *
     * <p>Extracted as its own protected method (rather than calling {@link Page#waitForLoadState(LoadState)}
     * directly from {@link #execute(RequestData)}) purely as a test seam, so tests can simulate a
     * non-timeout {@link com.microsoft.playwright.PlaywrightException} (e.g. a page/browser crash) without
     * needing a real race against Playwright's internals.</p>
     *
     * @param page The page.
     * @param state The load state to wait for.
     */
    protected void waitForLoadState(final Page page, final LoadState state) {
        if (renderedStateTimeout > 0L) {
            page.waitForLoadState(state, new Page.WaitForLoadStateOptions().setTimeout(renderedStateTimeout));
            return;
        }
        page.waitForLoadState(state);
    }

    /**
     * Determines whether a failure thrown by {@link #navigate(Page, String)} means the navigation was
     * aborted because the target is a download, rather than because the target could not be reached.
     *
     * <p>All three browsers abort in-page navigation when the response turns out to be a download, so
     * the only way to tell "this is a file, wait for the download" apart from "this URL is dead" is the
     * failure itself. Anything that is not recognised here is treated as a hard failure and reported
     * immediately instead of waiting {@link #downloadTimeout} for a download that will never start.</p>
     *
     * @param failure The failure thrown by the navigation attempt.
     * @return {@code true} if the navigation was aborted in favour of a download.
     */
    protected boolean isDownloadNavigationFailure(final Throwable failure) {
        Throwable current = failure;
        for (int depth = 0; current != null && depth < MAX_CAUSE_DEPTH; depth++) {
            final String message = current.getMessage();
            if (message != null && (message.contains(DOWNLOAD_STARTING_MARKER) || message.contains(NAVIGATION_ABORTED_MARKER))) {
                return true;
            }
            final Throwable cause = current.getCause();
            if (cause == current) {
                break;
            }
            current = cause;
        }
        return false;
    }

    /**
     * Waits for a download to be detected (via the {@code responseRef}/{@code downloadRef} handlers
     * registered in {@link #execute(RequestData)}), or fails with a {@link CrawlingAccessException}
     * if none is detected within {@link #downloadTimeout}.
     *
     * <p>This is used when the browser reports an in-page navigation failure that may actually be a
     * file download (Chromium/Firefox/WebKit abort in-page navigation when the target triggers a
     * download), or when a download was detected as a side effect of an otherwise-failed load-state
     * wait.</p>
     *
     * @param page The page.
     * @param request The request data.
     * @param responseRef A reference populated by the page's {@code onResponse} handler, if any.
     * @param downloadRef A reference populated by the page's {@code onDownload} handler, if any.
     * @param cause The exception that triggered this fallback, used as the cause of the thrown
     *            {@link CrawlingAccessException} if no download is detected.
     * @return The response data for the detected download.
     */
    protected ResponseData waitForDownloadOrFail(final Page page, final RequestData request, final AtomicReference<Response> responseRef,
            final AtomicReference<Download> downloadRef, final Exception cause) {
        final ResponseData responseData = pollForDownload(page, request, responseRef, downloadRef, downloadTimeout * 1000L);
        if (responseData != null) {
            return responseData;
        }

        final Response response = responseRef.get();
        final Download download = downloadRef.get();
        if (logger.isDebugEnabled()) {
            logger.debug("Failed to access URL - response: {}, download: {}", response != null, download != null);
        }
        final String errorDetails = "URL: " + request.getUrl() + ", Response received: " + (response != null) + ", Download started: "
                + (download != null) + ", Timeout: " + downloadTimeout + "s";
        throw new CrawlingAccessException("Failed to access the URL. " + errorDetails, cause);
    }

    /**
     * Polls for a download to be detected (via the {@code responseRef}/{@code downloadRef} handlers
     * registered in {@link #execute(RequestData)}), driving Playwright's event loop with
     * {@link Page#waitForTimeout(double)} using a progressive backoff, for up to {@code maxWaitMillis}.
     *
     * <p>Shared by both {@link #waitForDownloadOrFail} (called with the full {@link #downloadTimeout}
     * once a download is known to be in progress) and {@link #execute(RequestData)}'s short grace-poll
     * after a LoadState timeout (called with {@link #LOAD_STATE_TIMEOUT_GRACE_PERIOD_MILLIS}). This
     * method itself never fails on timeout - it returns {@code null} so the caller can decide whether a
     * miss is a hard failure or a graceful fall-back.</p>
     *
     * <p>A {@code maxWaitMillis} of zero or less means "do not wait": only a download that has already
     * been observed is reported, and anything still in flight counts as a miss.</p>
     *
     * @param page The page.
     * @param request The request data.
     * @param responseRef A reference populated by the page's {@code onResponse} handler, if any.
     * @param downloadRef A reference populated by the page's {@code onDownload} handler, if any.
     * @param maxWaitMillis The maximum time to poll, in milliseconds. Zero or less does not wait at all.
     * @return The response data for the detected download, or {@code null} if a response and a download
     *         were not both observed within {@code maxWaitMillis}.
     */
    protected ResponseData pollForDownload(final Page page, final RequestData request, final AtomicReference<Response> responseRef,
            final AtomicReference<Download> downloadRef, final long maxWaitMillis) {
        final long startTime = System.currentTimeMillis();
        // Playwright reads a timeout of exactly 0 as "no timeout at all", so passing a non-positive
        // maxWaitMillis straight through would wait forever rather than not wait at all. That is not a
        // wait anyone can escape: it happens while execute() holds the monitor of the worker, so the crawl and
        // close() both block on it for good. Treat "do not wait" as exactly that, and let the caller
        // report the miss - which is what a zero timeout did before this wait became Playwright-native.
        if (maxWaitMillis > 0L) {
            try {
                // waitForCondition drives Playwright's event loop (so the onResponse/onDownload handlers
                // registered by execute() can fire) and re-evaluates the condition on every event, so it
                // returns as soon as the download surfaces instead of on a fixed poll boundary.
                page.waitForCondition(() -> responseRef.get() != null && downloadRef.get() != null,
                        new Page.WaitForConditionOptions().setTimeout(maxWaitMillis));
            } catch (final TimeoutError e) {
                // Expected: no download showed up in time. Not an error here - the caller decides whether
                // a miss is fatal (waitForDownloadOrFail) or a graceful fall-back (the LoadState grace
                // poll).
                if (logger.isDebugEnabled()) {
                    logger.debug("No download was detected within {}ms for URL: {}", maxWaitMillis, request.getUrl());
                }
            } catch (final PlaywrightException e) {
                // The page is closed or has crashed, so no further event can arrive. Give up immediately
                // and let the caller report the original failure. This must NOT be retried in a loop: the
                // previous hand-rolled poll swallowed exactly this exception without sleeping, which
                // turned the wait into a busy loop that burned a core for the whole timeout (measured at
                // ~22,000 iterations per second against a closed page).
                logger.warn("Could not wait for a download on URL: {}", request.getUrl(), e);
            }
        }
        if (logger.isDebugEnabled()) {
            final long elapsed = System.currentTimeMillis() - startTime;
            logger.debug("Download wait completed after {}ms, maxWait: {}ms", elapsed, maxWaitMillis);
        }

        final Response response = responseRef.get();
        final Download download = downloadRef.get();
        if (response != null && download != null) {
            if (logger.isDebugEnabled()) {
                logger.debug("Downloaded:  URL: {}", UserInfoUtil.removeUserInfo(response.url()));
            }
            return createResponseData(page, request, response, download);
        }
        return null;
    }

    /**
     * Resets the page.
     *
     * @param page The page.
     * @return {@code false} if the page could not be reset.
     */
    protected boolean resetPage(final Page page) {
        try {
            if (logger.isDebugEnabled()) {
                logger.debug("Resetting page to blank state");
            }
            page.navigate("about:blank");
            page.waitForLoadState(LoadState.LOAD);
            if (logger.isDebugEnabled()) {
                logger.debug("Page reset completed successfully");
            }
            return true;
        } catch (final Exception e) {
            logger.warn("Could not reset a page.", e);
            return false;
        }
    }

    /**
     * Closes any page the crawled document opened alongside the one this client drives.
     *
     * <p>A {@code window.open()} call - or a {@code target="_blank"} navigation - creates a real page in
     * the same browser context, and nothing else ever closes it: navigating back to {@code about:blank}
     * only resets the page we drive. Over a long crawl those pages accumulate, each holding a renderer
     * process, until the context is closed. Verified against Chromium: two {@code window.open()} calls
     * take the context from one page to three, and it stays at three across a reset.</p>
     *
     * <p>They are closed after the request completes rather than as they appear, so a site that routes
     * a navigation or a download through a popup still gets to finish it.</p>
     *
     * <p>Every page in this context other than the one passed in was opened by the document, so no page
     * in use can be caught by this. The context has exactly one page of its own - {@code newPage()} is
     * called once, when the worker is created - and a shared worker does not change that: every client
     * using it holds the very same {@code Page} instance, and {@link #execute(RequestData)} calls this
     * while holding the monitor of the worker, so no other client can be mid-request on it.</p>
     *
     * <p>Deliberately not narrowed to {@link Page#opener()}: a popup opened by a popup reports the popup
     * as its opener, so filtering on it would leak exactly the pages that nest. (It would not buy
     * anything either - verified against Chromium, {@code opener()} still reports the opener even for a
     * popup opened with {@code noopener}, so it identifies no page that this does not.)</p>
     *
     * @param page The page this client drives, which is left open.
     */
    protected void closeExtraPages(final Page page) {
        try {
            for (final Page openedPage : page.context().pages()) {
                if (openedPage != page && !openedPage.isClosed()) {
                    if (logger.isDebugEnabled()) {
                        logger.debug("Closing a page opened by the crawled document: {}", UserInfoUtil.removeUserInfo(openedPage.url()));
                    }
                    openedPage.close();
                }
            }
        } catch (final Exception e) {
            logger.warn("Could not close the pages opened by the crawled document.", e);
        }
    }

    /**
     * Creates a response data.
     *
     * @param page The page.
     * @param request The request data.
     * @param response The response.
     * @param download The download.
     * @return The response data.
     */
    protected ResponseData createResponseData(final Page page, final RequestData request, final Response response,
            final Download download) {
        if (logger.isDebugEnabled()) {
            logger.debug("Creating ResponseData for URL: {}", UserInfoUtil.removeUserInfo(response.url()));
        }

        final ResponseData responseData = new ResponseData();

        final String originalUrl = request.getUrl();
        // For a download, the captured response describes the navigation the browser aborted, while
        // download.url() is the URL the bytes were actually fetched from. Record and filter on that one.
        final String url = download != null ? download.url() : response.url();
        if (!originalUrl.equals(url)) {
            // The browser follows a redirect by itself, so a Location that carries a user name and password
            // reaches this point although the requested URL passed rejectUserInfo(). Refuse it here as well,
            // before the URL is logged or becomes the URL of the document.
            rejectUserInfo(url);
            final CrawlerContext context = CrawlingParameterUtil.getCrawlerContext();
            if (context != null) {
                final UrlFilter urlFilter = context.getUrlFilter();
                if (urlFilter != null && !urlFilter.match(url)) {
                    if (logger.isDebugEnabled()) {
                        logger.debug("{} is not a target URL", url);
                    }
                    throw new ChildUrlsException(Collections.emptySet(), "#crawledUrlNotTarget");
                }
            }
            checkRedirectTargetRobotsTxt(originalUrl, url, page.context());
            logger.info("Crawled URL: {} -> {}", originalUrl, url);
        }

        responseData.setUrl(url);
        responseData.setMethod(request.getMethod().name());

        final String charSet = getCharSet(response);
        responseData.setCharSet(charSet);
        final int statusCode = getStatusCode(response);
        responseData.setHttpStatusCode(statusCode);
        responseData.setLastModified(getLastModified(response));

        if (logger.isDebugEnabled()) {
            logger.debug("Response - StatusCode: {}, CharSet: {}, LastModified: {}", statusCode, charSet, responseData.getLastModified());
        }

        // Read the headers once: every headersArray() call is a round trip to the browser process.
        final List<HttpHeader> headerLines = response.headersArray();
        final Map<String, String> headers = toHeaderMap(headerLines);
        headers.forEach(responseData::addMetaData);
        // every line of a repeated header, such as two X-Robots-Tag lines
        headerLines.forEach(header -> responseData.addHeader(header.name, header.value));
        responseData.setFileName(getResourceFileName(url, headers));
        // what the HTTP clients check before they read the body: the limit of the type the response declares
        final long declaredLimit = getContentLengthLimit(getDeclaredMimeType(headers));

        if (logger.isDebugEnabled()) {
            logger.debug("Response headers count: {}", headers.size());
        }

        if (statusCode >= 400) {
            if (logger.isDebugEnabled()) {
                logger.debug("Error status code {}, returning empty response body", statusCode);
            }
            // The body is not kept, but the size the server declared for it is what a failure URL records.
            responseData.setContentLength(getDeclaredContentLength(headers));
            responseData.setResponseBody(new byte[0]);
            responseData.setMimeType(getContentType(response));
        } else if (download == null && isDeclaredContentLengthSkipped(headers, declaredLimit)) {
            // the content is not wanted, so it is not fetched either
            responseData.setContentLength(getDeclaredContentLength(headers));
            responseData.setResponseBody(new byte[0]);
            responseData.setMimeType(getContentType(response));
        } else if (download == null) {
            // Check the declared length first: response.body() materialises the whole body in the heap,
            // so for a server that declares an over-limit length there is no reason to fetch it at all.
            checkDeclaredContentLength(headers, url, declaredLimit);
            final byte[] body = restoreResponseBody(page, headers.get("content-type"), response.body());
            final byte[] responseBody = getMimeTypeHelper().map(mimeTypeHelper -> {
                final String filename = getFilename(url);
                try (final InputStream in = new ByteArrayInputStream(body)) {
                    final String contentType = mimeTypeHelper.getContentType(in, filename);
                    responseData.setMimeType(contentType);
                    if (logger.isDebugEnabled()) {
                        logger.debug("filename:{} content-type:{}", filename, contentType);
                    }
                    if ("text/html".equals(contentType)) {
                        try {
                            final String content = page.content();
                            if (logger.isDebugEnabled()) {
                                logger.debug("html content: {}", content);
                            }
                            // Not charSet: the header's charset is not what the bytes will be read back
                            // with once the document declares one of its own.
                            final Pair<byte[], String> encoded = encodeContent(content);
                            responseData.setCharSet(encoded.getSecond());
                            return encoded.getFirst();
                        } catch (final Exception e) {
                            if (logger.isDebugEnabled()) {
                                logger.debug("Could not get a content from page.", e);
                            }
                        }
                    }
                } catch (final IOException e) {
                    logger.warn("Failed to read response body for MIME type detection from URL: {}", url, e);
                }
                return body;
            }).orElse(body);
            responseData.setContentLength(responseBody.length);
            if (Method.HEAD != request.getMethod()) {
                responseData.setResponseBody(responseBody);
            }
        } else {
            if (logger.isDebugEnabled()) {
                logger.debug("Processing file download for URL: {}", url);
            }
            try {
                if (logger.isDebugEnabled()) {
                    logger.debug("Saving download to temporary file");
                }
                final File tempFile = createTempFile("fess-crawler-playwright-", ".tmp", null);
                download.saveAs(tempFile.toPath());
                responseData.setContentLength(tempFile.length());

                if (logger.isDebugEnabled()) {
                    logger.debug("Download saved to: {}, size: {} bytes", tempFile.getAbsolutePath(), tempFile.length());
                }

                getMimeTypeHelper().ifPresent(mimeTypeHelper -> {
                    final String filename = getDownloadFilename(download, url);
                    try (final InputStream in = new FileInputStream(tempFile)) {
                        final String contentType = mimeTypeHelper.getContentType(in, filename);
                        responseData.setMimeType(contentType);
                        if (logger.isDebugEnabled()) {
                            logger.debug("filename:{} content-type:{}", filename, contentType);
                        }
                    } catch (final IOException e) {
                        logger.warn("Failed to read downloaded file for MIME type detection: {}", tempFile.getAbsolutePath(), e);
                    }
                });
                responseData.setResponseBody(tempFile, true);
            } finally {
                download.delete();
            }
        }

        if (logger.isDebugEnabled()) {
            logger.debug("ResponseData created successfully - ContentLength: {}, MimeType: {}", responseData.getContentLength(),
                    responseData.getMimeType());
        }

        // The limits were read by AbstractCrawlerClient.init() and the ContentLengthHelper but never enforced
        // here, so this client indexed content the rest of the crawler would have rejected. The type is the
        // one the content turned out to have, as for the HTTP clients.
        try {
            checkContentLength(responseData, getContentLengthLimit(responseData.getMimeType()), responseData.getUrl());
            if (responseData.isOverMaxContentLength() && Method.HEAD != request.getMethod()) {
                // skipContentOverMaxLength: the resource is returned without its content
                responseData.setResponseBody(new byte[0]);
            }
        } catch (final MaxLengthExceededException e) {
            // A download has already been written to a temp file and handed to responseData, and the
            // caller never sees the instance when this throws - CrawlerThread only closes what execute()
            // returned - so nothing else would ever delete it. Release it here instead of leaving it on
            // disk for the lifetime of the machine (createTempFile does not register deleteOnExit).
            CloseableUtil.closeQuietly(responseData);
            throw e;
        }

        return responseData;
    }

    /**
     * Gets the filename from the URL.
     *
     * @param url The URL.
     * @return The filename.
     */
    protected String getFilename(final String url) {
        if (StringUtil.isBlank(url)) {
            return null;
        }
        final String[] values = StringUtils.splitPreserveAllTokens(url, '/');
        final String value = values[values.length - 1].split("#")[0].split("\\?")[0];
        if (StringUtil.isBlank(value)) {
            return "index.html";
        }
        return value;
    }

    /**
     * Gets the length the response declares in its {@code Content-Length} header, which is all the size
     * known for an error response whose body is not read.
     *
     * @param headers The response headers, keyed by lower-case name.
     * @return The declared length, or 0 when the header is missing or is not a non-negative number.
     */
    protected long getDeclaredContentLength(final Map<String, String> headers) {
        final String contentLength = headers.get("content-length");
        if (StringUtil.isBlank(contentLength)) {
            return 0;
        }
        try {
            return Math.max(0, Long.parseLong(contentLength.trim()));
        } catch (final NumberFormatException e) {
            if (logger.isDebugEnabled()) {
                logger.debug("Could not parse the content-length header '{}'", contentLength);
            }
            return 0;
        }
    }

    /**
     * Gets the MIME type that the response declares, as far as it tells what the content is.
     * {@code application/octet-stream} says nothing about it, since the type that the content is found to have
     * is the one whose limit applies.
     *
     * @param headers The response headers, keyed by lower-case name.
     * @return The MIME type without parameters, or null if the response declares none that tells the content.
     */
    protected String getDeclaredMimeType(final Map<String, String> headers) {
        final String contentType = headers.get("content-type");
        if (StringUtil.isBlank(contentType)) {
            return null;
        }
        final String mimeType = contentType.split(";")[0].trim();
        return mimeType.isEmpty() || APPLICATION_OCTET_STREAM.equalsIgnoreCase(mimeType) ? null : mimeType;
    }

    /**
     * Gets the length over which a resource is too long: the smaller of {@code maxContentLength} and the limit
     * that the ContentLengthHelper has for the MIME type. While the type is not known the largest limit of any
     * type is used, so that a resource is never refused for a limit lower than that of the type it turns out to be.
     *
     * @param mimeType The MIME type, or null if it is not known.
     * @return The limit in bytes, or Long.MAX_VALUE if there is none.
     */
    protected long getContentLengthLimit(final String mimeType) {
        long limit = maxContentLength != null ? maxContentLength.longValue() : Long.MAX_VALUE;
        final Optional<ContentLengthHelper> contentLengthHelper = getContentLengthHelper();
        if (contentLengthHelper.isPresent()) {
            limit = Math.min(limit, StringUtil.isBlank(mimeType) ? contentLengthHelper.get().getMaxLength()
                    : contentLengthHelper.get().getMaxLength(mimeType));
        }
        return limit;
    }

    /**
     * Tells whether the response declares a length over the limit and the resource is to be returned without its
     * content.
     *
     * @param headers The response headers.
     * @param limit The limit in bytes.
     * @return true if the body is not to be fetched.
     */
    protected boolean isDeclaredContentLengthSkipped(final Map<String, String> headers, final long limit) {
        return skipContentOverMaxLength && getDeclaredContentLength(headers) > limit;
    }

    /**
     * Fails before the body is fetched when the response declares a length over the limit.
     *
     * @param headers The response headers.
     * @param url The URL, for the failure message.
     * @param limit The limit in bytes.
     */
    protected void checkDeclaredContentLength(final Map<String, String> headers, final String url, final long limit) {
        final String contentLength = headers.get("content-length");
        if (StringUtil.isBlank(contentLength)) {
            return;
        }
        try {
            final long declaredLength = Long.parseLong(contentLength.trim());
            if (declaredLength > limit) {
                throw createMaxLengthExceededException(declaredLength, limit, url);
            }
        } catch (final NumberFormatException e) {
            // A malformed header is not something to fail on: checkContentLength() still bounds the
            // content once the actual length is known.
            if (logger.isDebugEnabled()) {
                logger.debug("Could not parse the content-length header '{}' of {}", contentLength, url);
            }
        }
    }

    /**
     * Gets the filename to use for MIME type detection of a downloaded file.
     *
     * <p>Prefers the name the browser derived from the response (its {@code Content-Disposition}
     * header, falling back to the URL path), because the download URL frequently carries no usable
     * name at all - {@code /download?id=123} yields no extension for the detector to work with, while
     * the suggested filename for the same response is the real {@code report.pdf}.</p>
     *
     * @param download The download.
     * @param url The URL the download was fetched from, used when no filename was suggested.
     * @return The filename.
     */
    protected String getDownloadFilename(final Download download, final String url) {
        final String suggestedFilename = download.suggestedFilename();
        if (StringUtil.isNotBlank(suggestedFilename)) {
            return suggestedFilename;
        }
        return getFilename(url);
    }

    /**
     * Gets the file name of the resource as the HTTP clients do: the one that Content-Disposition declares, or else
     * that of the URL. The name that the browser suggests for a download is not used, because it is one of its own
     * making when the response declares none, such as download.pdf, and it ignores the fileNameEncoding parameter.
     *
     * @param url The URL the resource was fetched from.
     * @param headers The response headers, keyed by lower-case name.
     * @return The file name, or null if the resource has none.
     */
    protected String getResourceFileName(final String url, final Map<String, String> headers) {
        return getHttpFileName(headers.get("content-disposition"), url);
    }

    /**
     * Gets the MimeTypeHelper.
     *
     * @return The MimeTypeHelper.
     */
    protected Optional<MimeTypeHelper> getMimeTypeHelper() {
        return Optional.ofNullable(crawlerContainer.getComponent("mimeTypeHelper"));
    }

    /**
     * Gets the ContentLengthHelper, which holds the maximum content length of each MIME type.
     *
     * @return The ContentLengthHelper, empty when there is no container to ask.
     */
    protected Optional<ContentLengthHelper> getContentLengthHelper() {
        // A client built directly rather than through the container has no limit but maxContentLength.
        if (crawlerContainer == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(crawlerContainer.getComponent("contentLengthHelper"));
    }

    /**
     * Gets the RobotsTxtHelper.
     *
     * @return The RobotsTxtHelper, empty when the container has none registered.
     */
    protected Optional<RobotsTxtHelper> getRobotsTxtHelper() {
        // A client built directly rather than through the container - the standalone use the README
        // shows - has no container to ask. robots.txt is then not processed, which is a smaller loss
        // than failing every page over it.
        if (crawlerContainer == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(crawlerContainer.getComponent("robotsTxtHelper"));
    }

    /**
     * Checks a URL against the robots.txt of its origin, before the page is fetched.
     *
     * <p>Whether a crawl obeys robots.txt must not depend on which client a crawl configuration routed
     * it to. robots.txt is therefore resolved by
     * {@link RobotsTxtHelper#checkRobotsTxt(CrawlerContext, String, String, RobotsTxtFetcher, RobotsTxtPolicy)},
     * as the HTTP clients do: once per origin, with redirects followed by the helper, the status code read
     * as RFC 9309 describes and the longest matching rule deciding. This client only supplies the fetch,
     * {@link #fetchRobotsTxt(String, String, BrowserContext)}.</p>
     *
     * <p>Nothing is checked without a crawl context for the current thread, when the crawl configuration
     * turns robots.txt off, or when no RobotsTxtHelper is available.</p>
     *
     * @param url The URL about to be crawled.
     * @param browserContext The context to fetch robots.txt with.
     * @throws RobotsTxtDisallowedException If robots.txt does not allow the URL.
     * @throws RobotsTxtUnavailableException If robots.txt is unavailable and the URL should be retried later.
     */
    protected void processRobotsTxt(final String url, final BrowserContext browserContext) {
        processRobotsTxt(url, url, browserContext);
    }

    private void processRobotsTxt(final String url, final String crawledUrl, final BrowserContext browserContext) {
        // The per-origin state robots.txt is resolved into lives on the crawl context, so there is nothing
        // to check against without one.
        final CrawlerContext crawlerContext = CrawlingParameterUtil.getCrawlerContext();
        if (crawlerContext == null) {
            return;
        }
        // Read the parameter instead of pushing it into the helper the way the HTTP clients do: the
        // helper can be a container singleton, and switching it off for one crawl configuration must not
        // switch it off for every client sharing it.
        if (!getInitParameter(HcHttpClient.ROBOTS_TXT_ENABLED_PROPERTY, Boolean.TRUE, Boolean.class).booleanValue()) {
            return;
        }
        final RobotsTxtHelper robotsTxtHelper = getRobotsTxtHelper().orElse(null);
        if (robotsTxtHelper == null || !robotsTxtHelper.isEnabled()) {
            if (logger.isDebugEnabled()) {
                logger.debug("Not processing robots.txt for {}: no RobotsTxtHelper is available.", url);
            }
            return;
        }

        final RobotsTxtPolicy policy = new RobotsTxtPolicy(true, true,
                getInitParameter(HcHttpClient.ROBOTS_TXT_ALLOW_ON_UNAVAILABLE_PROPERTY, Boolean.FALSE, Boolean.class).booleanValue(),
                getInitParameter(HcHttpClient.ROBOTS_TXT_MAX_RETRIES_PROPERTY, crawlerContext.getRobotsTxtMaxRetries(), Integer.class)
                        .intValue());
        // Matched against the user agent the crawl sends, which is the one the browser context carries.
        final String userAgent = getInitParameter(HcHttpClient.USER_AGENT_PROPERTY, null, String.class);
        robotsTxtHelper.checkRobotsTxt(crawlerContext, url, userAgent,
                robotsTxtUrl -> fetchRobotsTxt(robotsTxtUrl, crawledUrl, browserContext), policy);
    }

    /**
     * Applies robots.txt to the URL that the browser was led to. It follows a redirect by itself, so only the
     * requested URL has been checked. The page has been requested by then, but it is not returned: it is left
     * out like a redirect to a URL out of the crawl, since the requested URL itself is allowed.
     *
     * <p>A robots.txt that cannot be read, or one that does not allow a visit at this time, is treated the same
     * way. The crawler would otherwise take it for the robots.txt of the requested URL and queue that URL
     * again, to be requested and redirected over and over while the other site is backed off.</p>
     *
     * @param requestedUrl The requested URL.
     * @param url The URL of the response.
     * @param browserContext The context to fetch robots.txt with.
     * @throws ChildUrlsException If robots.txt does not allow the URL, or cannot tell whether it does.
     */
    protected void checkRedirectTargetRobotsTxt(final String requestedUrl, final String url, final BrowserContext browserContext) {
        // The two URLs may write the crawled site differently, such as with 127.1 and 127.0.0.1
        final PlaywrightClient owner = usingSharedWorker ? SHARED_WORKER_OWNER : this;
        final String origin = toOrigin(url);
        final boolean crawledSite = owner != null && origin != null && owner.requestHeaderOrigins.contains(origin);
        try {
            processRobotsTxt(url, crawledSite ? url : requestedUrl, browserContext);
        } catch (final RobotsTxtDisallowedException | RobotsTxtUnavailableException | RobotsTxtVisitTimeException e) {
            logger.info("robots.txt keeps {} out, which {} led to: {}", url, requestedUrl, e.getClass().getSimpleName());
            throw new ChildUrlsException(Collections.emptySet(), "#robotsTxtDisallowed");
        }
    }

    /**
     * Returns whether robots.txt at a URL has to be sent to the proxy as a plain request. The requests of the
     * browser context, unlike those of its pages, ask the proxy for a tunnel even for http, which a proxy
     * usually allows only for https. The refusal would read as a site without a robots.txt.
     *
     * @param url The URL.
     * @return true for an http URL that goes through the proxy.
     */
    protected boolean isForwardedByProxy(final String url) {
        final String proxyHost = getInitParameter(HcHttpClient.PROXY_HOST_PROPERTY, null, String.class);
        // The HTTP client needs a port and speaks to an HTTP proxy only, so anything else is left to the browser
        if (StringUtils.isBlank(proxyHost) || proxyHost.contains("://")
                || getInitParameter(HcHttpClient.PROXY_PORT_PROPERTY, null, Integer.class) == null) {
            return false;
        }
        final Matcher matcher = URL_ORIGIN_PATTERN.matcher(url);
        if (!matcher.find() || !"http".equalsIgnoreCase(matcher.group(1))) {
            return false;
        }
        final String bypass = getInitParameter(PROXY_BYPASS_PROPERTY, null, String.class);
        if (bypass == null) {
            return true;
        }
        // as the browser context reads proxyBypass: each entry stands for a domain and its subdomains
        final String host = "." + matcher.group(2).toLowerCase(Locale.ROOT);
        return Arrays.stream(bypass.split(","))
                .map(entry -> entry.trim().toLowerCase(Locale.ROOT))
                .filter(entry -> !entry.isEmpty())
                .noneMatch(entry -> host.endsWith(entry.startsWith(".") ? entry : "." + entry));
    }

    /**
     * Fetches a robots.txt URL with the HTTP client, which sends an http URL to a proxy as it is. The client is
     * set up with the parameters of the crawl, except for what must not happen or be sent here.
     *
     * @param params The parameters of the client that built the browser.
     * @param authentications The authentications of that client.
     * @param robotsTxtUrl The robots.txt URL.
     * @param sendRequestHeaders Whether the configured request headers go to the site of this URL.
     * @return The response.
     * @throws IOException If robots.txt cannot be fetched.
     */
    private RobotsTxtResponse fetchRobotsTxtThroughProxy(final Map<String, Object> params, final WebAuthenticationConfig[] authentications,
            final String robotsTxtUrl, final boolean sendRequestHeaders) throws IOException {
        final Map<String, Object> clientParams = new HashMap<>(params);
        // A form login runs when the client is initialized, and the browser context has already logged in. Without
        // credentials for the proxy, the HTTP client offers it those of an authentication without a hostname.
        final boolean proxyHasCredentials = params.get(HcHttpClient.PROXY_CREDENTIALS_PROPERTY) != null;
        clientParams.put(HcHttpClient.AUTHENTICATIONS_PROPERTY,
                Arrays.stream(authentications)
                        .filter(a -> a.getAuthSchemeType() != AuthSchemeType.FORM)
                        .filter(a -> proxyHasCredentials || StringUtil.isNotBlank(a.getHost()))
                        .toArray(WebAuthenticationConfig[]::new));
        if (!sendRequestHeaders) {
            clientParams.remove(HcHttpClient.REQUEST_HEADERS_PROPERTY);
        }
        // Otherwise the HTTP client bypasses the proxy for the hosts of http.nonProxyHosts, unlike the browser
        clientParams.put(HcHttpClient.NON_PROXY_HOSTS_PROPERTY, StringUtil.EMPTY);
        // The HTTP client waits for a response forever by default
        clientParams.putIfAbsent(HcHttpClient.CONNECTION_TIMEOUT_PROPERTY, ROBOTS_TXT_PROXY_TIMEOUT);
        clientParams.putIfAbsent(HcHttpClient.SO_TIMEOUT_PROPERTY, ROBOTS_TXT_PROXY_TIMEOUT);

        final ContentLengthHelper lengthHelper = new ContentLengthHelper();
        lengthHelper.setDefaultMaxLength(getContentLengthLimit("text/plain"));
        try (final Hc5HttpClient client = new Hc5HttpClient()) {
            client.setInitParameterMap(clientParams);
            client.contentLengthHelper = lengthHelper;
            client.init();
            return client.fetchRobotsTxt(robotsTxtUrl);
        }
    }

    /**
     * Fetches a robots.txt URL once, without following redirects.
     *
     * <p>Fetched through the browser context, so it goes out over the same proxy, credentials, TLS
     * settings and user agent as the crawl itself, except for an http URL behind a proxy (see
     * {@link #isForwardedByProxy(String)}), which the HTTP client fetches. A redirect comes back as it is, for
     * {@link RobotsTxtHelper} to follow and count.</p>
     *
     * <p>The body of a 2xx response is bounded like a page, since it comes from whatever host the crawl
     * reached: a declared length over the limit of {@code text/plain} (see {@link #getContentLengthLimit(String)})
     * fails before the body is read, and a body without one fails once it turns out longer - the browser hands
     * the body over whole, so there is no earlier point to stop it.</p>
     *
     * @param robotsTxtUrl The robots.txt URL.
     * @param crawledUrl The URL being crawled, whose site gets the request headers.
     * @param browserContext The context to fetch it with.
     * @return The response.
     * @throws IOException If robots.txt cannot be fetched.
     * @throws MaxLengthExceededException If the body is longer than the limit.
     */
    protected RobotsTxtResponse fetchRobotsTxt(final String robotsTxtUrl, final String crawledUrl, final BrowserContext browserContext)
            throws IOException {
        final RequestOptions requestOptions = RequestOptions.create().setMaxRedirects(0);
        // Firefox and WebKit have the headers on the context already
        final PlaywrightClient owner = usingSharedWorker ? SHARED_WORKER_OWNER : this;
        final boolean chromium = owner != null && DEFAULT_BROWSER_NAME.equals(owner.browserName);
        final boolean crawledSite = getRequestHeaderOrigins(crawledUrl).contains(toOrigin(robotsTxtUrl));
        if (owner != null && owner.isForwardedByProxy(robotsTxtUrl)) {
            return fetchRobotsTxtThroughProxy(owner.initParamMap, owner.resolveAuthentications(), robotsTxtUrl, !chromium || crawledSite);
        }
        if (chromium && crawledSite) {
            owner.getExtraHttpHeaders().forEach(requestOptions::setHeader);
        }
        final APIResponse response = browserContext.request().get(robotsTxtUrl, requestOptions);
        try {
            final int statusCode = response.status();
            final Map<String, String> headers = toHeaderMap(response.headersArray());
            byte[] body = null;
            String charset = null;
            if (statusCode >= 200 && statusCode < 300) {
                // the limit of text/plain, as the HTTP clients apply it to robots.txt
                final long limit = getContentLengthLimit("text/plain");
                checkDeclaredContentLength(headers, robotsTxtUrl, limit);
                body = response.body();
                if (body != null && body.length > limit) {
                    throw createMaxLengthExceededException(body.length, limit, robotsTxtUrl);
                }
                charset = getContentTypeCharset(headers.get("content-type"));
            }
            return new RobotsTxtResponse(statusCode, headers.get("location"), headers.get("retry-after"), body, charset);
        } finally {
            response.dispose();
        }
    }

    /**
     * Returns the {@code charset} parameter of a Content-Type header value, without quotes.
     *
     * @param contentType The Content-Type header value, may be {@code null}.
     * @return The charset, or {@code null} when there is none.
     */
    protected static String getContentTypeCharset(final String contentType) {
        if (contentType == null) {
            return null;
        }
        for (final String param : contentType.split(";")) {
            final int idx = param.indexOf('=');
            if (idx > 0 && "charset".equalsIgnoreCase(param.substring(0, idx).trim())) {
                final String charset = param.substring(idx + 1).trim().replace("\"", "").trim();
                return charset.isEmpty() ? null : charset;
            }
        }
        return null;
    }

    /**
     * Gets the headers of a response keyed by lower-case name, with the value of the last line of each.
     * <p>
     * Playwright's {@code allHeaders()}, {@code headers()} and {@code headerValue()} join the lines of a repeated
     * header with ", ", which makes a header that holds one value, such as {@code Content-Length},
     * {@code Last-Modified} or {@code ETag}, one that cannot be parsed. The HTTP client of fess-crawler keeps the
     * last line as well.
     * </p>
     *
     * @param headerLines The header lines of the response, in the order received.
     * @return The headers keyed by lower-case name.
     */
    protected static Map<String, String> toHeaderMap(final List<HttpHeader> headerLines) {
        final Map<String, String> headers = new LinkedHashMap<>();
        if (headerLines != null) {
            for (final HttpHeader header : headerLines) {
                if (header.name != null && header.value != null) {
                    headers.put(header.name.toLowerCase(Locale.ROOT), header.value);
                }
            }
        }
        return headers;
    }

    /**
     * Gets the value of the last line of a response header, as {@link #toHeaderMap(List)} does.
     *
     * @param response The response.
     * @param name The lower-case header name.
     * @return The value, or null if the header is absent.
     */
    protected String getHeaderValue(final Response response, final String name) {
        return toHeaderMap(response.headersArray()).get(name);
    }

    /**
     * Gets the content type from the response.
     *
     * @param response The response.
     * @return The content type.
     */
    protected String getContentType(final Response response) {
        final String contentType = getHeaderValue(response, "content-type");
        if (StringUtil.isNotBlank(contentType)) {
            return contentType.split(";")[0].trim();
        }
        return "text/html";
    }

    /**
     * Gets the last modified date from the response.
     *
     * @param response The response.
     * @return The last modified date.
     */
    protected Date getLastModified(final Response response) {
        return parseDate(getHeaderValue(response, "last-modified"));
    }

    /**
     * Parses a date string.
     *
     * @param value The date string.
     * @return The parsed date.
     */
    protected Date parseDate(final String value) {
        if (StringUtil.isNotBlank(value)) {
            try {
                final SimpleDateFormat dateFormat = new SimpleDateFormat(LAST_MODIFIED_FORMAT, Locale.ENGLISH);
                return dateFormat.parse(value);
            } catch (final ParseException e) {
                logger.warn("Failed to parse date header value '{}' with expected format '{}'", value, LAST_MODIFIED_FORMAT, e);
            }
        }
        return null;
    }

    /**
     * Gets the status code from the response.
     *
     * @param response The response.
     * @return The status code.
     */
    protected int getStatusCode(final Response response) {
        return response.status();
    }

    /**
     * The charset declaration the downstream HTML transformer looks for in the bytes this client
     * emits. Deliberately the same pattern that transformer uses, so both sides recognize the same
     * declarations: the {@code http-equiv="Content-Type"} spelling, where the charset follows a
     * {@code ;} inside the content type, and the HTML5 {@code <meta charset="...">} short form, where
     * it is an attribute of its own. The declaration has to sit inside a {@code <meta} tag, which is
     * why {@code charset=} occurring in body text does not count as one, and the name has to start an
     * attribute, so {@code data-charset} is not a declaration either. The negated character class
     * stops at the tag it started in without requiring a closing {@code >}, so a tag the scan window
     * cut in half is still recognized - on both sides - and it matches line terminators, so a tag
     * whose attributes are spread over several lines is recognized too.
     */
    private static final Pattern CONTENT_CHARSET_PATTERN =
            Pattern.compile("<meta\\s(?:[^<>]*?[\\s;])?charset *= *[\"']?([a-zA-Z0-9\\-_]+)", Pattern.CASE_INSENSITIVE);

    /**
     * How many leading bytes that transformer reads while looking for the declaration. Mirrors the
     * default of its {@code preloadSizeForCharset} property, which is settable: a crawl that changes it
     * moves the window on one side only, and the agreement described in {@link #encodeContent(String)}
     * is lost with it.
     */
    private static final int CONTENT_CHARSET_SCAN_SIZE = 2048;

    /**
     * Encodes serialised HTML so that the bytes can be read back with the charset the downstream HTML
     * transformer is going to pick for them.
     *
     * <p>{@code page.content()} serialises the DOM, so a charset declared in the document survives into
     * these bytes. The transformer downstream re-reads that declaration and overwrites the response's
     * charset with what it finds, so encoding with the charset taken from the {@code Content-Type}
     * header writes the bytes one way and has them read another - and the whole document decodes to
     * mojibake. That overwrite cannot be prevented from here, so the only way to stay consistent is to
     * reach the same answer it will: this runs the transformer's own rule over the bytes about to be
     * emitted. That rule is a heuristic over unparsed bytes rather than real HTML parsing, so it can
     * still read a declaration a browser would not - but a declaration it misreads is misread
     * identically on both sides, and the bytes still round-trip.</p>
     *
     * <p>The transformer decodes a declared charset with the wider one that extends it, windows-1252 for
     * ISO-8859-1 or windows-31j for Shift_JIS for instance, so the bytes are written in that one while
     * the declared name stays on them. A character the page renders that it cannot represent, an emoji
     * in a Shift_JIS page for instance, is written as a numeric character reference.</p>
     *
     * @param content the serialised HTML
     * @return the bytes to store, and the charset name the document declares for them
     */
    protected Pair<byte[], String> encodeContent(final String content) {
        final byte[] utf8Bytes = content.getBytes(StandardCharsets.UTF_8);
        final String declared = scanCharset(utf8Bytes);
        if (declared == null || Constants.UTF_8.equalsIgnoreCase(declared)) {
            return new Pair<>(utf8Bytes, Constants.UTF_8);
        }

        final Charset charset;
        try {
            charset = Charset.forName(TikaExtractor.decodeAs(declared));
        } catch (final Exception e) {
            // The transformer discards a charset name it cannot resolve and reads UTF-8 instead.
            if (logger.isDebugEnabled()) {
                logger.debug("Unresolvable charset {} declared in content; storing UTF-8.", declared);
            }
            return new Pair<>(utf8Bytes, Constants.UTF_8);
        }

        final byte[] bytes = encodeWithReferences(content, charset);
        if (!declared.equalsIgnoreCase(scanCharset(bytes))) {
            // A charset that spends more bytes per character than UTF-8 can push the declaration past
            // the window, and the transformer would then read these bytes as UTF-8. Neither encoding
            // agrees with it once that happens, so keep UTF-8: those bytes at least match the charset
            // they are labelled with.
            if (logger.isDebugEnabled()) {
                logger.debug("Encoding as {} moved the declaration out of the first {} bytes; storing UTF-8.", declared,
                        CONTENT_CHARSET_SCAN_SIZE);
            }
            return new Pair<>(utf8Bytes, Constants.UTF_8);
        }
        return new Pair<>(bytes, declared);
    }

    /**
     * Encodes serialised HTML, writing each character that does not survive a round trip through the
     * charset as a numeric character reference.
     *
     * @param content the serialised HTML
     * @param charset the charset to encode with
     * @return the encoded bytes
     */
    protected byte[] encodeWithReferences(final String content, final Charset charset) {
        final byte[] bytes = content.getBytes(charset);
        if (content.equals(new String(bytes, charset))) {
            return bytes;
        }
        final StringBuilder buf = new StringBuilder(content.length());
        content.codePoints().forEach(codePoint -> {
            final String s = Character.toString(codePoint);
            // a lone surrogate is not a character, so there is nothing to refer to
            if (Character.getType(codePoint) == Character.SURROGATE || s.equals(new String(s.getBytes(charset), charset))) {
                buf.append(s);
            } else {
                buf.append("&#x").append(Integer.toHexString(codePoint)).append(';');
            }
        });
        return buf.toString().getBytes(charset);
    }

    /**
     * Reads the charset declaration out of the leading bytes of a document, the way the downstream HTML
     * transformer reads it.
     *
     * @param bytes the encoded document
     * @return the declared charset name, or null if the scanned window declares none
     */
    protected String scanCharset(final byte[] bytes) {
        // ISO-8859-1 maps every byte to one character, so the window stays a byte count and an ASCII
        // declaration is preserved whatever the document is really encoded in. The transformer decodes
        // this window with the platform default charset instead, but that reads the same declaration:
        // the "<" the match is anchored to is not a valid trailing byte in any of these encodings, so
        // a decoder resynchronises on it.
        final String head = new String(bytes, 0, Math.min(bytes.length, CONTENT_CHARSET_SCAN_SIZE), StandardCharsets.ISO_8859_1);
        final Matcher matcher = CONTENT_CHARSET_PATTERN.matcher(head);
        return matcher.find() ? matcher.group(1) : null;
    }

    /**
     * Returns the bytes the server sent, when {@code body} is the browser's re-decoding of them.
     *
     * <p>For some text resources Chromium and WebKit do not return the received bytes from
     * {@link Response#body()} but their own decoding of them, encoded as UTF-8: Chromium reads a text
     * resource whose {@code Content-Type} names no charset as windows-1252, and both apply the encoding
     * an XML declaration names. The bytes are recovered by encoding that text back, which needs no
     * second request. Whether a body was re-decoded cannot be told from the body itself, so a candidate
     * is only accepted when it has exactly the decompressed size the browser recorded for the response.
     * A text the browser could not decode without loss therefore stays as it is.</p>
     *
     * <p>Only text and XML types are looked at, and HTML is left alone: its content is taken from the
     * rendered page.</p>
     *
     * @param page The page that loaded the response.
     * @param contentType The {@code Content-Type} of the response, may be {@code null}.
     * @param body The body the browser returned.
     * @return The received bytes if they can be recovered, otherwise {@code body}.
     */
    protected byte[] restoreResponseBody(final Page page, final String contentType, final byte[] body) {
        if (!isRedecodable(contentType)) {
            return body;
        }
        final String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString();
        } catch (final CharacterCodingException e) {
            return body;
        }
        final List<byte[]> candidates = new ArrayList<>(2);
        final Matcher matcher = XML_ENCODING_PATTERN.matcher(text);
        if (matcher.find()) {
            encodeStrictly(text, matcher.group(1)).ifPresent(candidates::add);
        }
        if (getContentTypeCharset(contentType) == null) {
            encodeAsWindows1252(text).ifPresent(candidates::add);
        }
        // such as plain ASCII, which reads the same either way
        candidates.removeIf(candidate -> Arrays.equals(candidate, body));
        if (candidates.isEmpty()) {
            return body;
        }
        final long receivedSize = getDecodedBodySize(page);
        if (receivedSize == body.length) {
            return body;
        }
        return candidates.stream().filter(candidate -> candidate.length == receivedSize).findFirst().orElse(body);
    }

    /**
     * Tells whether a body of this type can be the browser's re-decoding worth recovering. It is not for
     * HTML, whose content is taken from the rendered page, nor for a type that is neither text nor XML,
     * which is spared the decoding of what may well be a large binary.
     *
     * @param contentType The {@code Content-Type} of the response, may be {@code null}.
     * @return Whether to look for the received bytes.
     */
    private static boolean isRedecodable(final String contentType) {
        if (contentType == null) {
            return true;
        }
        final String mediaType = contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        return !"text/html".equals(mediaType) && (mediaType.startsWith("text/") || mediaType.contains("xml"));
    }

    /**
     * Returns the size of the document the page loaded, after decompression, which is a figure the
     * {@code Content-Length} header and the transfer size do not give for a compressed response.
     *
     * @param page The page.
     * @return The size in bytes, or -1 if the browser does not tell.
     */
    private long getDecodedBodySize(final Page page) {
        try {
            final Object size = page.evaluate("() => performance.getEntriesByType('navigation')[0]?.decodedBodySize");
            return size instanceof final Number number ? number.longValue() : -1;
        } catch (final PlaywrightException e) {
            if (logger.isDebugEnabled()) {
                logger.debug("Could not get the size of the loaded document.", e);
            }
            return -1;
        }
    }

    private static Optional<byte[]> encodeStrictly(final String text, final String charsetName) {
        try {
            final ByteBuffer buffer = Charset.forName(TikaExtractor.decodeAs(charsetName)).newEncoder().encode(CharBuffer.wrap(text));
            final byte[] bytes = new byte[buffer.remaining()];
            buffer.get(bytes);
            return Optional.of(bytes);
        } catch (final CharacterCodingException | IllegalArgumentException | UnsupportedOperationException e) {
            return Optional.empty();
        }
    }

    /**
     * Encodes text as the browser's windows-1252.
     *
     * @param text The text.
     * @return The bytes, or empty if the text has a character no byte stands for.
     */
    private static Optional<byte[]> encodeAsWindows1252(final String text) {
        final byte[] bytes = new byte[text.length()];
        for (int i = 0; i < bytes.length; i++) {
            final char c = text.charAt(i);
            // the byte and the character have the same number everywhere but in 0x80 to 0x9f
            final int value = c < 0x80 || c >= 0xa0 && c <= 0xff ? c : WINDOWS_1252_CHARS.indexOf(c, 0x80);
            if (value < 0) {
                return Optional.empty();
            }
            bytes[i] = (byte) value;
        }
        return Optional.of(bytes);
    }

    private static String createWindows1252Chars() {
        final byte[] bytes = new byte[256];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) i;
        }
        final char[] chars = new String(bytes, Charset.forName("windows-1252")).toCharArray();
        for (int i = 0; i < chars.length; i++) {
            // the browser maps the five bytes Java leaves undefined to the C1 control of the same number
            if (chars[i] == '\ufffd') {
                chars[i] = (char) i;
            }
        }
        return new String(chars);
    }

    /**
     * Gets the character set from the response.
     *
     * <p>Only the {@code Content-Type} header is read. For an HTML page the charset this returns is
     * superseded by {@link #encodeContent(String)}, which has to answer to the document's own
     * declaration as well.</p>
     *
     * @param response The response.
     * @return The character set.
     */
    protected String getCharSet(final Response response) {
        final String contentType = getHeaderValue(response, "content-type");
        if (StringUtil.isNotBlank(contentType)) {
            final String[] result = StreamUtil.split(contentType, ";").get(stream -> stream.map(s -> {
                final String[] values = s.split("=");
                if (values.length == 2 && "charset".equalsIgnoreCase(values[0].trim())) {
                    return values[1].trim();
                }
                return null;
            }).filter(StringUtil::isNotBlank).toArray(n -> new String[n]));
            if (result.length > 0) {
                return result[0];
            }
        }
        return Constants.UTF_8;
    }

    /**
     * Initializes and configures Playwright's NewContextOptions based on the parameters
     * provided through the Web UI. This method reads various configuration settings such as
     * SSL certificate ignoring, proxy settings, and authentication credentials, and applies
     * them to the NewContextOptions object.
     *
     * @return a configured NewContextOptions object to be used for creating a Playwright BrowserContext
     */
    protected NewContextOptions initNewContextOptions() {
        if (logger.isDebugEnabled()) {
            logger.debug("Initializing NewContextOptions");
        }

        final NewContextOptions options = newContextOptions != null ? newContextOptions : new NewContextOptions();

        // Check whether to skip SSL certificate checking
        // Also check ignoreSslCertificate for backward compatibility with Hc5HttpClient's config
        final boolean ignoreHttpsErrors = getInitParameter(IGNORE_HTTPS_ERRORS_PROPERTY, false, Boolean.class);
        final boolean ignoreSslCertificate = getInitParameter(HcHttpClient.IGNORE_SSL_CERTIFICATE_PROPERTY, false, Boolean.class);

        if (ignoreHttpsErrors || ignoreSslCertificate) {
            if (logger.isDebugEnabled()) {
                logger.debug("SSL certificate validation disabled (ignoreHttpsErrors: {}, ignoreSslCertificate: {})", ignoreHttpsErrors,
                        ignoreSslCertificate);
            }
            options.ignoreHTTPSErrors = true;
        }

        // The browser's own user agent identifies it as HeadlessChrome, which is both wrong (it is not
        // what the crawl is configured to send) and routinely blocked. Fess always supplies this
        // parameter, so without applying it the configured user agent silently had no effect.
        final String userAgent = getInitParameter(HcHttpClient.USER_AGENT_PROPERTY, null, String.class);
        if (StringUtil.isNotBlank(userAgent)) {
            if (logger.isDebugEnabled()) {
                logger.debug("Using the configured user agent: {}", userAgent);
            }
            options.setUserAgent(userAgent);
        }

        // Chromium adds them request by request instead (see applyRequestHeaders)
        final Map<String, String> extraHttpHeaders = getExtraHttpHeaders();
        if (!extraHttpHeaders.isEmpty() && !DEFAULT_BROWSER_NAME.equals(browserName)) {
            if (logger.isDebugEnabled()) {
                logger.debug("Applying {} configured request header(s)", extraHttpHeaders.size());
            }
            options.setExtraHTTPHeaders(extraHttpHeaders);
        }

        // append existing proxy configuration
        final String proxyHost = getInitParameter(HcHttpClient.PROXY_HOST_PROPERTY, null, String.class);
        final Integer proxyPort = getInitParameter(HcHttpClient.PROXY_PORT_PROPERTY, null, Integer.class);
        final CredentialsConfig proxyCredentials = resolveProxyCredentials();
        final String proxyBypass = getInitParameter(PROXY_BYPASS_PROPERTY, null, String.class);

        if (!StringUtils.isBlank(proxyHost)) {
            if (logger.isDebugEnabled()) {
                logger.debug("Proxy configured - host: {}, port: {}, hasCredentials: {}, bypass: {}", proxyHost, proxyPort,
                        proxyCredentials != null, proxyBypass);
            }
            final String proxyAddress = proxyPort == null ? proxyHost : proxyHost + ":" + proxyPort;
            final Proxy proxy = new Proxy(proxyAddress);
            if (proxyCredentials != null && StringUtil.isNotEmpty(proxyCredentials.getUsername())) {
                proxy.setUsername(proxyCredentials.getUsername());
                proxy.setPassword(proxyCredentials.getPassword() != null ? proxyCredentials.getPassword() : StringUtil.EMPTY);
            }
            proxy.setBypass(proxyBypass);
            options.setProxy(proxy);
        }

        if (logger.isDebugEnabled()) {
            logger.debug("NewContextOptions initialized successfully");
        }

        return options;
    }

    /**
     * Reads the credentials to authenticate with the configured proxy from the init parameters.
     *
     * <p>{@link WebAuthenticationConfig} is the shape a crawl config configures this in. The value is
     * matched with {@code instanceof} rather than read through {@code getInitParameter}, which casts
     * unchecked: a value of a shape the cast does not name threw {@link ClassCastException} while the
     * browser context was being created, which failed the crawl rather than the proxy
     * authentication.</p>
     *
     * @return The proxy credentials, or null when none are configured or the value has a shape this
     *         client does not understand.
     */
    protected CredentialsConfig resolveProxyCredentials() {
        final Object configured = initParamMap != null ? initParamMap.get(HcHttpClient.PROXY_CREDENTIALS_PROPERTY) : null;
        if (configured == null) {
            return null;
        }
        if (configured instanceof final WebAuthenticationConfig config) {
            return config.getCredentials();
        }
        logger.warn("Unsupported proxy credentials configuration: type={}", configured.getClass().getName());
        return null;
    }

    /**
     * Builds the HTTP headers to send from the configured request headers.
     *
     * <p>HTTP allows a header to appear more than once, but Playwright takes a plain map, so repeated
     * names are joined into the single comma-separated value that is equivalent per RFC 9110.</p>
     *
     * @return The headers, empty if none are configured.
     */
    protected Map<String, String> getExtraHttpHeaders() {
        final RequestHeader[] requestHeaders =
                getInitParameter(HcHttpClient.REQUEST_HEADERS_PROPERTY, new RequestHeader[0], RequestHeader[].class);
        final Map<String, String> headers = new LinkedHashMap<>();
        for (final RequestHeader requestHeader : requestHeaders) {
            if (requestHeader.isValid()) {
                headers.merge(requestHeader.getName(), requestHeader.getValue(), (existing, added) -> existing + ", " + added);
            }
        }
        return headers;
    }

    /**
     * Reads the authentications configured for this crawl from the init parameters.
     *
     * <p>{@link WebAuthenticationConfig} is the shape this parameter is configured in: a crawl config
     * always hands over a {@code WebAuthenticationConfig[]}, a zero-length one when nothing is
     * configured.</p>
     *
     * <p>The value is matched with {@code instanceof} rather than read through
     * {@code getInitParameter}, which casts unchecked: reading the parameter as one fixed array type
     * threw {@link ClassCastException} on the array type itself - before any length check could run -
     * and that took down every crawl started from a crawl config, whether or not any authentication was
     * configured.</p>
     *
     * @return The configured authentications, empty when none are configured or the value has a shape
     *         this client does not understand.
     */
    protected WebAuthenticationConfig[] resolveAuthentications() {
        final Object configured = initParamMap != null ? initParamMap.get(HcHttpClient.AUTHENTICATIONS_PROPERTY) : null;
        if (configured == null) {
            return new WebAuthenticationConfig[0];
        }
        if (configured instanceof final WebAuthenticationConfig[] configs) {
            return configs;
        }
        logger.warn("Unsupported authentication configuration: type={}", configured.getClass().getName());
        return new WebAuthenticationConfig[0];
    }

    /**
     * Creates an authenticated Playwright context, by using Fess's built-in Hc5HttpClient to do authentication,
     * then passes its cookies to Playwright.
     *
     * @param browser The browser instance.
     * @param newContextOptions The new context options.
     * @return The browser context.
     */
    protected BrowserContext createAuthenticatedContext(final Browser browser, final NewContextOptions newContextOptions) {
        final WebAuthenticationConfig[] authentications = resolveAuthentications();

        if (logger.isDebugEnabled()) {
            logger.debug("Processing {} authentication configuration(s)", authentications.length);
        }

        if (authentications.length == 0) {
            if (logger.isDebugEnabled()) {
                logger.debug("No authentication configured, creating standard browser context");
            }
            return browser.newContext(newContextOptions);
        }

        // Form authentication is carried into the browser as cookies below, not as a credential prompt.
        httpCredentials = createHttpCredentials(authentications);
        if (!httpCredentials.isEmpty()) {
            newContextOptions.setHttpCredentials(httpCredentials);
        }

        if (logger.isDebugEnabled()) {
            logger.debug("Creating browser context with authentication");
        }
        final BrowserContext playwrightContext = browser.newContext(newContextOptions);
        try (final var fessHttpClient = new Hc5HttpClient()) {
            fessHttpClient.setInitParameterMap(initParamMap);
            fessHttpClient.init();
            final List<org.apache.hc.client5.http.cookie.Cookie> fessCookies = fessHttpClient.cookieStore.getCookies();
            if (logger.isDebugEnabled()) {
                logger.debug("Transferring {} cookies from Hc5HttpClient to Playwright", fessCookies.size());
            }
            final List<Cookie> playwrightCookies = fessCookies.stream().map(apacheCookie -> {
                final var playwrightCookie = new Cookie(apacheCookie.getName(), apacheCookie.getValue());
                playwrightCookie.setDomain(apacheCookie.getDomain());
                playwrightCookie.setPath(apacheCookie.getPath());
                playwrightCookie.setSecure(apacheCookie.isSecure());

                // Set expiry time - Apache HC5's cookies use Instant,
                // while Playwright uses seconds.
                final Instant cookieExpiryInstant = apacheCookie.getExpiryInstant();
                if (cookieExpiryInstant != null) {
                    playwrightCookie.setExpires(cookieExpiryInstant.toEpochMilli() / 1000.0);
                }

                return playwrightCookie;
            }).toList();
            playwrightContext.addCookies(playwrightCookies);

            if (logger.isDebugEnabled()) {
                logger.debug("Authenticated context created with {} cookies", playwrightCookies.size());
            }

            return playwrightContext;
        }
    }

    /**
     * Builds the credentials that the browser answers an authentication challenge with, one for each origin
     * that an authentication applies to. Without an origin the browser would answer any server, including one
     * that a page only loads an image, a script or a frame from.
     *
     * <p>A blank scheme stands for both http and https, and a blank port for every port. An origin names one
     * port, so a blank port starts with the default ports, and {@link #addHttpCredentials} adds the others
     * as they are crawled. A blank hostname stands for every server.</p>
     *
     * <p>The browser takes the first credentials that match, so the narrower authentications come first. The
     * realm is not considered, as the browser has no means to select by it.</p>
     *
     * @param authentications The configured authentications.
     * @return The credentials, empty if none of the authentications has any for the browser.
     */
    protected List<HttpCredentials> createHttpCredentials(final WebAuthenticationConfig[] authentications) {
        final List<HttpCredentials> list = new ArrayList<>();
        Arrays.stream(authentications)
                .filter(PlaywrightClient::hasBrowserCredentials)
                .sorted(Comparator.comparingInt(a -> StringUtil.isBlank(a.getHost()) ? 2 : a.getPort() >= 0 ? 0 : 1))
                .forEach(authentication -> {
                    if (StringUtil.isBlank(authentication.getHost())) {
                        logger.warn("A web authentication has no hostname, so its user name and password are sent to any server "
                                + "that asks for them.");
                        list.add(toHttpCredentials(authentication));
                        return;
                    }
                    final String[] schemes = StringUtil.isBlank(authentication.getScheme()) ? new String[] { "http", "https" }
                            : new String[] { authentication.getScheme() };
                    for (final String scheme : schemes) {
                        final String port = authentication.getPort() >= 0 ? Integer.toString(authentication.getPort()) : null;
                        list.add(toHttpCredentials(authentication).setOrigin(toOrigin(scheme, authentication.getHost(), port)));
                    }
                });
        return list;
    }

    /**
     * Adds the credentials for the origin of a URL to be crawled, if an authentication with a blank port
     * applies to it and the origin is not covered yet. A redirect that the browser follows by itself to
     * another port is not covered until that port is crawled.
     *
     * @param url The URL.
     * @param currentWorker The worker whose browser context takes the credentials.
     */
    protected void addHttpCredentials(final String url, final Tuple4<Playwright, Browser, BrowserContext, Page> currentWorker) {
        // A shared worker has the context, and so the authentications, of the client that built it.
        final PlaywrightClient owner = usingSharedWorker ? SHARED_WORKER_OWNER : this;
        if (owner == null || owner.httpCredentials == null || owner.httpCredentials.isEmpty()) {
            return;
        }
        final Matcher matcher = URL_ORIGIN_PATTERN.matcher(url);
        if (!matcher.find()) {
            return;
        }
        final String scheme = matcher.group(1);
        final String host = matcher.group(2);
        final String origin = toOrigin(scheme, host, matcher.group(3));
        if (hasOrigin(owner.httpCredentials, origin)) {
            return;
        }
        final WebAuthenticationConfig authentication = Arrays.stream(owner.resolveAuthentications())
                .filter(PlaywrightClient::hasBrowserCredentials)
                .filter(a -> a.getPort() < 0 && StringUtil.isNotBlank(a.getHost()) && toOriginHost(a.getHost()).equals(toOriginHost(host)))
                .filter(a -> StringUtil.isBlank(a.getScheme()) || a.getScheme().equalsIgnoreCase(scheme))
                .findFirst()
                .orElse(null);
        if (authentication == null) {
            return;
        }
        // The lock is taken only here, as another request holds it for a whole navigation.
        synchronized (currentWorker) {
            // A closed or disconnected worker is left for the request to report.
            if (closed || !currentWorker.getValue2().isConnected() || hasOrigin(owner.httpCredentials, origin)) {
                return;
            }
            final List<HttpCredentials> list = new ArrayList<>(owner.httpCredentials);
            // Before the credentials without an origin, which would match as well
            int index = 0;
            while (index < list.size() && list.get(index).origin != null) {
                index++;
            }
            list.add(index, toHttpCredentials(authentication).setOrigin(origin));
            currentWorker.getValue3().setHTTPCredentials(list);
            // Kept only once the browser has them, so that a failure is tried again
            owner.httpCredentials = list;
        }
    }

    private static boolean hasOrigin(final List<HttpCredentials> list, final String origin) {
        return list.stream().anyMatch(c -> origin.equalsIgnoreCase(c.origin));
    }

    private static boolean hasBrowserCredentials(final WebAuthenticationConfig authentication) {
        return authentication.getAuthSchemeType() != AuthSchemeType.FORM && authentication.getCredentials() != null
                && StringUtil.isNotEmpty(authentication.getCredentials().getUsername());
    }

    private static HttpCredentials toHttpCredentials(final WebAuthenticationConfig authentication) {
        final CredentialsConfig credentials = authentication.getCredentials();
        return new HttpCredentials(credentials.getUsername(),
                credentials.getPassword() != null ? credentials.getPassword() : StringUtil.EMPTY);
    }

    // An origin as a browser writes it: lower case, an ASCII hostname and no default port
    private static String toOrigin(final String scheme, final String host, final String port) {
        return joinOrigin(scheme, toOriginHost(host), port);
    }

    private static String joinOrigin(final String scheme, final String host, final String port) {
        final String lowerScheme = scheme.toLowerCase(Locale.ROOT);
        final boolean defaultPort = port == null || port.equals("https".equals(lowerScheme) ? "443" : "80");
        return lowerScheme + "://" + host + (defaultPort ? "" : ":" + port);
    }

    private static String toOriginHost(final String host) {
        String value = host.trim();
        if (value.indexOf(':') >= 0) {
            // an IPv6 address
            if (!value.startsWith("[")) {
                value = "[" + value + "]";
            }
        } else {
            value = Arrays.stream(LABEL_SEPARATOR_PATTERN.split(value, -1))
                    .map(PlaywrightClient::toAsciiLabel)
                    .collect(Collectors.joining("."));
        }
        return value.toLowerCase(Locale.ROOT);
    }

    // IDN of Java follows IDNA2003, which spells straße as strasse, another name to a browser (UTS #46)
    private static String toAsciiLabel(final String label) {
        // Character.toLowerCase() makes the capital sharp s a small one and keeps the final sigma, as browsers do
        final String lower = label.codePoints()
                .map(Character::toLowerCase)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                .toString();
        // looked for before NFKC, which makes a final sigma of the lunate one, a plain sigma to browsers
        if (lower.codePoints().anyMatch(c -> DEVIATION_CHARACTERS.indexOf(c) >= 0)) {
            // only lower case and NFKC, not the whole mapping table of UTS #46
            return "xn--" + toPunycode(Normalizer.normalize(lower, Normalizer.Form.NFKC));
        }
        try {
            return IDN.toASCII(label, IDN.ALLOW_UNASSIGNED);
        } catch (final IllegalArgumentException e) {
            logger.debug("Not an internationalized domain name: {}", label, e);
            return label;
        }
    }

    // Punycode of RFC 3492, which the JDK offers only along with the mapping of IDNA2003
    private static String toPunycode(final String label) {
        final int[] input = label.codePoints().toArray();
        final StringBuilder output = new StringBuilder();
        Arrays.stream(input).filter(c -> c < 0x80).forEach(output::appendCodePoint);
        final int basicLength = output.length();
        if (basicLength > 0) {
            output.append('-');
        }
        int next = 0x80;
        int delta = 0;
        int bias = 72;
        int handled = basicLength;
        while (handled < input.length) {
            final int lowest = next;
            final int current = Arrays.stream(input).filter(c -> c >= lowest).min().getAsInt();
            delta += (current - next) * (handled + 1);
            for (final int c : input) {
                if (c < current) {
                    delta++;
                } else if (c == current) {
                    int q = delta;
                    for (int k = 36;; k += 36) {
                        final int threshold = Math.clamp(k - bias, 1, 26);
                        if (q < threshold) {
                            break;
                        }
                        output.append(toPunycodeDigit(threshold + (q - threshold) % (36 - threshold)));
                        q = (q - threshold) / (36 - threshold);
                    }
                    output.append(toPunycodeDigit(q));
                    bias = adaptPunycodeBias(delta, handled + 1, handled == basicLength);
                    delta = 0;
                    handled++;
                }
            }
            delta++;
            next = current + 1;
        }
        return output.toString();
    }

    private static char toPunycodeDigit(final int digit) {
        return (char) (digit < 26 ? 'a' + digit : '0' + digit - 26);
    }

    private static int adaptPunycodeBias(final int delta, final int length, final boolean first) {
        int value = first ? delta / 700 : delta / 2;
        value += value / length;
        int k = 0;
        while (value > 455) {
            value /= 35;
            k += 36;
        }
        return k + 36 * value / (value + 38);
    }

    /**
     * Sets the launch options.
     *
     * @param launchOptions The launch options.
     */
    public void setLaunchOptions(final LaunchOptions launchOptions) {
        this.launchOptions = launchOptions;
    }

    /**
     * Sets the browser name.
     *
     * @param browserName The browser name.
     */
    public void setBrowserName(final String browserName) {
        this.browserName = browserName;
    }

    /**
     * Sets the download timeout.
     *
     * @param downloadTimeout The download timeout, in seconds. Zero or less does not wait at all, which
     *            fails every download that has not already been observed.
     */
    public void setDownloadTimeout(final int downloadTimeout) {
        this.downloadTimeout = downloadTimeout;
    }

    /**
     * Sets the rendered state.
     *
     * @param loadState The load state.
     */
    public void setRenderedState(final LoadState loadState) {
        renderedState = loadState;
    }

    /**
     * Sets the close timeout.
     *
     * @param closeTimeout The close timeout.
     */
    public void setCloseTimeout(final int closeTimeout) {
        this.closeTimeout = closeTimeout;
    }

    /**
     * Sets the new context options.
     *
     * @param newContextOptions The new context options.
     */
    public void setNewContextOptions(final NewContextOptions newContextOptions) {
        this.newContextOptions = newContextOptions;
    }
}
