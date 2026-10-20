package com.leetcode.linkedlist;

import java.util.ArrayList;
import java.util.List;

public class MergeKSortedLists {

    public static void main(String[] args) {
        ListNode l1 = new ListNode(1);
        l1.next = new ListNode(4);
        l1.next.next = new ListNode(7);

        ListNode l2 = new ListNode(2);
        l2.next = new ListNode(5);
        l2.next.next = new ListNode(8);

        ListNode l3 = new ListNode(3);
        l3.next = new ListNode(6);
        l3.next.next = new ListNode(9);

        ListNode l4 = new ListNode(10);
        l4.next = new ListNode(12);
        l4.next.next = new ListNode(14);

        ListNode l5 = new ListNode(11);
        l5.next = new ListNode(13);
        l5.next.next = new ListNode(15);

        List<ListNode> listNodes = new ArrayList<>();
        listNodes.add(l1);
        listNodes.add(l2);
        listNodes.add(l3);
        listNodes.add(l4);
        listNodes.add(l5);

        MergeKSortedLists obj = new MergeKSortedLists();
        ListNode listNode = obj.mergeKSortedLists(listNodes);

        obj.printList(listNode);
    }

    private void printList(ListNode listNode) {
        while (listNode != null) {
            System.out.print(listNode.val + " -> ");
            listNode = listNode.next;
        }
    }

    private ListNode mergeKSortedLists(List<ListNode> listNodes) {

        MergeTwoSortedLists mergeTwoSortedLists = new MergeTwoSortedLists();
        return helper(0, listNodes.size() - 1, listNodes, mergeTwoSortedLists);

    }

    private ListNode helper(int start, int end, List<ListNode> listNodes, MergeTwoSortedLists mergeTwoSortedLists) {

        if (start == end) {
            return listNodes.get(start);
        }

        int mid = (start + end)/2;

        ListNode left = helper(start, mid, listNodes, mergeTwoSortedLists);
        ListNode right = helper(mid + 1, end, listNodes, mergeTwoSortedLists);

        return mergeTwoSortedLists.mergeTwoSortedLists(left, right);
    }


}
