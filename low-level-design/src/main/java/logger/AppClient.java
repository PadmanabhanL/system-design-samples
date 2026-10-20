package logger;

public class AppClient {

    public static void main(String[] args) {
        LogManager logManager  = LogManager.getInstance();

        Logger logger = logManager.getLogger("Main");

        logger.setLogLevel(LogLevel.INFO);

        logger.info("Hello World");
        logger.error("Error");

    }
}
