package main.java.com.lsm.service;

import main.java.com.lsm.app.StartupListener;
import main.java.com.lsm.bo.MemTable;
import main.java.com.lsm.index.bo.SSTableMetadata;

import java.io.File;
import java.util.Map;
import java.util.Properties;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

public class SSTableManager {

    private final Queue<MemTable> memTableQueue;

    private final SSTableService ssTableService;

    private final Map<Integer, LinkedBlockingQueue<SSTableMetadata>> levelQueueMapToBeCompacted;


    private final Map<Integer, LinkedBlockingQueue<SSTableMetadata>> levelQueueMap;


    private volatile boolean running;

    private final String filePath;

    private final String filePrefix;

    private File targetFile;

    private final AtomicInteger counter = new AtomicInteger(0);

    private final CompactionManager compactionManager;


    public SSTableManager(SSTableService ssTableService) {
        this.memTableQueue = new LinkedBlockingQueue<>();
        this.ssTableService = ssTableService;
        this.levelQueueMapToBeCompacted = new ConcurrentHashMap<>();
        this.levelQueueMap = new ConcurrentHashMap<>();
        Properties properties = StartupListener.getProperties();
        this.filePrefix = (String) properties.get("sst-file-prefix");
        this.filePath = (String) properties.get("sst-path");
        this.compactionManager = new CompactionManager();
    }

    public void addToQueue(MemTable memTable) {
        this.memTableQueue.add(memTable);
    }

    public Queue<MemTable> getMemTableQueue() {
        return memTableQueue;
    }

    public void start() {
        if (running) {
            return;
        }

        running = true;
        compactionManager.start(levelQueueMapToBeCompacted);
        Thread flushWorker = new Thread(() -> {
            while (running && !memTableQueue.isEmpty()) {
                try {
                    String fileName = filePath + filePrefix + counter.incrementAndGet() + ".log";
                    this.targetFile = new File(fileName);
                    MemTable memTable = memTableQueue.remove();
                    ssTableService.flushToDisk(memTable, targetFile);
                    SSTableMetadata ssTableMetadata = new SSTableMetadata(memTable.getEntries().firstKey(), memTable.getEntries().lastKey(), fileName, filePath, filePrefix, 0, memTable.size());
                    LinkedBlockingQueue<SSTableMetadata> queue = levelQueueMapToBeCompacted.getOrDefault(0, new LinkedBlockingQueue<>());
                    LinkedBlockingQueue<SSTableMetadata> queueForSSTMetadata = levelQueueMap.getOrDefault(0, new LinkedBlockingQueue<>());
                    queue.offer(ssTableMetadata);
                    queueForSSTMetadata.offer(ssTableMetadata);
                    this.levelQueueMapToBeCompacted.put(0, queue);
                    this.levelQueueMap.put(0, queueForSSTMetadata);
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
        });

        flushWorker.setName("sstable-flush-worker");
        flushWorker.start();
    }

    public Map<Integer, LinkedBlockingQueue<SSTableMetadata>> getLevelQueueMap() {
        return levelQueueMap;
    }
}
