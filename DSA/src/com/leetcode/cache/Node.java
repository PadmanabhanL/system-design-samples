package com.leetcode.cache;

public class Node {

    int key;

    int value;

    Node next;

    Node prev;

    public Node(int key, int value, Node prev, Node next) {
        this.key = key;
        this.value = value;
        this.prev = prev;
        this.next = next;
    }
}
