package io.github.ajetli.subway;

import io.github.ajetli.subway.realtime.LiveFeedUpdater;
import io.github.ajetli.subway.schedule.Schedule;
import io.github.ajetli.subway.schedule.ScheduleDownloader;
import io.github.ajetli.subway.schedule.ScheduleUpdater;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class Main {

    private static final Path SCHEDULE_FOLDER = Path.of("data", "schedule");
    private static final int LIVE_REFRESH_SECONDS = 15;

    public static void main(String[] args) throws Exception {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();

        ScheduleDownloader scheduleDownloader = new ScheduleDownloader(httpClient, SCHEDULE_FOLDER);
        ScheduleUpdater scheduleUpdater = new ScheduleUpdater(scheduleDownloader);
        scheduleUpdater.loadAtStartup();
        printScheduleSummary(scheduleUpdater.currentSchedule());

        LiveFeedUpdater liveFeedUpdater = new LiveFeedUpdater(httpClient);

        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        // Hourly schedule refresh is off for now, so every run uses the zip already on disk.
        // timer.scheduleAtFixedRate(scheduleUpdater::downloadAndSwitch, 1, 1, TimeUnit.HOURS);
        timer.scheduleAtFixedRate(liveFeedUpdater::refreshAllFeeds, 0, LIVE_REFRESH_SECONDS, TimeUnit.SECONDS);
    }

    private static void printScheduleSummary(Schedule schedule) {
        System.out.println("Schedule: "
                + schedule.stopCount() + " stops, "
                + schedule.routeCount() + " routes, "
                + schedule.tripCount() + " trips, "
                + schedule.stopTimeCount() + " stop times, "
                + schedule.calendarCount() + " calendars, "
                + schedule.serviceChangeCount() + " service changes, "
                + schedule.transferCount() + " transfers");
    }
}
