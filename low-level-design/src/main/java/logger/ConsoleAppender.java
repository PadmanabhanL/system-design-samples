package logger;

public class ConsoleAppender implements Appender {


    @Override
    public void append(LogMessage logMessage) {
        System.out.println(logMessage.getTimestamp() +  " " + logMessage.getThreadName() +  " " + logMessage.getLogLevel().toString()  + " " + logMessage.getMessage());
    }
}
