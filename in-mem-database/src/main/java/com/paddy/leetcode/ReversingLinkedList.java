package com.paddy.leetcode;


public class ReversingLinkedList {
    public static void main(String[] args) {

        ListNode nodeFive = new ListNode(5, null);
        ListNode nodeFour = new ListNode(4, nodeFive);
        ListNode nodeThree = new ListNode(3, nodeFour);
        ListNode nodeTwo = new ListNode(2, nodeThree);
        ListNode nodeOne = new ListNode(1, nodeTwo);

        //ListNode reverse = revList(nodeOne);
        
        ListNode reverse = inplaceReversal(nodeOne);

        print(reverse);
    }

    private static ListNode inplaceReversal(ListNode head) {
        ListNode prev = null;
        ListNode temp = null;

        while (head != null) {
            temp = head;
            head = head.next;
            temp.next = prev;
            prev = temp;
        }

        return temp;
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
        ListNode temp = revList(node.next);
        node.next.next = node;
        
        node.next = null;
        return temp;

    }

    public static void print(ListNode head) {
        while (head != null) {
            System.out.print(head.val + "->");
            head = head.next;
        }
    }

}
