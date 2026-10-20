package logger;

import java.util.ArrayList;
import java.util.List;

public class Logger {

    private final String name;

    private LogLevel logLevel;

    private List<Appender> appenderList;

    public Logger(String name) {
        this.name = name;
        this.appenderList = new ArrayList<>();
    }

    public void info(String message) {
        log(LogLevel.INFO, message);
    }

    public void error(String message) {
        log(LogLevel.ERROR, message);
    }

    private void log(LogLevel logLevel, String logMessage) {
        if (logLevel.ordinal() >= this.logLevel.ordinal()) {
            LogMessage messageToBeLogged = new LogMessage(logLevel, logMessage);
            appenderList.forEach(appender -> {
                appender.append(messageToBeLogged);
            });
        }
    }

    public void addAppender(Appender appender) {
        this.appenderList.add(appender);
    }

    public void setLogLevel(LogLevel logLevel) {
        this.logLevel = logLevel;
    }
}
