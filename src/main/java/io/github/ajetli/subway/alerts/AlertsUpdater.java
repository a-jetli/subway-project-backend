package io.github.ajetli.subway.alerts;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Keeps MTA's newest alerts, and the track they close, in memory. A failed download keeps the previous ones. */
public class AlertsUpdater {

    /** One good download: every alert in it, the track those alerts close, and when it arrived. */
    public record AlertsSnapshot(List<Alert> alerts, ClosedTrack closedTrack, Instant downloadedAt) {
    }

    private final AlertsFeed feed;

    // volatile: the timer thread replaces this while the API request threads read it.
    private volatile AlertsSnapshot latest;

    public AlertsUpdater(AlertsFeed feed) {
        this.feed = feed;
    }

    /** Empty until the first download succeeds. */
    public Optional<AlertsSnapshot> latest() {
        return Optional.ofNullable(latest);
    }

    public void refresh() {
        // This runs on a timer. An exception that escaped would silently cancel every future run, so nothing escapes.
        try {
            byte[] json = feed.downloadJson();
            List<Alert> alerts = AlertParser.parse(json);
            ClosedTrack closedTrack = ClosedTrackParser.parse(json);
            latest = new AlertsSnapshot(alerts, closedTrack, Instant.now());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            System.err.println("Alerts download failed, keeping the previous alerts: " + e.getMessage());
        }
    }
}
