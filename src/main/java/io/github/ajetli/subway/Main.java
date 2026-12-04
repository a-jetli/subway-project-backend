package io.github.ajetli.subway;

import io.github.ajetli.subway.alerts.AlertsFeed;
import io.github.ajetli.subway.alerts.AlertsUpdater;
import io.github.ajetli.subway.api.ApiServer;
import io.github.ajetli.subway.realtime.LiveFeedUpdater;
import io.github.ajetli.subway.realtime.LivePositionStore;
import io.github.ajetli.subway.schedule.Schedule;
import io.github.ajetli.subway.schedule.ScheduleDownloader;
import io.github.ajetli.subway.schedule.ScheduleStore;
import io.github.ajetli.subway.schedule.ScheduleUpdater;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class Main {

    // Downloaded schedule files sit here only until they're saved to Postgres.
    private static final Path DOWNLOAD_FOLDER = Path.of("data", "schedule");
    private static final int LIVE_REFRESH_SECONDS = 15;
    private static final int ALERTS_REFRESH_SECONDS = 60;
    private static final int API_PORT = 8080;

    public static void main(String[] args) throws Exception {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();

        DatabaseConfig databaseConfig = DatabaseConfig.fromEnvironment(System.getenv());
        ScheduleStore scheduleStore = new ScheduleStore(databaseConfig);
        ScheduleDownloader scheduleDownloader = new ScheduleDownloader(
                httpClient,
                ScheduleDownloader.MTA_SUPPLEMENTED_SCHEDULE_URL,
                ScheduleDownloader.MTA_STATIONS_URL,
                DOWNLOAD_FOLDER);
        ScheduleUpdater scheduleUpdater = new ScheduleUpdater(scheduleDownloader, scheduleStore);

        String startupStep = "creating the tables in schema.sql";
        try {
            DatabaseSchema.createTablesIfMissing(databaseConfig);
            startupStep = "loading the schedule";
            scheduleUpdater.loadAtStartup();
        } catch (SQLException e) {
            System.err.println(StartupError.explain(databaseConfig, startupStep, e));
            System.exit(1);
        }
        printScheduleSummary(scheduleUpdater.currentSchedule());

        LivePositionStore livePositionStore = new LivePositionStore(databaseConfig);
        LiveFeedUpdater liveFeedUpdater = new LiveFeedUpdater(httpClient, livePositionStore);
        AlertsUpdater alertsUpdater = new AlertsUpdater(new AlertsFeed(httpClient));

        // Bind the API port before starting background work, so a taken port leaves no timer running.
        ApiServer apiServer = new ApiServer(API_PORT, scheduleUpdater::currentSchedule, liveFeedUpdater, livePositionStore,
                alertsUpdater);
        apiServer.start();
        System.out.println("API ready at http://localhost:" + API_PORT + "/api/stations");

        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        // Hourly schedule refresh is off for now, so every run uses the newest version already in Postgres.
        // timer.scheduleWithFixedDelay(scheduleUpdater::downloadAndSwitch, 1, 1, TimeUnit.HOURS);
        timer.scheduleWithFixedDelay(liveFeedUpdater::refreshAllFeeds, 0, LIVE_REFRESH_SECONDS, TimeUnit.SECONDS);
        timer.scheduleWithFixedDelay(alertsUpdater::refresh, 0, ALERTS_REFRESH_SECONDS, TimeUnit.SECONDS);
    }

    private static void printScheduleSummary(Schedule schedule) {
        System.out.println("Schedule: "
                + schedule.stopCount() + " stops, "
                + schedule.routeCount() + " routes, "
                + schedule.tripCount() + " trips, "
                + schedule.stopTimeCount() + " stop times, "
                + schedule.calendarCount() + " calendars, "
                + schedule.serviceChangeCount() + " service changes, "
                + schedule.transferCount() + " transfers, "
                + schedule.complexCount() + " station complexes");
    }
}
