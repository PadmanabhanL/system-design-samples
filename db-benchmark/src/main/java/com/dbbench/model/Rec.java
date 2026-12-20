package com.dbbench.model;

/**
 * The single record shape every database stores.
 * Range queries later are "records of user X between t1 and t2", which every store except Memcached can model.
 */
public record Rec(String id, int userId, long ts, String category, long amount, String payload) {}
