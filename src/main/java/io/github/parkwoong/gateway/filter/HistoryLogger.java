package io.github.parkwoong.gateway.filter;

import static io.github.parkwoong.gateway.properties.FilterProperties.TRANSACTION_ID;

import io.github.parkwoong.gateway.benchmark.BenchmarkMetrics;
import io.github.parkwoong.gateway.history.History;
import io.github.parkwoong.gateway.history.HistoryRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.reactivestreams.Publisher;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequestDecorator;
import org.springframework.http.server.reactive.ServerHttpResponseDecorator;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

@Slf4j
@Component
@Order(2)
@RequiredArgsConstructor
public class HistoryLogger implements WebFilter {

    private static final String RESPONSE = "response";
    private static final String RESPONSE_TRUNCATED = "responseTruncated";
    private static final int MAX_BODY_PREVIEW = 1024;
    private static final byte[] EMPTY_BYTES = {};

    private final HistoryRepository historyReposiroty;
    private final BenchmarkMetrics benchmarkMetrics;

    @Value("${benchmark.logging-mode:async}")
    private String loggingMode;

    @Value("${benchmark.db-delay-ms:0}")
    private long dbDelayMs;

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {

        if ("off".equals(loggingMode)
                || exchange.getRequest().getPath().value().startsWith("/benchmark/")) {
            return chain.filter(exchange);
        }

        final String transactionId = exchange.getAttribute(TRANSACTION_ID);

        final History history =
                History.builder()
                        .transactionId(transactionId)
                        .uri(exchange.getRequest().getPath().value())
                        .build();
        Mono<Void> filtered = DataBufferUtils.join(exchange.getRequest().getBody())
                .map(
                        databuffer -> {
                            final byte[] bytes = new byte[databuffer.readableByteCount()];

                            DataBufferUtils.release(databuffer.read(bytes));

                            return bytes;
                        })
                .defaultIfEmpty(EMPTY_BYTES)
                .doOnNext(
                        dataBytes -> {
                            history.setRequestHeaders(safeHeaders(exchange.getRequest().getHeaders()));
                            history.setRequestType(exchange.getRequest().getMethod().toString());
                            history.setRequestBody(safeBody(exchange, exchange.getRequest().getHeaders().getContentType(), dataBytes, false));

                            log.info("=======[Request] transaction_id : {}=======", history.getTransactionId());
                        })
                .flatMap(
                        bytes -> {
                            return chain.filter(
                                    exchange.mutate()
                                            .request(new RequestBodyDecorator(bytes, exchange))
                                            .response(new ResponseBodyDecorator(exchange))
                                            .build());
                        });

        if ("capture".equals(loggingMode)) {
            return filtered;
        }

        Mono<Void> save =
                Mono.fromRunnable(
                                () -> {
                                    benchmarkMetrics.submitted();
                                    try {
                                        if (dbDelayMs > 0) {
                                            Thread.sleep(dbDelayMs);
                                        }
                                        byte[] responseBytes = exchange.getAttribute(RESPONSE);
                                        boolean truncated = Boolean.TRUE.equals(exchange.getAttribute(RESPONSE_TRUNCATED));
                                        history.setResponseHeaders(safeHeaders(exchange.getResponse().getHeaders()));
                                        history.setResponseBody(safeBody(exchange, exchange.getResponse().getHeaders().getContentType(), responseBytes, truncated));
                                        history.setResponseStatus(
                                                String.valueOf(
                                                        exchange.getResponse().getRawStatusCode()));
                                        historyReposiroty.save(history);
                                        benchmarkMetrics.saved();
                                        log.info(
                                                "=======[Response] status : {}=======",
                                                history.getResponseStatus());
                                    } catch (Exception error) {
                                        benchmarkMetrics.failed();
                                        throw new IllegalStateException("History save failed", error);
                                    }
                                })
                        .subscribeOn(Schedulers.boundedElastic())
                        .then();

        if ("sync".equals(loggingMode)) {
            return filtered.then(save);
        }
        if ("async".equals(loggingMode)) {
            return filtered.doFinally(
                    signal ->
                            save.subscribe(
                                    unused -> {},
                                    error -> log.error("Asynchronous history save failed", error)));
        }
        return Mono.error(new IllegalArgumentException("Unknown benchmark.logging-mode: " + loggingMode));
    }

    private static String safeHeaders(HttpHeaders headers) {
        StringBuilder result = new StringBuilder();
        headers.forEach((name, values) -> {
            if (result.length() > 0) result.append('\n');
            String key = name.toLowerCase(Locale.ROOT);
            boolean visible = key.equals("content-type") || key.equals("content-length")
                    || key.equals("accept") || key.equals("transaction_id");
            result.append(name).append(": ")
                    .append(visible ? String.join(", ", values) : "[redacted]");
        });
        return result.toString();
    }

    private static String safeBody(ServerWebExchange exchange, MediaType type, byte[] bytes, boolean truncated) {
        if (!"/sample".equals(exchange.getRequest().getPath().value())
                || type == null || !MediaType.TEXT_PLAIN.isCompatibleWith(type)) return "[redacted]";
        if (bytes == null || bytes.length == 0) return "";
        String text = new String(bytes, StandardCharsets.UTF_8);
        return text.length() > MAX_BODY_PREVIEW
                ? text.substring(0, MAX_BODY_PREVIEW) + "...[truncated]"
                : text + (truncated ? "...[truncated]" : "");
    }

    private static void captureResponse(ServerWebExchange exchange, byte[] chunk) {
        byte[] previous = exchange.getAttribute(RESPONSE);
        if (previous == null) previous = EMPTY_BYTES;
        int copied = Math.min(chunk.length, Math.max(0, MAX_BODY_PREVIEW - previous.length));
        if (copied < chunk.length) exchange.getAttributes().put(RESPONSE_TRUNCATED, true);
        if (copied == 0) return;
        byte[] combined = Arrays.copyOf(previous, previous.length + copied);
        System.arraycopy(chunk, 0, combined, previous.length, copied);
        exchange.getAttributes().put(RESPONSE, combined);
    }

    public static class RequestBodyDecorator extends ServerHttpRequestDecorator {

        private final Flux<DataBuffer> flux;

        public RequestBodyDecorator(byte[] bytes, ServerWebExchange serverWebExchange) {
            super(serverWebExchange.getRequest());
            flux =
                    (bytes == null || bytes.length == 0)
                            ? Flux.empty()
                            : Flux.just(
                                    serverWebExchange.getResponse().bufferFactory().wrap(bytes));
        }

        @Override
        public Flux<DataBuffer> getBody() {
            return flux;
        }
    }

    public static class ResponseBodyDecorator extends ServerHttpResponseDecorator {

        private final ServerWebExchange exchange;

        public ResponseBodyDecorator(ServerWebExchange exchange) {
            super(exchange.getResponse());
            this.exchange = exchange;
        }

        @Override
        public Mono<Void> writeWith(Publisher<? extends DataBuffer> body) {
            return super.writeWith(Flux.from(body).map(dataBuffer -> {
                byte[] bytes = new byte[dataBuffer.readableByteCount()];
                DataBufferUtils.release(dataBuffer.read(bytes));
                captureResponse(exchange, bytes);
                return exchange.getResponse().bufferFactory().wrap(bytes);
            }));
        }
    }
}
