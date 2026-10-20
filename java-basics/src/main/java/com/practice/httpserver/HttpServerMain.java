package com.practice.httpserver;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class HttpServerMain {

    private static ExecutorService executor = Executors.newFixedThreadPool(5);


    public static void main(String[] args) {

        try {
            HttpServer server = HttpServer.create(new  InetSocketAddress(8088), 0);
            server.createContext("/hotels", new HttpHotelHandler());
            server.setExecutor(executor);
            server.start();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

        try {
            HttpServer server = HttpServer.create(new  InetSocketAddress(8086), 0);
            server.createContext("/providerOne", new HotelPriceProviderOneHandler());
            server.setExecutor(executor);
            server.start();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

        try {
            HttpServer server = HttpServer.create(new  InetSocketAddress(8087), 0);
            server.createContext("/providerTwo", new HotelPriceProviderTwoHandler());
            server.setExecutor(executor);
            server.start();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }
}
