package com.leetcode.linkedlist;

public class ReversingLinkedList {
    public static void main(String[] args) {

        ListNode nodeFive = new ListNode(5, null);
        ListNode nodeFour = new ListNode(4, nodeFive);
        ListNode nodeThree = new ListNode(3, nodeFour);
        ListNode nodeTwo = new ListNode(2, nodeThree);
        ListNode nodeOne = new ListNode(1, nodeTwo);

        revList(nodeOne);
    }

    private static class ListNode {
        int val;
        ListNode next;

        public ListNode(int val) {
            this.val = val;
        }

        public ListNode(int val, ListNode next) {
            this.val = val;
            this.next = next;
        }
    }

    public static ListNode revList(ListNode node) {

        if (node == null || node.next == null) {
            return node;
        }

        System.out.println(node.val);

        return revList(node.next);
    }

}
