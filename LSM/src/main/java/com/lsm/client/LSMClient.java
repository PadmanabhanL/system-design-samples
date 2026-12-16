
package main.java.com.lsm.client;

import main.java.com.lsm.app.StartupListener;
import main.java.com.lsm.index.bo.SSTableMetadata;
import main.java.com.lsm.service.InMemStorageService;
import main.java.com.lsm.service.SSTableManager;
import main.java.com.lsm.service.SSTableService;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

public class LSMClient {

    public static void main(String[] args) {

        Properties properties = StartupListener.getProperties();

        SSTableService ssTableService = new SSTableService();

        SSTableManager ssTableManager =
                new SSTableManager(ssTableService);

        InMemStorageService service =
                new InMemStorageService(ssTableManager);

        // 1. Insert records
        System.out.println("Starting ingestion...");

        for (int i = 100000; i >= 0; i--) {
            service.put("Key" + i, "Value" + i);
        }

        // 2. Delete every tenth key
        System.out.println("Starting deletions...");

        for (int i = 0; i <= 100000; i += 10) {
            service.delete("Key" + i);
        }

        // 3. Flush remaining MemTable
        service.flushRemainingMemTable();

        // 4. Start SSTable flush and compaction
        ssTableManager.start();

        // 5. Schedule benchmark after 3 minutes
        scheduleSearchBenchmark(
                service,
                ssTableManager,
                ssTableService
        );
    }

    private static void scheduleSearchBenchmark(
            InMemStorageService service,
            SSTableManager ssTableManager,
            SSTableService ssTableService) {

        ScheduledExecutorService scheduler =
                Executors.newSingleThreadScheduledExecutor();

        scheduler.schedule(() -> {

            try {

                System.out.println(
                        "\nStarting search benchmark after 3 minutes..."
                );

                // Diagnostic 1: SSTable metadata
                printSSTableDiagnostics(ssTableManager);

                // Diagnostic 2: Benchmark
                benchmarkSearch(service);

            } catch (Exception e) {
                e.printStackTrace();
            } finally {
                scheduler.shutdown();
            }

        }, 3, TimeUnit.MINUTES);
    }

    private static void printSSTableDiagnostics(
            SSTableManager ssTableManager) {

        System.out.println("\n========== SSTABLE DIAGNOSTICS ==========");

        Map<Integer, LinkedBlockingQueue<SSTableMetadata>>
                levelQueueMap = ssTableManager.getLevelQueueMap();

        if (levelQueueMap == null || levelQueueMap.isEmpty()) {
            System.out.println("No SSTable metadata found.");
            return;
        }

        levelQueueMap.forEach((level, queue) -> {

            System.out.println(
                    "\nLevel: " + level +
                            ", SSTable count: " + queue.size()
            );

            for (SSTableMetadata metadata : queue) {

                File file = new File(metadata.getFileName());

                System.out.println(
                        "Min key     : " + metadata.getMinKey()
                );

                System.out.println(
                        "Max key     : " + metadata.getMaxKey()
                );

                System.out.println(
                        "File        : " + metadata.getFileName()
                );

                System.out.println(
                        "File exists : " + file.exists()
                );

                System.out.println(
                        "File size   : " + file.length() + " bytes"
                );

                System.out.println("-----------------------------------------");
            }
        });

        System.out.println("=========================================");
    }

    public static void benchmarkSearch(InMemStorageService service) {

        List<String> searchKeys = List.of(
                "Key1",
                "Key100",
                "Key1000",
                "Key10000",
                "Key50000",
                "Key75000",
                "Key99999",
                "Key100000",
                "Key200000",
                "Key300000"
        );

        long totalStartTime = System.nanoTime();

        int foundCount = 0;
        int notFoundCount = 0;

        System.out.println("\n========== SEARCH BENCHMARK ==========");

        for (String key : searchKeys) {

            long startTime = System.nanoTime();

            boolean found = service.find(key);

            long endTime = System.nanoTime();

            double elapsedMicros =
                    (endTime - startTime) / 1000.0;

            if (found) {
                foundCount++;
            } else {
                notFoundCount++;
            }

            System.out.printf(
                    "Key: %-12s | Found: %-5s | Time: %.3f µs%n",
                    key,
                    found,
                    elapsedMicros
            );
        }

        long totalEndTime = System.nanoTime();

        double totalTimeMs =
                (totalEndTime - totalStartTime) / 1_000_000.0;

        System.out.println("-----------------------------------------");
        System.out.println("Total searches : " + searchKeys.size());
        System.out.println("Found          : " + foundCount);
        System.out.println("Not found      : " + notFoundCount);

        System.out.printf(
                "Total time     : %.3f ms%n",
                totalTimeMs
        );

        System.out.println("=========================================");
    }

   /* private static void testDirectSSTableSearch(
            SSTableService ssTableService,
            SSTableManager ssTableManager) throws Exception {

        Map<Integer, LinkedBlockingQueue<SSTableMetadata>> levelQueueMap =
                ssTableManager.getLevelQueueMap();

        System.out.println("\n========== DIRECT SSTABLE SEARCH ==========");

        for (SSTableMetadata metadata : levelQueueMap.get(0)) {

            File file = new File(metadata.getFileName());

            System.out.println("\nFile: " + file.getName());

            for (String key : List.of("Key1", "Key100", "Key99999")) {

                String value = ssTableService.searchSSTable(file, key);

                System.out.println(
                        "Key: " + key + " | Value: " + value
                );
            }
        }
    }*/
}
