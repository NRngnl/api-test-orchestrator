package io.vtz.apitest.infrastructure.karate;

import io.karatelabs.core.KarateConfig;
import io.karatelabs.http.ApacheHttpClient;
import io.karatelabs.http.Cookies;
import io.karatelabs.http.HttpClient;
import io.karatelabs.http.HttpClientFactory;
import io.karatelabs.http.HttpRequest;
import io.karatelabs.http.HttpResponse;
import io.karatelabs.http.HttpUtils;
import io.karatelabs.output.HttpLogger;
import io.netty.handler.codec.http.cookie.ClientCookieDecoder;
import io.netty.handler.codec.http.cookie.ServerCookieEncoder;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.cookie.BasicCookieStore;
import org.apache.hc.client5.http.cookie.Cookie;
import org.apache.hc.client5.http.cookie.StandardCookieSpec;
import org.apache.hc.client5.http.entity.EntityBuilder;
import org.apache.hc.client5.http.impl.DefaultRedirectStrategy;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.client5.http.ssl.DefaultClientTlsStrategy;
import org.apache.hc.client5.http.ssl.HostnameVerificationPolicy;
import org.apache.hc.client5.http.ssl.NoopHostnameVerifier;
import org.apache.hc.client5.http.ssl.TlsSocketStrategy;
import org.apache.hc.client5.http.ssl.TrustAllStrategy;
import org.apache.hc.core5.http.ClassicHttpRequest;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.EntityDetails;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.HttpMessage;
import org.apache.hc.core5.http.HttpRequestInterceptor;
import org.apache.hc.core5.http.io.SocketConfig;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.apache.hc.core5.http.io.support.ClassicRequestBuilder;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.pool.PoolConcurrencyPolicy;
import org.apache.hc.core5.pool.PoolReusePolicy;
import org.apache.hc.core5.ssl.SSLContexts;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;
import org.brotli.dec.BrotliInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

public final class PooledHttpClientFactory implements HttpClientFactory, AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(PooledHttpClientFactory.class);
    private static final int DEFAULT_TIMEOUT_MS = 30_000;
    private static final TimeValue DEFAULT_VALIDATE_AFTER_INACTIVITY = TimeValue.ofSeconds(2);
    private static final TimeValue DEFAULT_CONNECTION_TTL = TimeValue.ofMinutes(5);
    private static final String INVOCATION_ATTRIBUTE = PooledHttpClientFactory.class.getName() + ".invocation";
    private static final ScopedValue<ConnectionConfig> ACTIVE_CONNECTION_CONFIG = ScopedValue.newInstance();
    private static final ConnectionConfig DEFAULT_CONNECTION_CONFIG = connectionConfig(DEFAULT_TIMEOUT_MS, DEFAULT_TIMEOUT_MS);
    private static final RequestConfig DEFAULT_REQUEST_CONFIG = requestConfig(DEFAULT_TIMEOUT_MS, true);
    private static final HttpRequestInterceptor REQUEST_INTERCEPTOR = PooledHttpClientFactory::interceptRequest;

    private final int maxPerRoute;
    private final int maxTotal;
    private final LazyTlsSocketStrategy defaultTlsStrategy = new LazyTlsSocketStrategy();
    private final Object defaultPoolLock = new Object();
    private volatile ClientPool defaultPool;
    private final Object trustAllLock = new Object();
    private volatile ClientPool trustAllPool;
    private final AtomicBoolean closed = new AtomicBoolean();

    public PooledHttpClientFactory() {
        this(1);
    }

    public PooledHttpClientFactory(int threads) {
        int effectiveThreads = Math.max(1, threads);
        this.maxPerRoute = Math.max(64, effectiveThreads * 4);
        this.maxTotal = Math.max(128, this.maxPerRoute * 2);
    }

    private ClientPool createPool(TlsSocketStrategy tlsStrategy) {
        PoolingHttpClientConnectionManager manager = PoolingHttpClientConnectionManagerBuilder.create()
                .setTlsSocketStrategy(tlsStrategy)
                .setDefaultSocketConfig(SocketConfig.custom()
                        .setTcpNoDelay(true)
                        .setSoTimeout(DEFAULT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                        .build())
                .setConnectionConfigResolver(route -> ACTIVE_CONNECTION_CONFIG.orElse(DEFAULT_CONNECTION_CONFIG))
                .setPoolConcurrencyPolicy(PoolConcurrencyPolicy.LAX)
                .setConnPoolPolicy(PoolReusePolicy.LIFO)
                .setOffLockDisposalEnabled(true)
                .setMaxConnPerRoute(this.maxPerRoute)
                .setMaxConnTotal(this.maxTotal)
                .build();
        CloseableHttpClient client = HttpClientBuilder.create()
                .useSystemProperties()
                .disableContentCompression()
                .disableAutomaticRetries()
                .setRedirectStrategy(DefaultRedirectStrategy.INSTANCE)
                .setConnectionManager(manager)
                .setConnectionManagerShared(true)
                .addRequestInterceptorLast(REQUEST_INTERCEPTOR)
                .build();
        return new ClientPool(manager, client);
    }

    private CloseableHttpClient clientFor(boolean trustAllSsl) {
        if (!trustAllSsl) {
            ClientPool pool = defaultPool;
            if (pool != null) {
                return pool.client();
            }
            synchronized (defaultPoolLock) {
                if (closed.get()) {
                    return null;
                }
                if (defaultPool == null) {
                    defaultPool = createPool(defaultTlsStrategy);
                }
                return defaultPool.client();
            }
        }
        ClientPool pool = trustAllPool;
        if (pool != null) {
            return pool.client();
        }
        synchronized (trustAllLock) {
            if (closed.get()) {
                return null;
            }
            if (trustAllPool == null) {
                trustAllPool = createPool(TrustAllTlsHolder.INSTANCE);
            }
            return trustAllPool.client();
        }
    }

    boolean isDefaultPoolInitialized() {
        return defaultPool != null;
    }

    boolean isTrustAllPoolInitialized() {
        return trustAllPool != null;
    }

    boolean isDefaultTlsInitialized() {
        return defaultTlsStrategy.isInitialized();
    }

    @Override
    public HttpClient create() {
        return new PooledHttpClient();
    }

    @Override
    public void release(HttpClient client) {
        if (client == null) {
            return;
        }
        try {
            client.close();
        } catch (Exception e) {
            LOGGER.warn("error closing http client: {}", e.getMessage());
        }
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            ClientPool defPool;
            synchronized (defaultPoolLock) {
                defPool = defaultPool;
                defaultPool = null;
            }
            if (defPool != null) {
                defPool.close();
            }
            ClientPool trustPool;
            synchronized (trustAllLock) {
                trustPool = trustAllPool;
                trustAllPool = null;
            }
            if (trustPool != null) {
                trustPool.close();
            }
        }
    }

    private static final class TrustAllTlsHolder {
        private static final TlsSocketStrategy INSTANCE = createTrustAllTlsStrategy();
    }

    private static final class LazyTlsSocketStrategy implements TlsSocketStrategy {
        private volatile TlsSocketStrategy delegate;

        @Override
        public SSLSocket upgrade(
                Socket socket, String target, int port, Object attachment, HttpContext context) throws IOException {
            return delegate().upgrade(socket, target, port, attachment, context);
        }

        private boolean isInitialized() {
            return delegate != null;
        }

        private TlsSocketStrategy delegate() {
            TlsSocketStrategy existing = delegate;
            if (existing != null) {
                return existing;
            }
            synchronized (this) {
                if (delegate == null) {
                    delegate = DefaultClientTlsStrategy.createSystemDefault();
                }
                return delegate;
            }
        }
    }

    private record ClientPool(PoolingHttpClientConnectionManager manager, CloseableHttpClient client) {
        void close() {
            try {
                client.close();
            } catch (IOException e) {
                LOGGER.warn("error closing shared http client: {}", e.getMessage());
            } finally {
                manager.close(CloseMode.GRACEFUL);
            }
        }
    }

    private static TlsSocketStrategy createTrustAllTlsStrategy() {
        try {
            SSLContext sslContext = SSLContexts.custom()
                    .setProtocol("TLS")
                    .loadTrustMaterial(TrustAllStrategy.INSTANCE)
                    .build();
            return new DefaultClientTlsStrategy(
                    sslContext, HostnameVerificationPolicy.CLIENT, NoopHostnameVerifier.INSTANCE);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to initialize trust-all SSL context", e);
        }
    }

    private static ConnectionConfig connectionConfig(int connectTimeoutMs, int readTimeoutMs) {
        return ConnectionConfig.custom()
                .setConnectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
                .setSocketTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
                .setValidateAfterInactivity(DEFAULT_VALIDATE_AFTER_INACTIVITY)
                .setTimeToLive(DEFAULT_CONNECTION_TTL)
                .build();
    }

    private static RequestConfig requestConfig(int readTimeoutMs, boolean followRedirects) {
        return RequestConfig.custom()
                .setCookieSpec(StandardCookieSpec.STRICT)
                .setResponseTimeout(Timeout.ofMilliseconds(readTimeoutMs))
                .setRedirectsEnabled(followRedirects)
                .build();
    }

    private static boolean requiresFallback(KarateConfig config) {
        if (config.isSslEnabled()) {
            if (!config.isSslTrustAll()
                    || config.getSslKeyStore() != null
                    || config.getSslTrustStore() != null) {
                return true;
            }
            String algorithm = config.getSslAlgorithm();
            if (algorithm != null && !"TLS".equalsIgnoreCase(algorithm)) {
                return true;
            }
        }
        return config.getProxyUri() != null
                || config.getLocalAddress() != null
                || config.getNtlmUsername() != null
                || config.isHttpRetryEnabled();
    }

    private static void interceptRequest(
            org.apache.hc.core5.http.HttpRequest hcRequest, EntityDetails entity, HttpContext context) {
        Object attr = context.getAttribute(INVOCATION_ATTRIBUTE);
        if (attr instanceof RequestInvocation invocation) {
            invocation.request.setHeaders(toHeaders(hcRequest));
            invocation.logger.logRequest(invocation.request);
            invocation.startTime = System.currentTimeMillis();
        }
    }

    private static ClassicHttpRequest buildClassicRequest(HttpRequest request, Charset charset) {
        ClassicRequestBuilder builder = ClassicRequestBuilder.create(request.getMethod())
                .setUri(request.getUrlAndPath());
        if (request.getBody() != null) {
            EntityBuilder entityBuilder = EntityBuilder.create().setBinary(request.getBody());
            String contentTypeHeader = request.getHeader(HttpUtils.Header.CONTENT_TYPE.key);
            if (contentTypeHeader != null) {
                try {
                    ContentType parsed = ContentType.parse(contentTypeHeader);
                    if (parsed.getCharset() == null) {
                        entityBuilder.setContentType(ContentType.create(parsed.getMimeType(), charset));
                    } else {
                        entityBuilder.setContentType(parsed);
                    }
                } catch (Exception e) {
                    LOGGER.debug("could not parse content-type: {}", contentTypeHeader);
                }
            }
            List<String> transferEncodings = request.getHeaderValues(HttpUtils.Header.TRANSFER_ENCODING.key);
            if (transferEncodings != null) {
                for (String value : transferEncodings) {
                    if (value == null) {
                        continue;
                    }
                    if (value.contains("chunked")) {
                        entityBuilder.chunked();
                    }
                    if (value.contains("gzip")) {
                        entityBuilder.setContentEncoding("gzip");
                    }
                }
                request.removeHeader(HttpUtils.Header.TRANSFER_ENCODING.key);
            }
            builder.setEntity(entityBuilder.build());
        }
        Map<String, List<String>> headers = request.getHeaders();
        if (headers != null) {
            headers.forEach((name, values) -> {
                if (values != null) {
                    for (String value : values) {
                        builder.addHeader(name, value);
                    }
                }
            });
        }
        return builder.build();
    }

    private static HttpResponse buildResponse(org.apache.hc.core5.http.HttpResponse hcResponse, long startTime) {
        long endTime = System.currentTimeMillis();
        HttpResponse response = new HttpResponse();
        response.setStartTime(startTime);
        response.setResponseTime(endTime - startTime);
        response.setStatus(hcResponse.getCode());
        response.setStatusText(hcResponse.getReasonPhrase());
        response.setHeaders(toHeaders(hcResponse));
        if (hcResponse instanceof ClassicHttpResponse classic) {
            HttpEntity entity = classic.getEntity();
            if (entity != null) {
                try {
                    Header encodingHeader = hcResponse.getFirstHeader("Content-Encoding");
                    String contentEncoding = encodingHeader != null ? encodingHeader.getValue() : null;
                    byte[] bytes;
                    boolean decompressed = false;
                    if ("br".equalsIgnoreCase(contentEncoding)) {
                        try (InputStream in = entity.getContent();
                             BrotliInputStream br = new BrotliInputStream(in)) {
                            bytes = br.readAllBytes();
                        }
                        decompressed = true;
                    } else if ("gzip".equalsIgnoreCase(contentEncoding)) {
                        try (InputStream in = entity.getContent();
                             GZIPInputStream gzip = new GZIPInputStream(in)) {
                            bytes = gzip.readAllBytes();
                        }
                        decompressed = true;
                    } else if ("deflate".equalsIgnoreCase(contentEncoding)) {
                        try (InputStream in = entity.getContent();
                             InflaterInputStream deflate = new InflaterInputStream(in)) {
                            bytes = deflate.readAllBytes();
                        }
                        decompressed = true;
                    } else {
                        bytes = EntityUtils.toByteArray(entity);
                    }
                    response.setBody(bytes, null);
                    response.setContentLength(bytes.length);
                    if (decompressed) {
                        response.removeHeader("Content-Encoding");
                        if (response.getHeader(HttpUtils.Header.CONTENT_LENGTH.key) != null) {
                            response.removeHeader(HttpUtils.Header.CONTENT_LENGTH.key);
                            response.setHeader(HttpUtils.Header.CONTENT_LENGTH.key, String.valueOf(bytes.length));
                        }
                    }
                } catch (Exception e) {
                    LOGGER.warn("error extracting response body: {}", e.getMessage());
                }
            }
        }
        return response;
    }

    private static void mergeCookiesFromStore(BasicCookieStore cookieStore, HttpResponse response) {
        List<Cookie> storeCookies = cookieStore.getCookies();
        if (storeCookies.isEmpty()) {
            return;
        }
        Map<String, List<String>> headers = response.getHeaders();
        if (headers == null) {
            headers = new LinkedHashMap<>();
            response.setHeaders(headers);
        }
        List<String> existingHeaders = headers.get(HttpUtils.Header.SET_COOKIE.key);
        if (existingHeaders == null) {
            existingHeaders = new ArrayList<>();
        }
        Set<String> seenNames = new HashSet<>();
        for (String header : existingHeaders) {
            try {
                io.netty.handler.codec.http.cookie.Cookie decoded = ClientCookieDecoder.LAX.decode(header);
                if (decoded != null) {
                    seenNames.add(decoded.name());
                }
            } catch (Exception e) {
                LOGGER.debug("could not decode cookie: {}", header);
            }
        }
        List<String> merged = new ArrayList<>(existingHeaders);
        for (Cookie cookie : storeCookies) {
            String name = cookie.getName();
            if (!seenNames.contains(name)) {
                Map<String, Object> map = new LinkedHashMap<>();
                map.put("name", name);
                map.put("value", cookie.getValue());
                if (cookie.getDomain() != null) {
                    map.put("domain", cookie.getDomain());
                }
                if (cookie.getPath() != null) {
                    map.put("path", cookie.getPath());
                }
                if (cookie.getExpiryInstant() != null) {
                    map.put("max-age", cookie.getExpiryInstant().toEpochMilli());
                }
                map.put("secure", cookie.isSecure());
                io.netty.handler.codec.http.cookie.Cookie nettyCookie = Cookies.fromMap(map);
                merged.add(ServerCookieEncoder.LAX.encode(nettyCookie));
                seenNames.add(name);
            }
        }
        if (!merged.isEmpty()) {
            headers.put(HttpUtils.Header.SET_COOKIE.key, merged);
        }
        cookieStore.clear();
    }

    private static Map<String, List<String>> toHeaders(HttpMessage message) {
        Header[] headers = message.getHeaders();
        Map<String, List<String>> map = new LinkedHashMap<>(headers.length);
        for (Header header : headers) {
            map.computeIfAbsent(header.getName(), k -> new ArrayList<>(1)).add(header.getValue());
        }
        return map;
    }

    private final class PooledHttpClient implements HttpClient {
        private final HttpLogger logger = new HttpLogger();
        private final BasicCookieStore cookieStore = new BasicCookieStore();
        private volatile ClassicHttpRequest currentRequest;
        private volatile ApacheHttpClient fallbackClient;
        private KarateConfig lastConfig;
        private int readTimeout = DEFAULT_TIMEOUT_MS;
        private int connectTimeout = DEFAULT_TIMEOUT_MS;
        private boolean followRedirects = true;
        private boolean trustAllSsl;
        private boolean strictResponseParsing;
        private Charset charset = StandardCharsets.UTF_8;
        private RequestConfig cachedRequestConfig = DEFAULT_REQUEST_CONFIG;
        private ConnectionConfig cachedConnectionConfig = DEFAULT_CONNECTION_CONFIG;

        @Override
        public void apply(KarateConfig config) {
            if (config == null) {
                return;
            }
            this.lastConfig = config;
            this.strictResponseParsing = config.isStrictResponseParsing();
            int newReadTimeout = config.getReadTimeout();
            int newConnectTimeout = config.getConnectTimeout();
            boolean newFollowRedirects = config.isFollowRedirects();
            if (newReadTimeout != this.readTimeout || newFollowRedirects != this.followRedirects) {
                this.cachedRequestConfig = (newReadTimeout == DEFAULT_TIMEOUT_MS && newFollowRedirects)
                        ? DEFAULT_REQUEST_CONFIG
                        : requestConfig(newReadTimeout, newFollowRedirects);
            }
            if (newConnectTimeout != this.connectTimeout || newReadTimeout != this.readTimeout) {
                this.cachedConnectionConfig = (newConnectTimeout == DEFAULT_TIMEOUT_MS && newReadTimeout == DEFAULT_TIMEOUT_MS)
                        ? DEFAULT_CONNECTION_CONFIG
                        : connectionConfig(newConnectTimeout, newReadTimeout);
            }
            this.readTimeout = newReadTimeout;
            this.connectTimeout = newConnectTimeout;
            this.followRedirects = newFollowRedirects;
            this.trustAllSsl = config.isSslEnabled() && config.isSslTrustAll();
            if (config.getCharset() != null) {
                this.charset = config.getCharset();
            }
            if (requiresFallback(config)) {
                ApacheHttpClient fallback = this.fallbackClient;
                if (fallback == null) {
                    fallback = new ApacheHttpClient();
                    this.fallbackClient = fallback;
                }
                fallback.apply(config);
            } else {
                closeFallbackQuietly();
            }
        }

        @Override
        public HttpResponse invoke(HttpRequest request) {
            ApacheHttpClient fallback = this.fallbackClient;
            if (fallback != null) {
                return fallback.invoke(request);
            }
            if (closed.get()) {
                return invokeWithOneShotFallback(request);
            }
            try {
                ClassicHttpRequest classicRequest = buildClassicRequest(request, this.charset);
                this.currentRequest = classicRequest;
                HttpClientContext context = HttpClientContext.create();
                context.setCookieStore(this.cookieStore);
                context.setRequestConfig(this.cachedRequestConfig);
                RequestInvocation invocation = new RequestInvocation(request, this.logger);
                context.setAttribute(INVOCATION_ATTRIBUTE, invocation);
                ConnectionConfig connConfig = this.cachedConnectionConfig;
                CloseableHttpClient activeClient = clientFor(this.trustAllSsl);
                if (activeClient == null) {
                    return invokeWithOneShotFallback(request);
                }
                HttpResponse response;
                if (connConfig == DEFAULT_CONNECTION_CONFIG) {
                    response = activeClient.execute(
                            classicRequest, context, hcResponse -> buildResponse(hcResponse, invocation.startTime));
                } else {
                    response = ScopedValue.where(ACTIVE_CONNECTION_CONFIG, connConfig).call(() ->
                            activeClient.execute(
                                    classicRequest, context, hcResponse -> buildResponse(hcResponse, invocation.startTime)));
                }
                this.currentRequest = null;
                mergeCookiesFromStore(this.cookieStore, response);
                response.setRequest(request);
                response.setStrictParsing(this.strictResponseParsing);
                this.logger.logResponse(response);
                return response;
            } catch (Exception e) {
                throw new RuntimeException(e);
            } finally {
                this.currentRequest = null;
            }
        }

        private HttpResponse invokeWithOneShotFallback(HttpRequest request) {
            try (ApacheHttpClient oneShot = new ApacheHttpClient()) {
                if (this.lastConfig != null) {
                    oneShot.apply(this.lastConfig);
                }
                return oneShot.invoke(request);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }

        @Override
        public void abort() {
            ClassicHttpRequest active = this.currentRequest;
            if (active instanceof HttpUriRequestBase uriRequest) {
                uriRequest.abort();
                LOGGER.warn("http request aborted");
            }
            ApacheHttpClient fallback = this.fallbackClient;
            if (fallback != null) {
                fallback.abort();
            }
        }

        @Override
        public void close() {
            this.cookieStore.clear();
            closeFallbackQuietly();
        }

        private void closeFallbackQuietly() {
            ApacheHttpClient fallback = this.fallbackClient;
            if (fallback != null) {
                this.fallbackClient = null;
                try {
                    fallback.close();
                } catch (Exception e) {
                    LOGGER.warn("error closing fallback http client: {}", e.getMessage());
                }
            }
        }
    }

    private static final class RequestInvocation {
        final HttpRequest request;
        final HttpLogger logger;
        long startTime;

        RequestInvocation(HttpRequest request, HttpLogger logger) {
            this.request = request;
            this.logger = logger;
        }
    }
}
