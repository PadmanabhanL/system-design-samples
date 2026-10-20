package com.leetcode.trie;

import java.util.List;

//Considers ONLY lower-case english letters
public class Trie {

    char value;

    Trie[] next;

    boolean isEnd;

    public Trie() {
        this.next = new Trie[26];
    }

    public Trie(char value) {
        this.value = value;
        this.next = new Trie[26];
    }

    private final Trie[] header = new Trie[26];


    public void addWord(String word) {

        char[] charArray = word.toCharArray();

        Trie node = null;

        if (header[charArray[0] - 'a'] == null) {
            header[charArray[0] - 'a'] = new Trie(charArray[0]);
        }

        node = header[charArray[0] - 'a'];

        for (int i = 1; i < word.length(); i++) {

            char ch = charArray[i];
            //abc
            if (node.next[ch - 'a'] == null) {
                Trie trie = new Trie(ch);
                node.next[ch - 'a'] = trie;

                if (i == word.length() - 1) {
                    trie.isEnd = true;
                }
                node = node.next[ch - 'a'];
            }
        }

    }

    public boolean searchWord(String word) {

        char[] ch = word.toCharArray();

        if (header[ch[0] - 'a'] == null) {
            return false;
        }

        Trie node = header[ch[0] - 'a'];

        int charIndex = 0;

        while (node != null && node.value == ch[charIndex]) {

            if (charIndex == ch.length - 1) {
                return node.isEnd;
            }

            ++charIndex;
            node = node.next[ch[charIndex] - 'a'];

        }
        return false;
    }

    public static void main(String[] args) {

        List<String> words = List.of("abc", "apple");

        Trie app = new Trie();

        for (String word: words) {
            app.addWord(word);
        }

        System.out.println("Search:" + app.searchWord("apple"));
        System.out.println("Search:" + app.searchWord("app"));
        System.out.println("Search:" + app.searchWord("amazon"));

    }

    @Override
    public String toString() {
        return "{" + this.value + " | " + this.next + " }";
    }
}
