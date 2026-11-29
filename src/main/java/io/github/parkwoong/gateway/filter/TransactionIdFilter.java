package io.github.parkwoong.gateway.filter;

import static io.github.parkwoong.gateway.properties.FilterProperties.TRANSACTION_ID;
import static io.github.parkwoong.gateway.util.TransactionIdGenerator.generate;

import io.github.parkwoong.gateway.properties.FilterProperties;

import lombok.RequiredArgsConstructor;

import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;

import reactor.core.publisher.Mono;

import java.util.List;

@Order(1)
@Component
@RequiredArgsConstructor
public class TransactionIdFilter implements WebFilter {

    private final FilterProperties filterProperties;

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {

        final List<String> transactionIds = exchange.getRequest().getHeaders().get(TRANSACTION_ID);

        final String transactionId =
                (transactionIds == null || transactionIds.isEmpty())
                        ? generate(filterProperties.getDefaultTransactionIdGenerationInfix())
                        : transactionIds.get(0);

        exchange.getAttributes().put(TRANSACTION_ID, transactionId);

        return chain.filter(exchange);
    }
}
