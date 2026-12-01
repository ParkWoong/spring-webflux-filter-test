package io.github.parkwoong.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.parkwoong.gateway.history.History;
import io.github.parkwoong.gateway.history.HistoryRepository;
import io.github.parkwoong.gateway.filter.HistoryLogger;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.test.web.reactive.server.WebTestClient;

import reactor.core.publisher.Flux;

import java.nio.charset.StandardCharsets;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {"benchmark.logging-mode=sync",
                "spring.datasource.url=jdbc:h2:mem:history;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE"})
class HistoryLoggerTest {
    @Autowired ApplicationContext context;
    @Autowired HistoryRepository repository;

    @Test
    void storesSampleBodyAndMasksSensitiveHeader() {
        WebTestClient.bindToApplicationContext(context).build()
                .post().uri("/sample?token=hidden")
                .header("transaction_id", "sample-123")
                .header("Authorization", "Bearer secret")
                .contentType(MediaType.TEXT_PLAIN)
                .bodyValue("hello")
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class).isEqualTo("hello");

        History history = repository.findAll().stream()
                .filter(row -> "sample-123".equals(row.getTransactionId()))
                .findFirst().orElseThrow(IllegalStateException::new);
        assertEquals("/sample", history.getUri());
        assertEquals("hello", history.getRequestBody());
        assertEquals("hello", history.getResponseBody());
        assertTrue(history.getRequestHeaders().contains("Content-Type: text/plain"));
        assertTrue(history.getRequestHeaders().contains("Authorization: [redacted]"));
        assertFalse(history.getRequestHeaders().contains("secret"));
        assertTrue(history.getResponseHeaders().toLowerCase().contains("content-type: text/plain"));
    }

    @Test
    void combinesResponseChunksWithoutChangingTheResponse() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/sample"));
        new HistoryLogger.ResponseBodyDecorator(exchange)
                .writeWith(Flux.just(
                        exchange.getResponse().bufferFactory().wrap("he".getBytes(StandardCharsets.UTF_8)),
                        exchange.getResponse().bufferFactory().wrap("llo".getBytes(StandardCharsets.UTF_8))))
                .block();

        assertEquals("hello", new String((byte[]) exchange.getAttribute("response"), StandardCharsets.UTF_8));
        assertEquals("hello", exchange.getResponse().getBodyAsString().block());
    }
}
