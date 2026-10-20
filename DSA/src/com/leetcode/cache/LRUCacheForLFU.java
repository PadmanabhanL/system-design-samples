package com.leetcode.cache;

import java.util.HashMap;
import java.util.Map;

public class LRUCacheForLFU {

    private final Node head;

    private final Node tail;

    private final Map<Integer, Node> cache;

    public LRUCacheForLFU() {
        this.head = new Node(-1, -1, null, null);
        this.tail = new Node(-1, -1, null, null);
        this.head.next = this.tail;
        this.tail.prev = this.head;
        this.cache = new HashMap<>();
    }

    public int get(int key) {
        if (!this.cache.containsKey(key)) {
            return -1;
        }
        Node node = this.cache.get(key);
        moveNodeToHead(node);
        return node.value;
    }

    public void put(Node node) {
        moveNodeToHead(node);
        /*if (this.cache.containsKey(key)) {
            // Update and move to head
            Node node = this.cache.get(key);
            node.value = value;

            this.cache.put(key, node);
        } else {
            Node node = new Node(key, value, null, null);
            Node nextNode = this.head.next;
            nextNode.prev = node;
            node.next = nextNode;
            this.head.next = node;
            node.prev = this.head;

            this.cache.put(key, node);

        }*/

    }

    private void moveNodeToHead(Node node) {
        Node prev = node.prev;
        Node next = node.next;

        prev.next = next;
        next.prev = prev;

        Node currentHeadNext = this.head.next;
        currentHeadNext.prev = node;
        node.next = currentHeadNext;
        this.head.next = node;
        node.prev = this.head;

    }
}
