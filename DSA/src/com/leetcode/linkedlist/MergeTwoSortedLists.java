package com.leetcode.linkedlist;

public class MergeTwoSortedLists {

    public static void main(String[] args) {

        ListNode five = new ListNode(5, null);
        ListNode three = new ListNode(3, five);
        ListNode one = new ListNode(1, three);

        ListNode four = new ListNode(4, null);
        ListNode two = new ListNode(2, four);

        MergeTwoSortedLists object = new MergeTwoSortedLists();
        ListNode head = object.mergeTwoSortedLists(one, two);

        object.printList(head);

    }

    public ListNode mergeTwoSortedLists(ListNode list1, ListNode list2) {

        if (list1 == null) {
            return list2;
        }

        if (list2 == null) {
            return list1;
        }


        ListNode head = null;
        ListNode prev = null;

        while (list1 != null && list2 != null) {

            if (list1.val < list2.val) {

                if (head == null) {
                    head = list1;
                    prev = head;
                } else {
                    prev.next = list1;
                    prev = prev.next;
                }

                list1 = list1.next;

            } else if (list1.val > list2.val) {
                if (head == null) {
                    head = list2;
                    prev = head;
                } else {
                    prev.next = list2;
                    prev = prev.next;
                }
                list2 = list2.next;
            } else {
                if (head == null) {
                    head = list2;
                    prev = head;
                } else {
                    prev.next = list2;
                    prev = prev.next;
                }
                list2 = list2.next;
            }
        }

        while (list1 != null) {
            prev.next = list1;
            prev = prev.next;
            list1 = list1.next;
        }

        while (list2 != null) {
            prev.next = list2;
            prev = prev.next;
            list2 = list2.next;
        }

        return head;
    }

    public void printList(ListNode node) {
        while (node != null) {
            System.out.print(node.val + " -> ");
            node = node.next;
        }
    }
}
