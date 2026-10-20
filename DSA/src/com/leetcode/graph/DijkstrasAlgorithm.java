package com.leetcode.graph;
import java.io.FilenameFilter;
import java.util.*;


class DijkstrasAlgorithm {
    public int[] dijkstra(int V, int[][] edges, int src) {
        // code here
        Map<Integer, List<List<Integer>>> adjMap = new HashMap<>();


        for (int i = 0; i < edges.length; i++) {

            List<List<Integer>> adjList = adjMap.getOrDefault(edges[i][0], new ArrayList<>());

            adjList.add(List.of(edges[i][1], edges[i][2]));

            adjMap.put(edges[i][0], adjList);

            List<List<Integer>> revAdjList = adjMap.getOrDefault(edges[i][1], new ArrayList<>());

            revAdjList.add(List.of(edges[i][0], edges[i][2]));

            adjMap.put(edges[i][1], revAdjList);

        }



        Pair initial = new Pair(src, 0);
        Comparator<Pair> pairComparator = Comparator.comparingInt(a -> a.weight);
        Comparator<Pair> nodeComparator = Comparator.comparingInt(a -> a.node);

        PriorityQueue<Pair> queue = new PriorityQueue<>(pairComparator.thenComparing(nodeComparator));

        queue.offer(initial);

        int[] distanceArr = new int[V];


        Arrays.fill(distanceArr, Integer.MAX_VALUE);

        distanceArr[src] = 0;

        while (!queue.isEmpty()) {

            Pair p = queue.remove();

            for (List<Integer> adjNodePair: adjMap.getOrDefault(p.node, new ArrayList<>())) {
                int weight = adjNodePair.get(1) + p.weight;
                int adjNode = adjNodePair.get(0);

                if (distanceArr[adjNode] > weight) {
                    distanceArr[adjNode] = weight;

                    queue.offer(new Pair(adjNode, p.weight + adjNodePair.get(1)));

                } else {
                    continue;
                }

            }

        }


        return distanceArr;

    }

    static class Pair {

        int node;

        int weight;

        public Pair(int node, int weight) {
            this.node = node;
            this.weight = weight;
        }
    }
}