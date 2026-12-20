package com.dbbench.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.dbbench.config.KeyOrder;
import java.util.HashSet;
import org.junit.jupiter.api.Test;

class DataGeneratorTest {

    @Test
    void sameSeedAndIndexProduceSameRecord() {
        var a = new DataGenerator(42, 100, 64);
        var b = new DataGenerator(42, 100, 64);
        assertEquals(a.record(12345), b.record(12345));
    }

    @Test
    void recordsRespectConfiguredShape() {
        var gen = new DataGenerator(7, 50, 200);
        for (long i = 0; i < 1000; i++) {
            var r = gen.record(i);
            assertEquals(200, r.payload().length());
            assertTrue(r.userId() >= 0 && r.userId() < 50);
        }
        assertNotEquals(gen.record(1).payload(), gen.record(2).payload());
    }

    @Test
    void idsSortInNumericOrder() {
        assertEquals("rec-0000000042", DataGenerator.id(42));
        assertTrue(DataGenerator.id(9).compareTo(DataGenerator.id(10)) < 0);
    }

    @Test
    void sequentialKeyOrderKeepsLegacyKeys() {
        var gen = new DataGenerator(42, 100, 64, KeyOrder.SEQUENTIAL);
        assertEquals(DataGenerator.id(7), gen.keyOf(7));
        assertEquals(DataGenerator.id(7), gen.record(7).id());
    }

    @Test
    void randomKeysAreUniqueInRangeAndNotMonotonic() {
        var gen = new DataGenerator(42, 100, 64, KeyOrder.RANDOM);
        var seen = new HashSet<String>();
        int ascents = 0;
        String prev = null;
        for (long i = 0; i < 200_000; i++) {
            String k = gen.keyOf(i);
            assertEquals(14, k.length());
            assertTrue(seen.add(k), "duplicate key at " + i);
            if (prev != null && k.compareTo(prev) > 0) {
                ascents++;
            }
            prev = k;
        }
        // for a random sequence about half the steps go up; a sequential one would be 100%
        assertTrue(ascents > 90_000 && ascents < 110_000, "ascents=" + ascents);
    }

    @Test
    void randomKeysAreStableAndSeedDependent() {
        var a = new DataGenerator(42, 100, 64, KeyOrder.RANDOM);
        var b = new DataGenerator(42, 100, 64, KeyOrder.RANDOM);
        var c = new DataGenerator(43, 100, 64, KeyOrder.RANDOM);
        assertEquals(a.keyOf(123), b.keyOf(123));
        assertNotEquals(a.keyOf(123), c.keyOf(123));
    }

    @Test
    void randomKeysCoverTheWholeIdSpaceNotJustTheStart() {
        var gen = new DataGenerator(42, 100, 64, KeyOrder.RANDOM);
        long max = 0;
        for (long i = 0; i < 10_000; i++) {
            max = Math.max(max, Long.parseLong(gen.keyOf(i).substring(4)));
        }
        assertTrue(max > DataGenerator.ID_SPACE / 2, "keys should span the id space, max=" + max);
    }

    @Test
    void recordIndexIsRecoverableRegardlessOfKeyOrder() {
        var gen = new DataGenerator(42, 100, 64, KeyOrder.RANDOM);
        assertEquals(98765, gen.indexOf(gen.record(98765)));
    }

    @Test
    void randomOrderRejectsIndexesBeyondTheIdSpace() {
        var gen = new DataGenerator(42, 100, 64, KeyOrder.RANDOM);
        assertThrows(IllegalArgumentException.class, () -> gen.keyOf(DataGenerator.ID_SPACE));
    }
}
