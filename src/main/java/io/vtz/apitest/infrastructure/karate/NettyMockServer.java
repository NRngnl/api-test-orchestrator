package io.vtz.apitest.infrastructure.karate;

import io.karatelabs.common.Resource;
import io.karatelabs.core.MockHandler;
import io.karatelabs.core.SslUtils;
import io.karatelabs.gherkin.Feature;
import io.karatelabs.http.HttpRequest;
import io.karatelabs.http.HttpResponse;
import io.karatelabs.http.HttpUtils;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.AdaptiveByteBufAllocator;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.ChannelPromise;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.SingleThreadEventLoop;
import io.netty.channel.group.ChannelGroup;
import io.netty.channel.group.DefaultChannelGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpDecoderConfig;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpObject;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.HttpStatusClass;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.TooLongHttpHeaderException;
import io.netty.handler.codec.http.TooLongHttpLineException;
import io.netty.handler.codec.http.cors.CorsConfig;
import io.netty.handler.codec.http.cors.CorsConfigBuilder;
import io.netty.handler.codec.http.cors.CorsHandler;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.ssl.util.SelfSignedCertificate;
import io.netty.util.ReferenceCountUtil;
import io.netty.util.concurrent.Promise;
import io.netty.util.concurrent.ScheduledFuture;
import io.vtz.apitest.domain.mock.MockServerSpec;
import io.vtz.apitest.domain.mock.StopMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

final class NettyMockServer {
    private static final Logger LOG = LoggerFactory.getLogger(NettyMockServer.class);
    private static final int DEFAULT_MAX_INITIAL_LINE_LENGTH = 4096;
    private static final int DEFAULT_MAX_HEADER_SIZE = 8192;
    private static final int DEFAULT_MAX_CONTENT_LENGTH = 1_048_576;
    private static final long STOP_TIMEOUT_MILLIS = 15_000;
    private static final long FAST_CHANNELS_CLOSE_MILLIS = 1_000;
    private static final long SELF_SIGNED_VALIDITY_MILLIS = 365L * 24 * 60 * 60 * 1000;
    private static final int DEFAULT_WORKER_THREADS = 2;
    private static final int MAX_CACHE_ENTRIES = 64;
    private static final ByteBufAllocator HEAP_ADAPTIVE_ALLOCATOR = new AdaptiveByteBufAllocator(false);

    private static final BoundedCache<FeatureCacheKey, Feature> FEATURE_CACHE = new BoundedCache<>(MAX_CACHE_ENTRIES);
    private static final BoundedCache<PemCacheKey, SslContext> PEM_SSL_CACHE = new BoundedCache<>(MAX_CACHE_ENTRIES);
    private static final Object SELF_SIGNED_LOCK = new Object();
    private static volatile SslContext cachedSelfSignedSslContext;

    private static final Method RELEASE_HTTP_CLIENTS = resolveReleaseHttpClients();

    private static final HttpDecoderConfig HTTP_DECODER_CONFIG = new HttpDecoderConfig()
            .setMaxInitialLineLength(DEFAULT_MAX_INITIAL_LINE_LENGTH)
            .setMaxHeaderSize(DEFAULT_MAX_HEADER_SIZE);

    private static final ConnectionCloseOutboundHandler CONNECTION_CLOSE_HANDLER =
            new ConnectionCloseOutboundHandler();

    private static final CorsConfig CORS_CONFIG = CorsConfigBuilder.forAnyOrigin()
            .allowNullOrigin()
            .allowedRequestHeaders(HttpUtils.Header.keys())
            .allowedRequestMethods(
                    HttpMethod.GET,
                    HttpMethod.POST,
                    HttpMethod.PUT,
                    HttpMethod.DELETE,
                    HttpMethod.PATCH,
                    HttpMethod.HEAD)
            .build();

    private static final class SharedLoops {
        static final EventLoopGroup BOSS = new MultiThreadIoEventLoopGroup(
                1, daemonThreadFactory("ato-mock-boss-"), NioIoHandler.newFactory());
        static final EventLoopGroup WORKERS = new MultiThreadIoEventLoopGroup(
                configuredWorkerThreads(), daemonThreadFactory("ato-mock-worker-"), NioIoHandler.newFactory());

        private static int configuredWorkerThreads() {
            String value = System.getProperty("io.netty.eventLoopThreads");
            if (value == null || value.isBlank()) {
                return DEFAULT_WORKER_THREADS;
            }
            try {
                int parsed = Integer.parseInt(value.trim());
                return parsed > 0 ? parsed : DEFAULT_WORKER_THREADS;
            } catch (NumberFormatException e) {
                return DEFAULT_WORKER_THREADS;
            }
        }

        private static ThreadFactory daemonThreadFactory(String prefix) {
            AtomicInteger counter = new AtomicInteger();
            return runnable -> {
                Thread thread = new Thread(runnable, prefix + counter.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            };
        }
    }

    private final Channel serverChannel;
    private final ChannelGroup acceptedChannels = new DefaultChannelGroup(SharedLoops.BOSS.next());
    private final ExecutorService handlers = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("ato-mock-handler-", 0).factory());
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicReference<LockedHandler> activeHandler;
    private final int port;
    private final TransportKey transportKey;
    private final boolean ssl;

    private NettyMockServer(int requestedPort, PreparedHandler prepared) {
        this.activeHandler = new AtomicReference<>(prepared.handler());
        this.transportKey = prepared.transportKey();
        this.ssl = prepared.sslContext() != null;
        this.serverChannel = bindChannel(requestedPort, prepared.sslContext(), prepared.transportKey().keepAlive());
        this.port = ((InetSocketAddress) serverChannel.localAddress()).getPort();
    }

    static PreparedHandler prepare(MockServerSpec spec) {
        Feature feature = loadFeature(spec.feature());
        SslContext sslContext = resolveSslContext(spec);
        String pathPrefix = spec.pathPrefix() == null || spec.pathPrefix().isBlank() ? null : spec.pathPrefix();
        MockHandler mockHandler = new MockHandler(
                List.of(feature),
                spec.args().isEmpty() ? null : spec.args(),
                pathPrefix,
                spec.javaBridgeEnabled(),
                spec.requestExpressionsEnabled());
        TransportKey key = new TransportKey(sslContext, spec.keepAlive());
        return new PreparedHandler(new LockedHandler(mockHandler), sslContext, key);
    }

    static NettyMockServer bind(int requestedPort, PreparedHandler prepared) {
        return new NettyMockServer(requestedPort, prepared);
    }

    private Channel bindChannel(int requestedPort, SslContext sslContext, boolean keepAlive) {
        ServerBootstrap bootstrap = new ServerBootstrap()
                .group(SharedLoops.BOSS, SharedLoops.WORKERS)
                .channel(NioServerSocketChannel.class)
                .option(ChannelOption.SO_REUSEADDR, true)
                .option(ChannelOption.ALLOCATOR, HEAP_ADAPTIVE_ALLOCATOR)
                .childOption(ChannelOption.ALLOCATOR, HEAP_ADAPTIVE_ALLOCATOR)
                .childHandler(new ChannelInitializer<Channel>() {
                    @Override
                    protected void initChannel(Channel channel) {
                        if (closed.get()) {
                            channel.close();
                            return;
                        }
                        acceptedChannels.add(channel);
                        if (closed.get()) {
                            channel.close();
                            return;
                        }
                        ChannelPipeline pipeline = channel.pipeline();
                        if (sslContext != null) {
                            pipeline.addLast(sslContext.newHandler(channel.alloc()));
                        }
                        pipeline.addLast(new HttpServerCodec(HTTP_DECODER_CONFIG));
                        if (!keepAlive) {
                            pipeline.addLast(CONNECTION_CLOSE_HANDLER);
                        }
                        pipeline.addLast(new DecoderFailureHandler());
                        pipeline.addLast(new HttpObjectAggregator(DEFAULT_MAX_CONTENT_LENGTH));
                        pipeline.addLast(new CorsHandler(CORS_CONFIG));
                        pipeline.addLast(new RequestHandler(NettyMockServer.this));
                    }
                });
        try {
            return bootstrap.bind(new InetSocketAddress(requestedPort)).sync().channel();
        } catch (InterruptedException e) {
            handlers.shutdownNow();
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while binding mock server on port " + requestedPort, e);
        } catch (Exception e) {
            handlers.shutdownNow();
            throw e instanceof RuntimeException runtimeException
                    ? runtimeException
                    : new RuntimeException(e);
        }
    }

    int port() {
        return port;
    }

    boolean isSsl() {
        return ssl;
    }

    String url() {
        return (ssl ? "https" : "http") + "://localhost:" + port;
    }

    TransportKey transportKey() {
        return transportKey;
    }

    LockedHandler swapHandler(LockedHandler replacement) {
        return activeHandler.getAndSet(replacement);
    }

    void setVariable(String key, Object value) {
        activeHandler.get().setVariable(key, value);
    }

    Object getVariable(String key) {
        return activeHandler.get().getVariable(key);
    }

    void stop(StopMode mode) {
        closed.set(true);
        if (serverChannel != null) {
            closeServerChannel(serverChannel);
        }
        acceptedChannels.close().awaitUninterruptibly(
                mode == StopMode.WAIT ? STOP_TIMEOUT_MILLIS : FAST_CHANNELS_CLOSE_MILLIS);
        handlers.shutdown();
        if (mode == StopMode.WAIT) {
            awaitHandlersTermination();
            activeHandler.get().releaseHttpClients();
        } else {
            activeHandler.get().releaseHttpClientsIfIdle();
        }
    }

    private static void closeServerChannel(Channel serverChannel) {
        serverChannel.close().awaitUninterruptibly(STOP_TIMEOUT_MILLIS);
        if (serverChannel.eventLoop() instanceof SingleThreadEventLoop eventLoop) {
            Promise<Void> flushed = eventLoop.newPromise();
            eventLoop.execute(() -> {
                Runnable completeAfterSelect = () -> eventLoop.execute(() -> flushed.trySuccess(null));
                if (serverChannel.isRegistered()) {
                    serverChannel.deregister().addListener(ignored ->
                            eventLoop.executeAfterEventLoopIteration(completeAfterSelect));
                } else {
                    eventLoop.executeAfterEventLoopIteration(completeAfterSelect);
                }
            });
            flushed.awaitUninterruptibly(STOP_TIMEOUT_MILLIS);
        }
    }

    private void awaitHandlersTermination() {
        try {
            if (!handlers.awaitTermination(STOP_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) {
                handlers.shutdownNow();
                if (!handlers.awaitTermination(STOP_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) {
                    LOG.warn("mock server on port {} stopped with a request still running", port);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while stopping mock server on port " + port, e);
        }
    }

    static EventLoopGroup sharedWorkerGroup() {
        return SharedLoops.WORKERS;
    }

    static int featureCacheSize() {
        return FEATURE_CACHE.size();
    }

    static int pemSslCacheSize() {
        return PEM_SSL_CACHE.size();
    }

    private static Feature loadFeature(String featurePath) {
        Resource resource = Resource.path(featurePath);
        long lastModified = resource.getLastModified();
        long size = localFileSize(resource);
        FeatureCacheKey key = new FeatureCacheKey(featurePath, lastModified, size);
        return FEATURE_CACHE.getOrCompute(key, ignored -> Feature.read(resource));
    }

    private static long localFileSize(Resource resource) {
        if (!resource.isLocalFile()) {
            return -1;
        }
        Path path = resource.getPath();
        if (path == null) {
            return -1;
        }
        try {
            return Files.size(path);
        } catch (IOException e) {
            return -1;
        }
    }

    private static SslContext resolveSslContext(MockServerSpec spec) {
        if (!spec.ssl()) {
            return null;
        }
        String certPath = normalizeBlank(spec.certPath());
        String keyPath = normalizeBlank(spec.keyPath());
        if (certPath != null && keyPath != null) {
            File certFile = new File(certPath);
            File keyFile = new File(keyPath);
            PemCacheKey key = new PemCacheKey(
                    certPath,
                    keyPath,
                    certFile.lastModified(),
                    certFile.length(),
                    keyFile.lastModified(),
                    keyFile.length());
            return PEM_SSL_CACHE.getOrCompute(key, ignored -> SslUtils.createNettySslContext(certFile, keyFile));
        }
        return selfSignedSslContext();
    }

    @SuppressWarnings("deprecation")
    private static SslContext selfSignedSslContext() {
        SslContext existing = cachedSelfSignedSslContext;
        if (existing != null) {
            return existing;
        }
        synchronized (SELF_SIGNED_LOCK) {
            if (cachedSelfSignedSslContext != null) {
                return cachedSelfSignedSslContext;
            }
            Date now = new Date();
            Date expiry = new Date(now.getTime() + SELF_SIGNED_VALIDITY_MILLIS);
            SelfSignedCertificate generated = null;
            try {
                generated = new SelfSignedCertificate("localhost", now, expiry);
                SslContext built = SslContextBuilder.forServer(generated.certificate(), generated.privateKey()).build();
                cachedSelfSignedSslContext = built;
                return built;
            } catch (Exception e) {
                throw new RuntimeException("failed to generate self-signed SSL context: " + e.getMessage(), e);
            } finally {
                if (generated != null) {
                    generated.delete();
                }
            }
        }
    }

    private static String normalizeBlank(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static Method resolveReleaseHttpClients() {
        try {
            Method method = MockHandler.class.getDeclaredMethod("releaseHttpClients");
            method.setAccessible(true);
            return method;
        } catch (RuntimeException | ReflectiveOperationException e) {
            return null;
        }
    }

    record TransportKey(SslContext sslContext, boolean keepAlive) {
    }

    record PreparedHandler(LockedHandler handler, SslContext sslContext, TransportKey transportKey) {
    }

    static final class LockedHandler {
        private final MockHandler handler;
        private final ReentrantLock lock = new ReentrantLock();

        LockedHandler(MockHandler handler) {
            this.handler = handler;
        }

        HttpResponse apply(HttpRequest request) {
            lock.lock();
            try {
                return handler.apply(request);
            } finally {
                lock.unlock();
            }
        }

        void setVariable(String key, Object value) {
            lock.lock();
            try {
                handler.getGlobals().put(key, value);
            } finally {
                lock.unlock();
            }
        }

        Object getVariable(String key) {
            lock.lock();
            try {
                return handler.getVariable(key);
            } finally {
                lock.unlock();
            }
        }

        void releaseHttpClients() {
            if (RELEASE_HTTP_CLIENTS == null) {
                return;
            }
            lock.lock();
            try {
                RELEASE_HTTP_CLIENTS.invoke(handler);
            } catch (RuntimeException | ReflectiveOperationException e) {
                LOG.debug("could not release mock HTTP clients: {}", e.toString());
            } finally {
                lock.unlock();
            }
        }

        void releaseHttpClientsIfIdle() {
            if (RELEASE_HTTP_CLIENTS == null || !lock.tryLock()) {
                return;
            }
            try {
                RELEASE_HTTP_CLIENTS.invoke(handler);
            } catch (RuntimeException | ReflectiveOperationException e) {
                LOG.debug("could not release mock HTTP clients: {}", e.toString());
            } finally {
                lock.unlock();
            }
        }
    }

    private static final class BoundedCache<K, V> {
        private final int maxEntries;
        private final Map<K, V> entries;

        private BoundedCache(int maxEntries) {
            this.maxEntries = maxEntries;
            this.entries = new LinkedHashMap<>(Math.min(maxEntries, 16), 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                    return size() > BoundedCache.this.maxEntries;
                }
            };
        }

        V getOrCompute(K key, Function<K, V> loader) {
            synchronized (entries) {
                V existing = entries.get(key);
                if (existing != null) {
                    return existing;
                }
            }
            V loaded = loader.apply(key);
            synchronized (entries) {
                V existing = entries.get(key);
                if (existing != null) {
                    return existing;
                }
                if (loaded != null) {
                    entries.put(key, loaded);
                }
                return loaded;
            }
        }

        int size() {
            synchronized (entries) {
                return entries.size();
            }
        }
    }

    private record FeatureCacheKey(String featurePath, long lastModified, long size) {
    }

    private record PemCacheKey(
            String certPath,
            String keyPath,
            long certLastModified,
            long certLength,
            long keyLastModified,
            long keyLength) {
    }

    @ChannelHandler.Sharable
    private static final class ConnectionCloseOutboundHandler extends ChannelOutboundHandlerAdapter {
        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
            if (msg instanceof io.netty.handler.codec.http.HttpResponse response) {
                if (response.status().codeClass() == HttpStatusClass.INFORMATIONAL) {
                    ctx.write(msg, promise);
                    return;
                }
                HttpHeaders headers = response.headers();
                String connection = headers.get(HttpHeaderNames.CONNECTION);
                if (connection == null) {
                    headers.set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);
                    ctx.write(msg, promise.unvoid()).addListener(ChannelFutureListener.CLOSE);
                    return;
                }
                if (HttpHeaderValues.CLOSE.contentEqualsIgnoreCase(connection)) {
                    ctx.write(msg, promise.unvoid()).addListener(ChannelFutureListener.CLOSE);
                    return;
                }
            }
            ctx.write(msg, promise);
        }
    }

    private static final class DecoderFailureHandler extends ChannelInboundHandlerAdapter {
        private boolean rejected;

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            if (rejected) {
                ReferenceCountUtil.release(msg);
                return;
            }
            if (!(msg instanceof HttpObject httpObject) || !httpObject.decoderResult().isFailure()) {
                ctx.fireChannelRead(msg);
                return;
            }
            rejected = true;
            Throwable cause = httpObject.decoderResult().cause();
            ReferenceCountUtil.release(msg);
            HttpResponseStatus status;
            if (cause instanceof TooLongHttpHeaderException) {
                status = HttpResponseStatus.REQUEST_HEADER_FIELDS_TOO_LARGE;
            } else if (cause instanceof TooLongHttpLineException) {
                status = HttpResponseStatus.REQUEST_URI_TOO_LONG;
            } else {
                status = HttpResponseStatus.BAD_REQUEST;
            }
            LOG.warn("bad request: {}", cause.getMessage());
            ctx.writeAndFlush(errorResponse(status, status.reasonPhrase())).addListener(ChannelFutureListener.CLOSE);
        }
    }

    private static final class RequestHandler extends SimpleChannelInboundHandler<FullHttpRequest> {
        private final NettyMockServer server;
        private ChannelFutureListener doneListener;
        private boolean inFlight;
        private boolean autoReadPaused;
        private Deque<Runnable> pending;

        RequestHandler(NettyMockServer server) {
            this.server = server;
        }

        @Override
        public void handlerAdded(ChannelHandlerContext ctx) {
            this.doneListener = future -> onRequestDone(ctx);
        }

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, FullHttpRequest nettyRequest) {
            HttpRequest karateRequest;
            try {
                karateRequest = toRequest(nettyRequest, server.ssl);
            } catch (Exception e) {
                LOG.warn("bad request '{}': {}", nettyRequest.uri(), e.getMessage());
                String message = "bad request: " + e.getMessage();
                if (!inFlight) {
                    ctx.writeAndFlush(errorResponse(HttpResponseStatus.BAD_REQUEST, message));
                    return;
                }
                enqueue(ctx, () -> {
                    try {
                        ctx.writeAndFlush(errorResponse(HttpResponseStatus.BAD_REQUEST, message))
                                .addListener(doneListener);
                    } catch (Throwable t) {
                        onRequestDone(ctx);
                        if (ctx.channel().isActive()) {
                            ctx.close();
                        }
                    }
                });
                return;
            }
            Runnable task = () -> handle(ctx, karateRequest, doneListener);
            if (!inFlight) {
                inFlight = true;
                dispatch(ctx, task);
            } else {
                enqueue(ctx, task);
            }
        }

        private void enqueue(ChannelHandlerContext ctx, Runnable task) {
            if (!autoReadPaused) {
                autoReadPaused = true;
                ctx.channel().config().setAutoRead(false);
            }
            if (pending == null) {
                pending = new ArrayDeque<>(2);
            }
            pending.addLast(task);
        }

        private void dispatch(ChannelHandlerContext ctx, Runnable task) {
            try {
                server.handlers.execute(task);
            } catch (RejectedExecutionException e) {
                onRequestDone(ctx);
                if (ctx.channel().isActive()) {
                    ctx.close();
                }
            }
        }

        private void onRequestDone(ChannelHandlerContext ctx) {
            if (!ctx.executor().inEventLoop()) {
                ctx.executor().execute(() -> onRequestDone(ctx));
                return;
            }
            if (pending != null) {
                Runnable next = pending.pollFirst();
                if (next != null) {
                    dispatch(ctx, next);
                    return;
                }
            }
            inFlight = false;
            if (autoReadPaused) {
                autoReadPaused = false;
                if (ctx.channel().isActive()) {
                    ctx.channel().config().setAutoRead(true);
                }
            }
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) {
            if (pending != null) {
                pending.clear();
            }
            inFlight = false;
            autoReadPaused = false;
            ctx.fireChannelInactive();
        }

        private void handle(ChannelHandlerContext ctx, HttpRequest request, ChannelFutureListener done) {
            try {
                HttpResponse karateResponse = server.activeHandler.get().apply(request);
                int delay = karateResponse.getDelay();
                if (karateResponse.isResetConnection()) {
                    Runnable reset = () -> {
                        ctx.channel().config().setOption(ChannelOption.SO_LINGER, 0);
                        ctx.close().addListener(done);
                    };
                    if (delay > 0) {
                        scheduleOnChannel(ctx, delay, reset, done);
                    } else {
                        reset.run();
                    }
                    return;
                }
                FullHttpResponse nettyResponse = toResponse(karateResponse);
                if (delay > 0) {
                    scheduleResponseOnChannel(ctx, delay, nettyResponse, done);
                } else {
                    ctx.writeAndFlush(nettyResponse).addListener(done);
                }
            } catch (Exception e) {
                LOG.error("mock handler error: {}", e.getMessage());
                ctx.writeAndFlush(errorResponse(HttpResponseStatus.INTERNAL_SERVER_ERROR, e.getMessage()))
                        .addListener(done);
            } catch (Throwable t) {
                LOG.error("mock handler error: {}", t.toString());
                try {
                    ctx.writeAndFlush(errorResponse(HttpResponseStatus.INTERNAL_SERVER_ERROR, t.getMessage()))
                            .addListener(done)
                            .addListener(ChannelFutureListener.CLOSE);
                } catch (Throwable writeFailure) {
                    onRequestDone(ctx);
                    if (ctx.channel().isActive()) {
                        ctx.close();
                    }
                }
            }
        }

        private static void scheduleOnChannel(
                ChannelHandlerContext ctx, int delayMillis, Runnable action, ChannelFutureListener done) {
            AtomicReference<ChannelFutureListener> closeListener = new AtomicReference<>();
            ScheduledFuture<?> scheduled = ctx.executor().schedule(() -> {
                ChannelFutureListener listener = closeListener.getAndSet(null);
                if (listener != null) {
                    ctx.channel().closeFuture().removeListener(listener);
                }
                action.run();
            }, delayMillis, TimeUnit.MILLISECONDS);
            ChannelFutureListener listener = closed -> {
                closeListener.set(null);
                if (scheduled.cancel(false)) {
                    done.operationComplete((ChannelFuture) closed);
                }
            };
            closeListener.set(listener);
            ctx.channel().closeFuture().addListener(listener);
        }

        private static void scheduleResponseOnChannel(
                ChannelHandlerContext ctx,
                int delayMillis,
                FullHttpResponse response,
                ChannelFutureListener done) {
            AtomicBoolean released = new AtomicBoolean();
            AtomicReference<ChannelFutureListener> closeListener = new AtomicReference<>();
            ScheduledFuture<?> scheduled = ctx.executor().schedule(() -> {
                ChannelFutureListener listener = closeListener.getAndSet(null);
                if (listener != null) {
                    ctx.channel().closeFuture().removeListener(listener);
                }
                if (!released.compareAndSet(false, true)) {
                    return;
                }
                if (!ctx.channel().isActive()) {
                    ReferenceCountUtil.safeRelease(response);
                    try {
                        done.operationComplete(ctx.newSucceededFuture());
                    } catch (Exception ignored) {
                    }
                    return;
                }
                ctx.writeAndFlush(response).addListener(done);
            }, delayMillis, TimeUnit.MILLISECONDS);
            ChannelFutureListener listener = closed -> {
                closeListener.set(null);
                if (scheduled.cancel(false) && released.compareAndSet(false, true)) {
                    ReferenceCountUtil.safeRelease(response);
                    done.operationComplete((ChannelFuture) closed);
                }
            };
            closeListener.set(listener);
            ctx.channel().closeFuture().addListener(listener);
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            if (cause instanceof SocketException && (!ctx.channel().isActive() || server.closed.get())) {
                LOG.debug("mock pipeline socket closed: {}", cause.toString());
                ctx.close();
                return;
            }
            if (cause instanceof SocketException) {
                LOG.debug("mock pipeline connection reset: {}", cause.toString());
                ctx.close();
                return;
            }
            LOG.error("mock pipeline error: {}", cause.toString());
            if (ctx.channel().isActive()) {
                ctx.writeAndFlush(errorResponse(HttpResponseStatus.INTERNAL_SERVER_ERROR, cause.getMessage()))
                        .addListener(ChannelFutureListener.CLOSE);
            } else {
                ctx.close();
            }
        }
    }

    private static HttpRequest toRequest(FullHttpRequest nettyRequest, boolean ssl) {
        HttpRequest request = new HttpRequest();
        request.setUrl(nettyRequest.uri());
        request.setMethod(nettyRequest.method().name());
        HttpHeaders nettyHeaders = nettyRequest.headers();
        Map<String, List<String>> headers = HashMap.newHashMap(nettyHeaders.size());
        String host = null;
        String forwardedProto = null;
        for (Map.Entry<String, String> entry : nettyHeaders) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (host == null && HttpHeaderNames.HOST.contentEqualsIgnoreCase(key)) {
                host = value;
            } else if (forwardedProto == null && "X-Forwarded-Proto".equalsIgnoreCase(key)) {
                forwardedProto = value;
            }
            List<String> existing = headers.get(key);
            if (existing == null) {
                headers.put(key, List.of(value));
            } else if (existing instanceof ArrayList<String> list) {
                list.add(value);
            } else {
                List<String> list = new ArrayList<>(existing.size() + 1);
                list.addAll(existing);
                list.add(value);
                headers.put(key, list);
            }
        }
        request.setHeaders(headers);
        if (host != null) {
            String proto = forwardedProto != null ? forwardedProto : (ssl ? "https" : "http");
            request.setUrlBase(proto + "://" + host);
        }
        ByteBuf content = nettyRequest.content();
        int readable = content.readableBytes();
        if (readable > 0) {
            byte[] bytes = new byte[readable];
            content.readBytes(bytes);
            request.setBody(bytes);
        }
        return request;
    }

    private static FullHttpResponse toResponse(HttpResponse karateResponse) {
        String statusText = karateResponse.getStatusText();
        HttpResponseStatus status = statusText == null
                ? HttpResponseStatus.valueOf(karateResponse.getStatus())
                : HttpResponseStatus.valueOf(karateResponse.getStatus(), statusText);
        byte[] bodyBytes = karateResponse.getBodyBytes();
        int bodyLength = bodyBytes == null ? 0 : bodyBytes.length;
        ByteBuf content = bodyLength == 0
                ? Unpooled.EMPTY_BUFFER
                : Unpooled.wrappedBuffer(bodyBytes);
        DefaultFullHttpResponse response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, status, content);
        HttpHeaders responseHeaders = response.headers();
        Map<String, List<String>> headers = karateResponse.getHeaders();
        if (headers != null && !headers.isEmpty()) {
            for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
                List<String> values = entry.getValue();
                if (values == null || values.isEmpty()) {
                    continue;
                }
                String name = entry.getKey();
                if (values.size() == 1) {
                    responseHeaders.add(name, values.getFirst());
                } else {
                    for (int i = 0, size = values.size(); i < size; i++) {
                        responseHeaders.add(name, values.get(i));
                    }
                }
            }
        }
        responseHeaders.set(HttpHeaderNames.CONTENT_LENGTH, bodyLength);
        return response;
    }

    private static FullHttpResponse errorResponse(HttpResponseStatus status, String message) {
        String text = message == null ? String.valueOf(status.reasonPhrase()) : message;
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        DefaultFullHttpResponse response = new DefaultFullHttpResponse(
                HttpVersion.HTTP_1_1, status, Unpooled.wrappedBuffer(bytes));
        response.headers().set(HttpHeaderNames.CONTENT_TYPE, "text/plain");
        response.headers().set(HttpHeaderNames.CONTENT_LENGTH, bytes.length);
        return response;
    }

    @Override
    public boolean equals(Object other) {
        return this == other;
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(serverChannel);
    }
}
