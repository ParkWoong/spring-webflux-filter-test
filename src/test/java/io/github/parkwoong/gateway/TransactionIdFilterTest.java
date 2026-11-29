package io.github.parkwoong.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.parkwoong.gateway.filter.TransactionIdFilter;
import io.github.parkwoong.gateway.properties.FilterProperties;

import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

import reactor.core.publisher.Mono;

class TransactionIdFilterTest {
    @Test
    void createsTransactionIdWhenMissing() {
        FilterProperties props = new FilterProperties();
        props.setDefaultTransactionIdGenerationInfix("REQ");
        MockServerWebExchange exchange =
                MockServerWebExchange.from(MockServerHttpRequest.get("/sample"));
        new TransactionIdFilter(props).filter(exchange, e -> Mono.empty()).block();
        String transactionId = exchange.getAttribute(FilterProperties.TRANSACTION_ID);
        assertNotNull(transactionId);
        assertEquals(30, transactionId.length());
        assertTrue(transactionId.substring(17).startsWith("REQ"));
    }

    @Test
    void keepsProvidedTransactionId() {
        FilterProperties props = new FilterProperties();
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/sample").header("transaction_id", "client-123"));
        new TransactionIdFilter(props).filter(exchange, e -> Mono.empty()).block();
        assertEquals("client-123", exchange.getAttribute(FilterProperties.TRANSACTION_ID));
    }
}
