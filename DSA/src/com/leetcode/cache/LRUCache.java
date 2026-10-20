package com.leetcode.cache;

import java.util.*;

class LRUCache {

    private final int capacity;

    private final Node head;

    private final Node tail;

    private final Map<Integer, Node> cache;

    public LRUCache(int capacity) {
        this.capacity = capacity;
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
        printList();
        return node.value;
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
                //Evict node from Tail
                Node nodeToBeEvicted = this.tail.prev;
                nodeToBeEvicted.prev.next = this.tail;
                this.tail.prev = nodeToBeEvicted.prev;
                this.cache.remove(nodeToBeEvicted.key);
                nodeToBeEvicted = null;
            }
            Node node = new Node(key, value, null, null);
            Node nextNode = this.head.next;
            nextNode.prev = node;
            node.next = nextNode;
            this.head.next = node;
            node.prev = this.head;

            this.cache.put(key, node);
            printList();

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
        LRUCache lruCache = new LRUCache(2);
        lruCache.put(1, 1);
        lruCache.put(2, 2);
        System.out.println(lruCache.get(1));
        lruCache.put(3, 3);
        System.out.println(lruCache.get(2));
        //System.out.println(lruCache.get(3));
        lruCache.put(4, 4);
        System.out.println(lruCache.get(1));
        System.out.println(lruCache.get(3));
        System.out.println(lruCache.get(4));
    }

}