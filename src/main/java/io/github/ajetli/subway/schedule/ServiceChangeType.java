package io.github.ajetli.subway.schedule;

public enum ServiceChangeType {
    ADDED,
    REMOVED;

    static ServiceChangeType fromGtfsExceptionType(String exceptionType) throws MalformedScheduleException {
        if (exceptionType.equals("1")) {
            return ADDED;
        }
        if (exceptionType.equals("2")) {
            return REMOVED;
        }
        throw new MalformedScheduleException("Unknown exception_type: " + exceptionType);
    }
}
