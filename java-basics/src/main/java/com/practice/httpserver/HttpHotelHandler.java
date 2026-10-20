package com.practice.httpserver;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

public class HttpHotelHandler implements HttpHandler {

    @Override
    public void handle(HttpExchange exchange) throws IOException {

        String path = exchange.getRequestURI().getPath();

        InputStream resourceAsStream = this.getClass().getClassLoader().getResourceAsStream("hotels.json");

        Object result = extractResult(resourceAsStream, path);

        exchange.sendResponseHeaders(200, 0);

        exchange.getResponseBody().write((new Gson().toJson(result)).getBytes());
        exchange.getResponseBody().close();

    }

    private Object extractResult(InputStream resourceAsStream, String path) throws IOException {
        byte[] data = resourceAsStream.readAllBytes();

        String hotelsData = new String(data);

        List<Map<String, Object>> hotelDataJson = new Gson().fromJson(hotelsData, new TypeToken<List<Map<String, Object>>>() {}.getType());

        String[] parts = path.split("/");

        Object result = null;

        if (parts.length == 3){
            String hotelId = parts[2];
            Optional<Map<String, Object>> hotelByIdOptional = hotelDataJson.stream().filter(hotelData -> hotelData.get("hotelId").equals(hotelId)).findAny();

            if (hotelByIdOptional.isPresent()){
                result = hotelByIdOptional.get();
            }
        } else {
                result = hotelDataJson;
        }
        return result;
    }
}
