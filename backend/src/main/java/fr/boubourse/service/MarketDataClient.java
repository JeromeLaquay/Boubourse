package fr.boubourse.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;

import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

@Component
public class MarketDataClient {
    private final RestClient restClient;
    private final String baseUrl;

    public MarketDataClient(RestClient.Builder builder,
                            @Value("${boubourse.market-data.base-url}") String baseUrl) {
        var requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
        requestFactory.setReadTimeout(Duration.ofSeconds(120));
        this.restClient = builder.requestFactory(requestFactory).build();
        this.baseUrl = baseUrl;
    }

    public ProviderResponse<OhlcvBar> history(String symbol, LocalDate start, LocalDate endDate) {
        try {
            var uri = UriComponentsBuilder.fromUriString(baseUrl)
                    .path("/ohlcv/{symbol}").queryParam("start", start).queryParam("end", endDate)
                    .buildAndExpand(symbol).encode().toUri();
            OhlcvResponse response = restClient.get().uri(uri).retrieve().body(OhlcvResponse.class);
            return response == null ? ProviderResponse.failure(symbol, "MARKETSTACK",
                    "Réponse Marketstack vide.", false, true)
                    : response.asProviderResponse();
        } catch (RestClientException exception) {
            boolean rateLimited = exception instanceof RestClientResponseException responseException
                    && responseException.getStatusCode().value() == 429;
            return ProviderResponse.failure(symbol, "MARKETSTACK",
                    "Échec du service local Marketstack: " + exception.getMessage(),
                    rateLimited, true);
        }
    }

    public ProviderResponse<ProviderArticle> news(String symbol, OffsetDateTime after,
                                                 OffsetDateTime before) {
        try {
            var uri = UriComponentsBuilder.fromUriString(baseUrl)
                    .path("/news/{symbol}").queryParam("after", after.toInstant()).queryParam("before", before.toInstant())
                    .buildAndExpand(symbol).encode().toUri();
            NewsResponse response = restClient.get().uri(uri).retrieve().body(NewsResponse.class);
            return response == null ? ProviderResponse.failure(symbol, "Réponse yfinance vide.")
                    : response.asProviderResponse();
        } catch (RestClientException exception) {
            return ProviderResponse.failure(symbol, "Échec du service local yfinance: " + exception.getMessage());
        }
    }

    public record ProviderResponse<T>(boolean success, String symbol, String source,
                                      String message, OffsetDateTime retrievedAt, List<T> items,
                                      boolean rateLimited, boolean shouldStop) {
        public ProviderResponse(boolean success, String symbol, String source, String message,
                                OffsetDateTime retrievedAt, List<T> items) {
            this(success, symbol, source, message, retrievedAt, items, false, false);
        }

        public ProviderResponse(boolean success, String symbol, String source, String message,
                                OffsetDateTime retrievedAt, List<T> items, boolean rateLimited) {
            this(success, symbol, source, message, retrievedAt, items, rateLimited, rateLimited);
        }

        static <T> ProviderResponse<T> failure(String symbol, String message) {
            return failure(symbol, "YAHOO_FINANCE", message, false, false);
        }

        static <T> ProviderResponse<T> failure(String symbol, String source, String message,
                                               boolean rateLimited, boolean shouldStop) {
            return new ProviderResponse<>(false, symbol, source, message, null,
                    List.of(), rateLimited, shouldStop);
        }
    }

    public record OhlcvBar(LocalDate sessionDate, BigDecimal open, BigDecimal high,
                           BigDecimal low, BigDecimal close, long volume) {
    }

    public record ProviderArticle(String articleKey, String title, String summary,
                                  String publisher, String url, OffsetDateTime publishedAt,
                                  String source, BigDecimal sentimentScore,
                                  String sentimentModelVersion) {
    }

    public record OhlcvResponse(boolean success, String symbol, String source, String message,
                                OffsetDateTime retrievedAt, List<OhlcvBar> bars,
                                boolean rateLimited, boolean shouldStop) {
        ProviderResponse<OhlcvBar> asProviderResponse() {
            return new ProviderResponse<>(success, symbol, source, message, retrievedAt,
                    bars == null ? List.of() : bars, rateLimited, shouldStop);
        }
    }

    public record NewsResponse(boolean success, String symbol, String source, String message,
                               OffsetDateTime retrievedAt, List<ProviderArticle> articles) {
        ProviderResponse<ProviderArticle> asProviderResponse() {
            return new ProviderResponse<>(success, symbol, source, message, retrievedAt,
                    articles == null ? List.of() : articles);
        }
    }
}
