package main.java.com.lsm.service;

import main.java.com.lsm.bo.MemTable;
import main.java.com.lsm.index.bo.KeyValueMetadata;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

public class SSTableService {

    public void flushToDisk(MemTable memTable, File targetFile) {
        memTable.getEntries().forEach((key, value) -> {
            try {
                writeKeyValueToFile(key, value, targetFile);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
    }


    private void writeKeyValueToFile(String key, String value, File targetFile) throws IOException {
        try (FileOutputStream fos = new FileOutputStream(targetFile, true)) {
            String line = key + "," + value + "\n";
            fos.write(line.getBytes(StandardCharsets.UTF_8));
        }
    }
}
