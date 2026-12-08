package io.github.ajetli.subway;

import io.github.ajetli.subway.alerts.AlertsFeed;
import io.github.ajetli.subway.alerts.AlertsUpdater;
import io.github.ajetli.subway.api.ApiServer;
import io.github.ajetli.subway.places.NominatimClient;
import io.github.ajetli.subway.places.PlaceCache;
import io.github.ajetli.subway.places.PlaceSearch;
import io.github.ajetli.subway.realtime.LiveFeedUpdater;
import io.github.ajetli.subway.realtime.LivePositionStore;
import io.github.ajetli.subway.schedule.Schedule;
import io.github.ajetli.subway.schedule.ScheduleDownloader;
import io.github.ajetli.subway.schedule.ScheduleStore;
import io.github.ajetli.subway.schedule.ScheduleUpdater;
import java.net.URI;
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
    private static final String NOMINATIM_URL = "https://nominatim.openstreetmap.org";
    // Any website may read the API unless SUBWAY_ALLOWED_ORIGIN names the one frontend that may.
    private static final String ANY_ORIGIN = "*";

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
        PlaceSearch placeSearch = new PlaceSearch(nominatimFromEnvironment(httpClient), new PlaceCache(databaseConfig));
        ApiServer apiServer = new ApiServer(API_PORT, scheduleUpdater::currentSchedule, liveFeedUpdater, livePositionStore,
                alertsUpdater, placeSearch, System.getenv().getOrDefault("SUBWAY_ALLOWED_ORIGIN", ANY_ORIGIN));
        apiServer.start();
        System.out.println("API ready at http://localhost:" + API_PORT + "/api/stations");

        ScheduledExecutorService liveTimer = Executors.newSingleThreadScheduledExecutor();
        Runnable liveRefresh = keepTimerAlive("Live feed refresh", liveFeedUpdater::refreshAllFeeds);
        Runnable alertsRefresh = keepTimerAlive("Alerts refresh", alertsUpdater::refresh);
        liveTimer.scheduleWithFixedDelay(liveRefresh, 0, LIVE_REFRESH_SECONDS, TimeUnit.SECONDS);
        liveTimer.scheduleWithFixedDelay(alertsRefresh, 0, ALERTS_REFRESH_SECONDS, TimeUnit.SECONDS);
        // A schedule download and save takes 17 to 105 seconds. On its own thread it doesn't hold up live updates.
        ScheduledExecutorService scheduleTimer = Executors.newSingleThreadScheduledExecutor();
        Runnable scheduleRefresh = keepTimerAlive("Schedule refresh", scheduleUpdater::downloadAndSwitch);
        scheduleTimer.scheduleWithFixedDelay(scheduleRefresh, 1, 1, TimeUnit.HOURS);
    }

    /**
     * Anything a timer task throws, even an Error, cancels every later run of it without printing a word.
     * That silently stopped the hourly schedule refresh on 2026-12-07. Each task already logs its own
     * exceptions; this catches whatever is left, logs it, and lets the timer run the task again next time.
     * Running out of memory doesn't reach here: the Docker setup makes Java exit on it so Docker restarts the app.
     */
    static Runnable keepTimerAlive(String taskName, Runnable task) {
        return () -> {
            try {
                task.run();
            } catch (Throwable problem) {
                System.err.println(taskName + " failed, will run again next time: " + problem);
            }
        };
    }

    /**
     * OpenStreetMap can ask us to stop using Nominatim at any time. SUBWAY_NOMINATIM_URL set to an empty value turns
     * it off, leaving only cached searches; set to another address, it uses that server instead. Null means off.
     */
    private static NominatimClient nominatimFromEnvironment(HttpClient httpClient) {
        String url = System.getenv().getOrDefault("SUBWAY_NOMINATIM_URL", NOMINATIM_URL);
        if (url.isBlank()) {
            System.out.println("Place search: Nominatim is off (SUBWAY_NOMINATIM_URL is empty), cached searches only");
            return null;
        }
        return new NominatimClient(httpClient, URI.create(url));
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
                + schedule.complexCount() + " station complexes, "
                + schedule.shapeCount() + " shapes (" + schedule.trackCurves().size() + " track curves)");
    }
}
