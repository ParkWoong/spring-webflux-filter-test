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
import org.springframework.http.server.reactive.ServerHttpRequestDecorator;
import org.springframework.http.server.reactive.ServerHttpResponseDecorator;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Slf4j
@Component
@Order(2)
@RequiredArgsConstructor
public class HistoryLogger implements WebFilter {

    private static final String RESPONSE = "response";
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
                        .uri(exchange.getRequest().getURI().toString())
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
                            history.setRequestHeaders("[redacted]");
                            history.setRequestType(exchange.getRequest().getMethod().toString());
                            history.setRequestBody("[redacted]");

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
                                        exchange.getAttributes().remove(RESPONSE);
                                        history.setResponseHeaders("[redacted]");
                                        history.setResponseBody("[redacted]");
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
        public Mono<Void> writeWith(
                Publisher<? extends DataBuffer>
                        body) { // ServerHttpResponseDecorator가 writeWith을 읽어오기 전에 데이터 핸들링을 해준다.
            if (body instanceof Mono) {
                final Mono<? extends DataBuffer> mono =
                        body == null ? null : (Mono<? extends DataBuffer>) body;

                return super.writeWith(
                                mono.map(
                                        databuffer -> {
                                            final byte[] bytes =
                                                    new byte[databuffer.readableByteCount()];

                                            DataBufferUtils.release(databuffer.read(bytes));
                                            exchange.getAttributes().put(RESPONSE, bytes);

                                            return exchange.getResponse()
                                                    .bufferFactory()
                                                    .wrap(bytes);
                                        }))
                        .onErrorResume(
                                e -> {
                                    e.printStackTrace();
                                    return Mono.empty();
                                });
            } else if (body instanceof Flux) {
                final Flux<? extends DataBuffer> flux = (Flux<? extends DataBuffer>) body;

                return super.writeWith(
                                flux.map(
                                        databuffer -> {
                                            final byte[] bytes =
                                                    new byte[databuffer.readableByteCount()];

                                            DataBufferUtils.release(databuffer.read(bytes));
                                            exchange.getAttributes().put(RESPONSE, bytes);

                                            return exchange.getResponse()
                                                    .bufferFactory()
                                                    .wrap(bytes);
                                        }))
                        .onErrorResume(
                                e -> {
                                    e.printStackTrace();
                                    return Mono.empty();
                                });
            }
            return super.writeWith(body);
        }
    }
}
