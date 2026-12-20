package com.dbbench.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class DockerProbeTest {

    @Test
    void parsesBinaryAndDecimalDockerSizes() {
        assertEquals(512L * 1024 * 1024, DockerProbe.parseSize("512MiB").getAsLong());
        assertEquals((long) (1.5 * 1024 * 1024 * 1024), DockerProbe.parseSize("1.5GiB").getAsLong());
        assertEquals(2_000_000L, DockerProbe.parseSize("2MB").getAsLong());
        assertEquals(100L, DockerProbe.parseSize("100B").getAsLong());
        assertTrue(DockerProbe.parseSize("--").isEmpty());
    }

    @Test
    void blockIoWriteSideIsTheNumberAfterTheSlash() {
        assertEquals(137_000_000L, DockerProbe.parseBlockWrite("1.85MB / 137MB").getAsLong());
        assertEquals(28_700L, DockerProbe.parseBlockWrite("1.04MB / 28.7kB").getAsLong());
        assertTrue(DockerProbe.parseBlockWrite("0B / 0B").isPresent());
        assertTrue(DockerProbe.parseBlockWrite("garbage").isEmpty());
    }
}
