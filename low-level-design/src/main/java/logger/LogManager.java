package logger;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class LogManager {

    private static volatile LogManager logManager;

    private final Map<String, Logger> loggers;

    private Appender logAppender;

    private LogManager() {
        //logManager = new LogManager();
        this.loggers = new ConcurrentHashMap<>();
        this.logAppender = new ConsoleAppender();
    }

    public static LogManager getInstance() {
        if (logManager != null) {
            return logManager;
        }

        synchronized (LogManager.class) {
            if (logManager == null) {
                logManager = new LogManager();
                return logManager;
            }
            return logManager;
        }
    }


    public Logger getLogger(String name) {
        if (loggers.containsKey(name)) {
            return loggers.get(name);
        }
        Logger logger = new Logger(name);
        logger.addAppender(logAppender);
        loggers.put(name, logger);
        return loggers.get(name);
    }


}
