package misc;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

public class AppClient {

    public static void main(String[] args) {
        RateLimiter rateLimiter = new RateLimiter(5, 30);

        ExecutorService executorService = Executors.newFixedThreadPool(10);
        List<Runnable> taskList = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            taskList.add(() -> System.out.println("User1 " + rateLimiter.canPass("User1")));
            taskList.add(() -> System.out.println("User2 " + rateLimiter.canPass("User2")));
        }

        taskList.forEach(task -> {
            executorService.submit(task);
        });

        executorService.shutdown();
        try {
            executorService.awaitTermination(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            executorService.shutdownNow();
        }

    }
}
