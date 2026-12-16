package main.java.com.lsm.service;

import main.java.com.lsm.app.StartupListener;
import main.java.com.lsm.bo.MemTable;
import main.java.com.lsm.index.bo.SSTableMetadata;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.Checksum;

import static main.java.com.lsm.app.AppConstants.TOMBSTONE;

public class InMemStorageService {


    private MemTable memTable;

    private final AtomicLong totalBytesSize;

    private final Properties properties;

    private final WALManager walManager;

    private final SSTableManager ssTableManager;

    public InMemStorageService(SSTableManager ssTableManager) {
        this.totalBytesSize = new AtomicLong(0L);
        this.properties = StartupListener.getProperties();
        this.walManager = new WALManager();
        this.ssTableManager = ssTableManager;
        this.memTable = new MemTable();
    }

    public void put(String key, String value) {

        long checksumValue = computeChecksum(key, value, totalBytesSize.get());

        long timestamp = System.currentTimeMillis();

        String checksumStr = String.valueOf(checksumValue);
        String timestampStr = String.valueOf(timestamp);

        long checksumStrLength = checksumStr.getBytes().length;
        long timestampStrLength = timestampStr.getBytes().length;

        long checkSumValueOffset = totalBytesSize.get();
        long timestampBytesOffset = checkSumValueOffset + checksumStrLength + ",".getBytes().length;
        long keyByteOffset = timestampBytesOffset + timestampStrLength + ",".getBytes().length;
        long keyByteLength = key.getBytes(StandardCharsets.UTF_8).length;
        long valueByteLength = value.getBytes(StandardCharsets.UTF_8).length;
        long valueByteOffset = keyByteOffset + keyByteLength + ",".getBytes().length;
        long totalBytesToBeWritten = checksumStrLength + ",".getBytes().length +
                timestampStrLength + ",".getBytes().length +
                keyByteLength + ",".getBytes().length +
                valueByteLength + "\n".getBytes().length;

        int maxFileSize = Integer.parseInt((String) properties.get("max-file-size-in-mb"));
        if ((totalBytesSize.get()) / (1024 * 1024) >= maxFileSize) {
            ssTableManager.addToQueue(memTable);
            //Flush To Disk
            //ssTableService.flushToDisk(memTable);
            this.memTable = new MemTable();
            totalBytesSize.set(0L);
        }
        totalBytesSize.addAndGet(totalBytesToBeWritten);

        walManager.writeToWAL(key, value, checksumValue, timestamp);

        this.memTable.put(key, value);
    }


    public boolean find(String key) {

        // 1. Check active MemTable first
        String value = this.memTable.getEntries().get(key);

        if (value != null) {
            return !TOMBSTONE.equals(value);
        }

        // 2. Get SSTable metadata
        Map<Integer, LinkedBlockingQueue<SSTableMetadata>> levelQueueMap =
                ssTableManager.getLevelQueueMap();

        if (levelQueueMap == null || levelQueueMap.isEmpty()) {
            return false;
        }

        // 3. Iterate through all levels
        List<Integer> levels = new ArrayList<>(levelQueueMap.keySet());
        Collections.sort(levels);

        for (Integer level : levels) {

            LinkedBlockingQueue<SSTableMetadata> metadataQueue =
                    levelQueueMap.get(level);

            if (metadataQueue == null || metadataQueue.isEmpty()) {
                continue;
            }

            if (level == 0) {

                List<SSTableMetadata> tables = new ArrayList<>(metadataQueue);

                // Newest SSTable first
                Collections.reverse(tables);

                for (SSTableMetadata metadata : tables) {

                    if (!isKeyWithinRange(key, metadata)) {
                        continue;
                    }

                    String keyValue;

                    try {
                        keyValue = searchSSTable(
                                Paths.get(metadata.getFileName()).toFile(), key);
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }

                    if (keyValue != null) {
                        return !TOMBSTONE.equals(keyValue);
                    }
                }
            } else {

                // L1 and above: binary search metadata ranges
                List<SSTableMetadata> sortedTables =
                        new ArrayList<>(metadataQueue);

                sortedTables.sort(
                        Comparator.comparing(SSTableMetadata::getMinKey)
                );

                SSTableMetadata candidate =
                        findCandidateSSTable(sortedTables, key);

                if (candidate != null) {

                    try {
                        String keyValue = searchSSTable(
                                Paths.get(candidate.getFileName()).toFile(),
                                key
                        );

                        if (keyValue != null) {
                            return !TOMBSTONE.equals(keyValue);
                        }

                    } catch (IOException e) {
                        throw new RuntimeException(
                                "Failed searching SSTable: " +
                                        candidate.getFileName(), e
                        );
                    }
                }
            }
        }

        return false;
    }


    public String searchSSTable(File file, String searchKey)
            throws IOException {

        System.out.println("Searching file: " + file.getAbsolutePath());

        try (BufferedReader reader = Files.newBufferedReader(
                file.toPath(), StandardCharsets.UTF_8)) {

            String line;

            while ((line = reader.readLine()) != null) {

                String[] parts = line.split(",", 2);

                if (parts.length < 2) {
                    continue;
                }

                String key = parts[0];
                String value = parts[1];

                int comparison = key.compareTo(searchKey);

                if (comparison == 0) {
                    return value;
                }

                // SSTable is sorted lexicographically.
                // No need to scan further.
                if (comparison > 0) {
                    return null;
                }
            }
        }

        return null;
    }

    private SSTableMetadata findCandidateSSTable(
            List<SSTableMetadata> tables, String key) {

        int low = 0;
        int high = tables.size() - 1;

        while (low <= high) {

            int mid = low + (high - low) / 2;

            SSTableMetadata metadata = tables.get(mid);

            if (key.compareTo(metadata.getMinKey()) < 0) {
                high = mid - 1;
            }
            else if (key.compareTo(metadata.getMaxKey()) > 0) {
                low = mid + 1;
            }
            else {
                return metadata;
            }
        }

        return null;
    }



    public String get(String key) {
        if (find(key)) {
            return this.memTable.getEntries().get(key);
        }
        //Logic to search from persisted tables

        return null;
    }

    public void delete(String key) {
        put(key, TOMBSTONE);
    }

    protected long computeChecksum(String key, String value, long currentByteOffset) {
        Checksum checksum = CrcFactory.create(CrcType.CRC32C);
        long timestamp = System.currentTimeMillis();

        ByteBuffer buf = ByteBuffer.allocate(Long.BYTES)
                .order(ByteOrder.BIG_ENDIAN);
        buf.putLong(timestamp);

        checksum.update(buf.array());
        checksum.update(",".getBytes());
        checksum.update(key.getBytes());
        checksum.update(",".getBytes());
        checksum.update(value.getBytes());
        return checksum.getValue();
    }

    public void flushRemainingMemTable() {
        if (memTable != null && !memTable.getEntries().isEmpty()) {
            ssTableManager.addToQueue(memTable);
            memTable = new MemTable();
            totalBytesSize.set(0L);
        }
    }

    private boolean isKeyWithinRange(
            String key,
            SSTableMetadata metadata) {

        return key.compareTo(metadata.getMinKey()) >= 0
                && key.compareTo(metadata.getMaxKey()) <= 0;
    }
}
