package io.github.ajetli.subway.schedule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class CsvFileReaderTest {

    @Test
    void splitsPlainValuesOnCommas() {
        List<String> values = CsvFileReader.splitLine("101N,Van Cortlandt Park-242 St,40.889248");

        assertEquals(List.of("101N", "Van Cortlandt Park-242 St", "40.889248"), values);
    }

    @Test
    void keepsEmptyValues() {
        List<String> values = CsvFileReader.splitLine("101,,1,");

        assertEquals(List.of("101", "", "1", ""), values);
    }

    @Test
    void keepsCommasInsideQuotedValues() {
        List<String> values = CsvFileReader.splitLine("1,\"Van Cortlandt Park-242 St, Bronx\",D82233");

        assertEquals(List.of("1", "Van Cortlandt Park-242 St, Bronx", "D82233"), values);
    }

    @Test
    void turnsTwoQuotesInsideQuotesIntoOne() {
        List<String> values = CsvFileReader.splitLine("\"the \"\"Q\"\" train\",x");

        assertEquals(List.of("the \"Q\" train", "x"), values);
    }

    @Test
    void rejectsAQuoteThatIsNeverClosed() {
        assertThrows(IllegalArgumentException.class, () -> CsvFileReader.splitLine("1,\"unfinished"));
    }

    @Test
    void closesReaderWhenHeaderIsEmpty() {
        AtomicBoolean closed = new AtomicBoolean(false);
        BufferedReader trackingReader = new BufferedReader(new StringReader("")) {
            @Override
            public void close() throws IOException {
                closed.set(true);
                super.close();
            }
        };

        assertThrows(MalformedScheduleException.class, () -> new CsvFileReader("empty.csv", trackingReader));
        assertTrue(closed.get());
    }

    @Test
    void closesReaderWhenHeaderIsMalformed() {
        AtomicBoolean closed = new AtomicBoolean(false);
        BufferedReader trackingReader = new BufferedReader(new StringReader("\"unclosed")) {
            @Override
            public void close() throws IOException {
                closed.set(true);
                super.close();
            }
        };

        assertThrows(MalformedScheduleException.class, () -> new CsvFileReader("bad.csv", trackingReader));
        assertTrue(closed.get());
    }
}
