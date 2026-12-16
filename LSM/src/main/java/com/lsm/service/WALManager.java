package main.java.com.lsm.service;

import main.java.com.lsm.app.StartupListener;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

public class WALManager {

    private final AtomicInteger walCounter;

    private final String walFilePrefix;

    private final String walFilePath;

    private final long walFileSizeThreshold;

    private File currentWALFile;

    public WALManager() {
        this.walCounter = new AtomicInteger(1);
        this.walFilePrefix = StartupListener.getProperties().getProperty("wal-file-prefix");
        this.walFilePath = StartupListener.getProperties().getProperty("wal-path");
        this.currentWALFile = new File(walFilePath + " " + walFilePrefix + walCounter.get() + "_.log");
        this.walFileSizeThreshold = Long.parseLong(StartupListener.getProperties().getProperty("wal-file-size-threshold-mb"));
    }

    public void writeToWAL(String key, String value, long checkSumValue, long timestamp) {
        try (FileOutputStream fos = new FileOutputStream(this.currentWALFile, true)) {
            String line = checkSumValue + "," + timestamp + "," + key + "," + value + "\n";
            fos.write(line.getBytes(StandardCharsets.UTF_8));
            long size = Files.size(Path.of(this.currentWALFile.toURI()));
            if (size >= this.walFileSizeThreshold * 1024 * 1024) {
                this.walCounter.incrementAndGet();
                this.currentWALFile = new File(walFilePath + " " + walFilePrefix + walCounter.get() + "_.log");
            }
        } catch (Exception ex) {
            ex.printStackTrace();
        }
    }
}
