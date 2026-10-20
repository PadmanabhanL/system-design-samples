package com.practice.httpclient;

import com.google.gson.Gson;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class AggregatorClient {


    private static final ExecutorService executorService = Executors.newFixedThreadPool(100);

    public static void main(String[] args) {

        AggregatorClient client = new AggregatorClient();
        List<Runnable> tasks = new ArrayList<>();
        AtomicInteger count = new AtomicInteger(0);
        for (int i = 0; i < 200; i++) {
            final int index = i;

            tasks.add(() -> {
                client.extractHotels();

                if (index % 2 == 0) {
                    client.extractHotelsAndGetMinPrices("h002");
                } else {
                    client.extractHotelsAndGetMinPrices("h001");
                }
            });
        }

        for (Runnable task: tasks) {
            executorService.submit(task);
            count.incrementAndGet();
        }


        executorService.shutdown();
        try {
            executorService.awaitTermination(10, TimeUnit.MINUTES);
        } catch (InterruptedException e) {
            executorService.shutdownNow();
        }

        System.out.println("Final Count:"+ count.get());


    }

    private void extractHotels() {
        HttpClient httpClient = HttpClient.newBuilder().build();

        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:8088/hotels"));
        try {
            HttpResponse<String> response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            System.out.println(response.body());
        } catch (IOException | InterruptedException e) {
            throw new RuntimeException(e);
        }
    }


    private void extractHotelsAndGetMinPrices(String hotelId) {
        HttpClient httpClient = HttpClient.newBuilder().build();

        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:8088/hotels" + "/"+hotelId));
        try {
            HttpResponse<String> response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            System.out.println(response.body());
        } catch (IOException | InterruptedException e) {
            throw new RuntimeException(e);
        }

        Map<String, Object> providerOneResponse = new HashMap<>();
        Map<String, Object> providerTwoResponse = new HashMap<>();

        final String providerOne = "http://localhost:8086/providerOne/"+hotelId;

        HttpRequest providerOneHttpRequest = HttpRequest.newBuilder(URI.create(providerOne)).build();

        try {
            HttpResponse<String> response = httpClient.send(providerOneHttpRequest, HttpResponse.BodyHandlers.ofString());
            String providerOneResponseString = response.body();
            providerOneResponse = new Gson().fromJson(providerOneResponseString, Map.class);
        } catch (IOException | InterruptedException e) {
            throw new RuntimeException(e);
        }

        final String providerTwo = "http://localhost:8087/providerTwo/"+hotelId;

        HttpRequest providerTwoHttpRequest = HttpRequest.newBuilder(URI.create(providerTwo)).build();

        try {
            HttpResponse<String> response = httpClient.send(providerTwoHttpRequest, HttpResponse.BodyHandlers.ofString());
            String providerTwoResponseString = response.body();
            providerTwoResponse = new Gson().fromJson(providerTwoResponseString, Map.class);
        } catch (IOException | InterruptedException e) {
            throw new RuntimeException(e);
        }

        System.out.println("Min:"+ Math.min((double) providerOneResponse.getOrDefault("price", Double.MAX_VALUE),  (double) providerTwoResponse.getOrDefault("price", Double.MAX_VALUE)));
    }


}
