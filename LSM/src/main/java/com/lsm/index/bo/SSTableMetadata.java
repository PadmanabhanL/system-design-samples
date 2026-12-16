package main.java.com.lsm.index.bo;

public class SSTableMetadata {


    private String minKey;

    private String maxKey;

    private String filePath;

    private String filePrefix;

    private String fileName;

    private int level;

    private int numberOfRecords;

    public SSTableMetadata(String minKey, String maxKey, String fileName, String filePath, String filePrefix, int level, int numberOfRecords) {
        this.minKey = minKey;
        this.maxKey = maxKey;
        this.fileName = fileName;
        this.filePath = filePath;
        this.filePrefix = filePrefix;
        this.level = level;
        this.numberOfRecords = numberOfRecords;
    }

    public String getMinKey() {
        return minKey;
    }

    public void setMinKey(String minKey) {
        this.minKey = minKey;
    }

    public String getMaxKey() {
        return maxKey;
    }

    public void setMaxKey(String maxKey) {
        this.maxKey = maxKey;
    }

    public String getFilePath() {
        return filePath;
    }

    public void setFilePath(String filePath) {
        this.filePath = filePath;
    }

    public String getFilePrefix() {
        return filePrefix;
    }

    public void setFilePrefix(String filePrefix) {
        this.filePrefix = filePrefix;
    }

    public int getLevel() {
        return level;
    }

    public void setLevel(int level) {
        this.level = level;
    }

    public int getNumberOfRecords() {
        return numberOfRecords;
    }

    public void setNumberOfRecords(int numberOfRecords) {
        this.numberOfRecords = numberOfRecords;
    }

    public String getFileName() {
        return fileName;
    }

    public void setFileName(String fileName) {
        this.fileName = fileName;
    }
}
