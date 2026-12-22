package com.practice.httpserver;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public class HotelPriceProviderOneHandler implements HttpHandler {

    @Override
    public void handle(HttpExchange exchange) throws IOException {


        InputStream resourceAsStream = this.getClass().getClassLoader().getResourceAsStream("hotelsPriceOne.json");

        Object result = extractResult(resourceAsStream, exchange.getRequestURI().getPath());

        exchange.sendResponseHeaders(200, 0);

        exchange.getResponseBody().write((new Gson().toJson(result)).getBytes());
        exchange.getResponseBody().close();


    }

    private Object extractResult(InputStream resourceAsStream, String path) throws IOException {
        byte[] data = resourceAsStream.readAllBytes();

        String hotelsData = new String(data);

        Type type = new TypeToken<List<Map<String, Object>>>() {
        }.getType();
        List<Map<String, Object>> hotelDataJson = new Gson().fromJson(hotelsData, type);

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
