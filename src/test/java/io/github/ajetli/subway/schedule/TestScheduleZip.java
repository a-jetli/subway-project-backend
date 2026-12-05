package io.github.ajetli.subway.schedule;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Builds a tiny two-station schedule zip for tests, with rows copied from MTA's real files. */
public class TestScheduleZip {

    /** A complete, valid set of files. Tests replace one entry to break it on purpose. */
    public static Map<String, String> validFiles() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("stops.txt", """
                stop_id,stop_name,stop_lat,stop_lon,location_type,parent_station
                101,Van Cortlandt Park-242 St,40.889248,-73.898583,1,
                101S,Van Cortlandt Park-242 St,40.889248,-73.898583,,101
                103,238 St,40.884667,-73.90087,1,
                103S,238 St,40.884667,-73.90087,,103
                """);
        files.put("routes.txt", """
                agency_id,route_id,route_short_name,route_long_name,route_type,route_desc,route_url,route_color,route_text_color,route_sort_order
                MTA NYCT,1,1,Broadway - 7 Avenue Local,1,"Trains operate between Van Cortlandt Park-242 St, Bronx and South Ferry.",https://www.mta.info/schedules/subway/1-train,D82233,FFFFFF,20
                """);
        files.put("trips.txt", """
                route_id,trip_id,service_id,trip_headsign,direction_id,shape_id
                1,LATE_NIGHT_1..S03R,Weekday,South Ferry,1,1..S03R
                """);
        // Rows are out of order on purpose, and the second stop is past midnight.
        files.put("stop_times.txt", """
                trip_id,stop_id,arrival_time,departure_time,stop_sequence
                LATE_NIGHT_1..S03R,103S,24:01:30,24:01:30,2
                LATE_NIGHT_1..S03R,101S,23:59:00,23:59:00,1
                """);
        files.put("calendar.txt", """
                service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date
                Weekday,1,1,1,1,1,0,0,20261101,20270515
                """);
        files.put("calendar_dates.txt", """
                service_id,date,exception_type
                Weekday,20261126,2
                """);
        files.put("transfers.txt", """
                from_stop_id,to_stop_id,transfer_type,min_transfer_time
                101,101,2,180
                """);
        // Rows are out of sequence order on purpose, copied from MTA's real 1..S03R between 101 and 103.
        files.put("shapes.txt", """
                shape_id,shape_pt_sequence,shape_pt_lat,shape_pt_lon
                1..S03R,4,40.884667,-73.900870
                1..S03R,0,40.889248,-73.898583
                1..S03R,2,40.886309,-73.900041
                1..S03R,1,40.887195,-73.899616
                1..S03R,3,40.884928,-73.900730
                """);
        return files;
    }

    /** MTA's stations file for the two test stations, with real rows trimmed to the columns we read plus one more. */
    public static final String STATIONS_CSV = """
            GTFS Stop ID,Complex ID,Stop Name,North Direction Label,South Direction Label
            101,293,Van Cortlandt Park-242 St,Last Stop,Manhattan
            103,294,238 St,Van Cortlandt,Manhattan
            """;

    public static Schedule parse(Path folder) throws IOException {
        return parse(folder, validFiles());
    }

    public static Schedule parse(Path folder, Map<String, String> files) throws IOException {
        Path zip = write(folder.resolve("schedule.zip"), files);
        return ScheduleParser.parse(zip, writeStations(folder));
    }

    public static Path writeStations(Path folder) throws IOException {
        return Files.writeString(folder.resolve("stations.csv"), STATIONS_CSV);
    }

    public static Path write(Path zipPath, Map<String, String> files) throws IOException {
        try (OutputStream fileOutput = Files.newOutputStream(zipPath)) {
            writeZip(fileOutput, files);
        }
        return zipPath;
    }

    public static byte[] toBytes(Map<String, String> files) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        writeZip(bytes, files);
        return bytes.toByteArray();
    }

    private static void writeZip(OutputStream output, Map<String, String> files) throws IOException {
        try (ZipOutputStream zipOutput = new ZipOutputStream(output)) {
            for (Map.Entry<String, String> file : files.entrySet()) {
                zipOutput.putNextEntry(new ZipEntry(file.getKey()));
                zipOutput.write(file.getValue().getBytes(StandardCharsets.UTF_8));
                zipOutput.closeEntry();
            }
        }
    }
}
