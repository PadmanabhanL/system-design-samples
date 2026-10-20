package com.leetcode.hashing;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

public class LogAnalyzer {

    //Simple program to analyze the top websites from log

    public static void main(String[] args) {

        try {
            byte[] bytes = Files.readAllBytes(Path.of("D:/Paddy/app.log"));

            String fileContent = new String(bytes);
            String[] lines = fileContent.split("\\n");

            Map<String, Integer> websiteCountMap = new HashMap<>();

            Arrays.stream(lines).map(line -> line.split(" ")[10])
                    .forEach(uri ->  websiteCountMap.put(uri, websiteCountMap.getOrDefault(uri, 0) + 1));

            LinkedHashMap<String, Integer> sortedMap = websiteCountMap.entrySet()
                    .stream().sorted(Map.Entry.comparingByValue((e1, e2) -> e2 - e1))
                    .collect(Collectors.toMap(Map.Entry::getKey,
                            Map.Entry::getValue,
                            (e1, e2) -> e2,
                            LinkedHashMap::new));;

            System.out.println(sortedMap);

        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }
}
