package com.practice.thread;

import com.practice.functionalinterface.DemoFunctionalInterface;

public class HappensBeforeSampleClient {

    public static void main(String[] args) {


        HappensBeforeSample happensBeforeSample = new HappensBeforeSample();
        Runnable startTask = () -> happensBeforeSample.execute();
        Runnable stopTask = () -> happensBeforeSample.stop();

        Thread thread1 = new Thread(startTask);

        thread1.start();

        Thread thread2 = new Thread(stopTask);

        try {
            Thread.sleep(500);
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }

        thread2.start();


        try {
            thread1.join();
            thread2.join();
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }



    }
}
