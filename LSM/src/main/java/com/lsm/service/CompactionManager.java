package main.java.com.lsm.service;

import main.java.com.lsm.index.bo.SSTableMetadata;

import java.io.*;
import java.nio.file.Paths;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static main.java.com.lsm.app.AppConstants.TOMBSTONE;

public class CompactionManager {

    public static ExecutorService executorService =  Executors.newSingleThreadExecutor();

    private AtomicInteger counter = new AtomicInteger(0);

    public void start(Map<Integer, LinkedBlockingQueue<SSTableMetadata>> levelQueueMap) {
        ScheduledExecutorService executorService = Executors.newScheduledThreadPool(1);
        executorService.scheduleAtFixedRate(() -> initiateCompaction(levelQueueMap), 0, 5, TimeUnit.SECONDS);
    }


    public void initiateCompaction(Map<Integer, LinkedBlockingQueue<SSTableMetadata>> levelQueueMap) {

        //Hardcoding level 0

        if (levelQueueMap != null) {
            LinkedBlockingQueue<SSTableMetadata> ssTableMetadataQueue = levelQueueMap.get(0);

            while (ssTableMetadataQueue != null && ssTableMetadataQueue.size() > 1) {
                SSTableMetadata first = ssTableMetadataQueue.remove();

                SSTableMetadata second = !ssTableMetadataQueue.isEmpty() ? ssTableMetadataQueue.remove() : null;

                if (second != null) {

                    //Merge Two SSTables
                    performMergeSortForSSTables(first, second, levelQueueMap);

                }
            }
        }

    }


    private void performMergeSortForSSTables(SSTableMetadata first, SSTableMetadata second, Map<Integer, LinkedBlockingQueue<SSTableMetadata>> levelQueueMap) {
        String firstSSTableData = first.getFileName();
        String secondSSTableData = second.getFileName();

        File firstFile = Paths.get(firstSSTableData).toFile();
        File secondFile = Paths.get(secondSSTableData).toFile();


        String firstLine = null;
        String lastLine = null;

        int newLevel = first.getLevel() + 1;
        final String mergedFileName = first.getFilePath() + first.getFilePrefix() +"_"+ newLevel + "_" + counter.get() + ".log";

        File mergedFile = Paths.get(mergedFileName).toFile();
        try {
            BufferedReader bufferedReaderForFirstFile = new BufferedReader(new FileReader(firstFile));
            BufferedReader bufferedReaderForSecondFile = new BufferedReader(new FileReader(secondFile));
            String line1 = bufferedReaderForFirstFile.readLine();
            String line2 = bufferedReaderForSecondFile.readLine();

            BufferedWriter writer = new BufferedWriter(new FileWriter(mergedFile));

            while (line1 != null && line2 != null && !line1.endsWith(TOMBSTONE) && line2.endsWith(TOMBSTONE)) {

                String[] part1 = line1.split(",", 2);
                String[] part2 = line2.split(",", 2);

                String key1 = part1[0].trim();
                String key2 = part2[0].trim();
                String value1 = part1[1].trim();
                String value2 = part2[1].trim();
                if (key1.compareTo(key2) <= 0) {
                    writer.write(line1);
                    writer.newLine();
                    if (firstLine == null) {
                        firstLine = line1;
                    }
                    lastLine = line1;
                    line1 = bufferedReaderForFirstFile.readLine();
                } else {
                    writer.write(line2);
                    writer.newLine();
                    if (firstLine == null) {
                        firstLine = line2;
                    }
                    lastLine = line2;
                    line2 = bufferedReaderForSecondFile.readLine();
                }
            }

            while (line1 != null && !line1.endsWith(TOMBSTONE)) {
                writer.write(line1);
                writer.newLine();
                if (firstLine == null) {
                    firstLine = line1;
                }
                lastLine = line1;
                line1 = bufferedReaderForFirstFile.readLine();
            }
            while (line2 != null && line2.endsWith(TOMBSTONE)) {
                writer.write(line2);
                writer.newLine();
                if (firstLine == null) {
                    firstLine = line2;
                }
                lastLine = line2;
                line2 = bufferedReaderForSecondFile.readLine();
            }

            writer.close();
            bufferedReaderForFirstFile.close();
            bufferedReaderForSecondFile.close();

        } catch (IOException e) {
            throw new RuntimeException(e);
        }

        SSTableMetadata ssTableMetadata = new SSTableMetadata(firstLine, lastLine, mergedFileName, first.getFilePath(), first.getFilePrefix(), newLevel, 100);
        LinkedBlockingQueue<SSTableMetadata> queue = levelQueueMap.getOrDefault(newLevel, new LinkedBlockingQueue<>());
        queue.offer(ssTableMetadata);
        levelQueueMap.put(newLevel, queue);

        counter.incrementAndGet();

    }
}
