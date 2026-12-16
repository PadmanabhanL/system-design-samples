package main.java.com.lsm.index.bo;

public class KeyValueMetadata {

    private long checksumOffset;

    private long checksumSize;

    private long timestampOffset;

    private long timestampSize;

    private long keyByteOffset;

    private long keyByteLength;

    private long valueByteOffset;

    private long valueByteLength;

    private String key;

    private String value;

    private long checksumValue;

    private long timestamp;


    public KeyValueMetadata(long checksumOffset, long checksumSize, long timestampOffset, long timestampSize, long keyByteOffset, long keyByteLength, long valueByteOffset, long valueByteLength, String key, String value, long checksumValue, long timestamp) {
        this.checksumOffset = checksumOffset;
        this.checksumSize = checksumSize;
        this.timestampOffset = timestampOffset;
        this.timestampSize = timestampSize;
        this.keyByteOffset = keyByteOffset;
        this.keyByteLength = keyByteLength;
        this.valueByteOffset = valueByteOffset;
        this.valueByteLength = valueByteLength;
        this.key = key;
        this.value = value;
        this.checksumValue = checksumValue;
        this.timestamp = timestamp;
    }

    public long getChecksumOffset() {
        return checksumOffset;
    }

    public void setChecksumOffset(long checksumOffset) {
        this.checksumOffset = checksumOffset;
    }

    public long getChecksumSize() {
        return checksumSize;
    }

    public void setChecksumSize(long checksumSize) {
        this.checksumSize = checksumSize;
    }

    public long getTimestampOffset() {
        return timestampOffset;
    }

    public void setTimestampOffset(long timestampOffset) {
        this.timestampOffset = timestampOffset;
    }

    public long getTimestampSize() {
        return timestampSize;
    }

    public void setTimestampSize(long timestampSize) {
        this.timestampSize = timestampSize;
    }

    public long getKeyByteOffset() {
        return keyByteOffset;
    }

    public void setKeyByteOffset(long keyByteOffset) {
        this.keyByteOffset = keyByteOffset;
    }

    public long getKeyByteLength() {
        return keyByteLength;
    }

    public void setKeyByteLength(long keyByteLength) {
        this.keyByteLength = keyByteLength;
    }

    public long getValueByteOffset() {
        return valueByteOffset;
    }

    public void setValueByteOffset(long valueByteOffset) {
        this.valueByteOffset = valueByteOffset;
    }

    public long getValueByteLength() {
        return valueByteLength;
    }

    public void setValueByteLength(long valueByteLength) {
        this.valueByteLength = valueByteLength;
    }

    public String getKey() {
        return key;
    }

    public void setKey(String key) {
        this.key = key;
    }

    public String getValue() {
        return value;
    }

    public void setValue(String value) {
        this.value = value;
    }

    public long getChecksumValue() {
        return checksumValue;
    }

    public void setChecksumValue(long checksumValue) {
        this.checksumValue = checksumValue;
    }

    public long getTimestamp() {
        return timestamp;
    }

    public void setTimestamp(long timestamp) {
        this.timestamp = timestamp;
    }
}
