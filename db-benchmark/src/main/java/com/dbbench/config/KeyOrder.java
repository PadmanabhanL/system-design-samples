package com.dbbench.config;

/**
 * Order in which primary keys arrive. This decides where a B-tree insert lands:
 * SEQUENTIAL always appends to the rightmost leaf (its best case); RANDOM touches a random leaf page,
 * which costs a random page read once the index no longer fits in memory. An LSM tree is largely indifferent.
 */
public enum KeyOrder {
    SEQUENTIAL,
    RANDOM
}
