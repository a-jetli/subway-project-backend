package io.github.ajetli.subway.schedule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;

class GtfsCsvReaderTest {

    @Test
    void splitsPlainValuesOnCommas() {
        List<String> values = GtfsCsvReader.splitLine("101N,Van Cortlandt Park-242 St,40.889248");

        assertEquals(List.of("101N", "Van Cortlandt Park-242 St", "40.889248"), values);
    }

    @Test
    void keepsEmptyValues() {
        List<String> values = GtfsCsvReader.splitLine("101,,1,");

        assertEquals(List.of("101", "", "1", ""), values);
    }

    @Test
    void keepsCommasInsideQuotedValues() {
        List<String> values = GtfsCsvReader.splitLine("1,\"Van Cortlandt Park-242 St, Bronx\",D82233");

        assertEquals(List.of("1", "Van Cortlandt Park-242 St, Bronx", "D82233"), values);
    }

    @Test
    void turnsTwoQuotesInsideQuotesIntoOne() {
        List<String> values = GtfsCsvReader.splitLine("\"the \"\"Q\"\" train\",x");

        assertEquals(List.of("the \"Q\" train", "x"), values);
    }

    @Test
    void rejectsAQuoteThatIsNeverClosed() {
        assertThrows(IllegalArgumentException.class, () -> GtfsCsvReader.splitLine("1,\"unfinished"));
    }
}
