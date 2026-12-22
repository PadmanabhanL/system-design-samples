package com.practice.thread;

public class HappensBeforeSample {

    private boolean runJob = true;

    public void execute() {
        while (runJob) {
           // System.out.println("Task Running");
        }
        System.out.println("Job Stopped");
    }

    public void stop() {
        System.out.println("-------------------------------------------Stopping Job:");
        runJob = false;
    }
}
