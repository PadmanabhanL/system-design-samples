/*
package com.leetcode.cache;

import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

public class LFUCache {

    private final int capacity;

   // private final Node head;

   // private final Node tail;

    private final Map<Integer, Node> cache;

    private final Map<Integer, LRUCacheForLFU> frequencyNodeMap;

    private final Map<Integer, Integer> keyFrequencyMap;

    private int currentMinFrequency;

    public LFUCache(int capacity) {
        this.capacity = capacity;
       // this.head = new Node(-1, -1, null, null);
       // this.tail = new Node(-1, -1, null, null);
        //this.head.next = this.tail;
        //this.tail.prev = this.head;
        this.cache = new HashMap<>();
        this.frequencyNodeMap = new TreeMap<>();
        this.keyFrequencyMap = new HashMap<>();
        this.currentMinFrequency = 0;
    }

    public int get(int key) {
        if (!this.cache.containsKey(key)) {
            return -1;
        }

        int currentFrequency = this.keyFrequencyMap.getOrDefault(key, 0);
        int updatedFrequency = currentFrequency + 1;
        this.keyFrequencyMap.put(key, updatedFrequency);
        if (this.frequencyNodeMap.containsKey(updatedFrequency)) {
            //TODO remove node from current frequenceNodeMap
            LRUCacheForLFU lruCacheForLFU = this.frequencyNodeMap.get(updatedFrequency);
            LRUCacheForLFU lruCacheForOldFreq = this.frequencyNodeMap.get(currentFrequency);
            lruCacheForLFU.put(key, this.cache.g);
            moveNodeToHead(node);
            return node.value;
        }
        printList();
        return this.cache.get(key).value;
    }

    public void put(int key, int value) {

        if (this.cache.containsKey(key)) {
            // Update and move to head
            Node node = this.cache.get(key);
            node.value = value;
            moveNodeToHead(node);
            this.cache.put(key, node);
            printList();
        } else {

            if (this.cache.size() == this.capacity) {

                Node node = this.frequencyNodeMap.get(currentMinFrequency);

                //TODO Evict from first element of treeMap
                //Evict node from Tail
                Node nodeToBeEvicted = this.tail.prev;
                nodeToBeEvicted.prev.next = this.tail;
                this.tail.prev = nodeToBeEvicted.prev;
                this.cache.remove(nodeToBeEvicted.key);
                nodeToBeEvicted = null;
            }

            Node node = this.frequencyNodeMap.get(1);
            Node newNode = new Node(key, value, null, null);
            newNode.next = node.next;
            newNode.next.prev = newNode;
            newNode.prev = node;
            node.next = newNode;
            this.cache.put(key, newNode);
            this.keyFrequencyMap.put(key, 1);
            //printList();

        }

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

    private void printList() {
        //System.out.println("Cache:"+this.cache);
        Node temp = this.head;
        while (temp != null) {
            // System.out.print(temp.value + " -> ");
            temp = temp.next;
        }
        //System.out.println();
    }

    public static void main(String[] args) {
        LFUCache lfuCache = new LFUCache(2);
        lfuCache.put(1, 1);
        lfuCache.put(2, 2);
        System.out.println(lfuCache.get(1));
        lfuCache.put(3, 3);
        System.out.println(lfuCache.get(2));
        //System.out.println(lfuCache.get(3));
        lfuCache.put(4, 4);
        System.out.println(lfuCache.get(1));
        System.out.println(lfuCache.get(3));
        System.out.println(lfuCache.get(4));
    }
}
*/
