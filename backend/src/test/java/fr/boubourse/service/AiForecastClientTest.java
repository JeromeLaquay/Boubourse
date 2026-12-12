package fr.boubourse.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AiForecastClientTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void acceptsAndRoundsABoundedNumericScore() throws Exception {
        var result = AiForecastClient.parsePrediction("""
                {"score":62.345,"explanation":"Clôture et actualité favorables."}
                """, "model-test", json);
        assertEquals(new BigDecimal("62.35"), result.score());
        assertEquals("model-test", result.model());
        assertEquals(new BigDecimal("0.00"),
                AiForecastClient.parsePrediction("{\"score\":0,\"explanation\":\"Baisse\"}", "m", json).score());
    }

    @Test
    void doesNotCoerceAnInvalidResponseIntoAPrediction() {
        for (String value : new String[] {"-0.01", "100.01", "\"65\"", "null", "1e1000"}) {
            assertThrows(AiForecastClient.ForecastException.class, () -> AiForecastClient.parsePrediction(
                    "{\"score\":" + value + ",\"explanation\":\"Test\"}", "m", json));
        }
        assertThrows(AiForecastClient.ForecastException.class, () ->
                AiForecastClient.parsePrediction("{\"score\":65}", "m", json));
        assertThrows(JsonProcessingException.class, () ->
                AiForecastClient.parsePrediction("{\"score\":65,\"explanation\":\"Test\"} {}", "m", json));
    }
}
